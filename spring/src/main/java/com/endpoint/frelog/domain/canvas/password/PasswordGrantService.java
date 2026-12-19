package com.endpoint.frelog.domain.canvas.password;

import com.endpoint.frelog.domain.auth.session.AuthSessionService;
import com.endpoint.frelog.domain.auth.session.BrokerRevocations;
import com.endpoint.frelog.domain.canvas.dto.DocumentScope;
import com.endpoint.frelog.global.exception.CustomException;
import com.endpoint.frelog.global.exception.ErrorCode;
import com.endpoint.frelog.global.security.JwtTokenProvider;
import com.endpoint.frelog.global.security.JwtTokenProvider.PasswordGrant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * Server-side state behind canvas/workspace password grants.
 * Every entry replaces the grant with a newly issued one, so use extends the idle limit but never
 * the absolute one. A grant is retired once its successor has been presented; presenting a retired
 * grant means two parties hold it, which ends the password session. Grants also end with the login
 * session they were issued in.
 */
@Service
public class PasswordGrantService {
    private static final Logger log = LoggerFactory.getLogger(PasswordGrantService.class);
    /** Tabs that read the grant just before another tab replaced it are not treated as theft. */
    private static final Duration ROTATION_GRACE = Duration.ofSeconds(60);

    public record Issued(String token, long remainingMs) {}

    private final PasswordGrantSessionRepository sessions;
    private final AuthSessionService authSessions;
    private final JwtTokenProvider tokens;
    private final Clock clock;
    private final Duration idleLifetime;
    private final Duration maxLifetime;
    private BrokerRevocations revocations;

    public PasswordGrantService(PasswordGrantSessionRepository sessions, AuthSessionService authSessions, JwtTokenProvider tokens, Clock clock,
                                @Value("${app.password-grant.idle-ms:14400000}") long idleMs,
                                @Value("${app.password-grant.max-ms:2592000000}") long maxMs) {
        this.sessions=sessions;this.authSessions=authSessions;this.tokens=tokens;this.clock=clock;
        this.idleLifetime=Duration.ofMillis(idleMs);this.maxLifetime=Duration.ofMillis(maxMs);
    }

    @Autowired(required=false)
    void setRevocations(BrokerRevocations revocations){this.revocations=revocations;}

    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC);}

    /** Starts a password session after the password was checked. Only service accounts have no login session to end it. */
    @Transactional
    public Issued issue(DocumentScope scope, Long userId, Integer spaceId, long revision, boolean serviceAccount) {
        String authSessionId=authSessions.currentSessionId();
        if(authSessionId==null&&!serviceAccount)throw new CustomException(ErrorCode.UNAUTHORIZED,"로그인 세션을 확인할 수 없습니다. 다시 로그인해주세요.");
        var now=now();
        return start(scope,userId,spaceId,revision,authSessionId,now,nextExpiry(now,now));
    }

    /**
     * Exchanges a grant for a new one. Null means the password is needed again.
     * Throws {@link PasswordGrantReused} after revoking the session when the grant was already replaced.
     */
    @Transactional(noRollbackFor=PasswordGrantReused.class)
    public Issued renew(DocumentScope scope, String token, Long userId, Integer spaceId, long revision) {
        var grant=tokens.readPasswordGrant(scope,token,userId,spaceId,revision).orElse(null);
        if(grant==null||grant.rotation()==null)return null;
        var s=sessions.lockById(grant.sessionId()).orElse(null);
        var now=now();
        if(!live(s,grant,scope,userId,spaceId,now))return null;
        if(grant.rotation()<s.rotation&&!justReplaced(s,grant,now)){
            s.revokedAt=now;sessions.save(s);
            if(revocations!=null)revocations.session(s.authSessionId);
            log.warn("교체된 {} 비밀번호 인증이 다시 사용되어 폐기했습니다. [{} #{}, user={}]",scope.wireName(),scope.wireName(),spaceId,userId);
            throw new PasswordGrantReused(scope.passwordRequiredError());
        }
        if(grant.rotation()>s.rotation){s.rotation=grant.rotation();s.rotatedAt=now;}
        s.expiresAt=nextExpiry(s.verifiedAt,now);
        sessions.save(s);
        return sign(scope,s,revision,now);
    }

    /** Whether a grant sent along with a request still proves the password. Never extends it. */
    @Transactional(readOnly=true)
    public boolean accepts(DocumentScope scope, String token, Long userId, Integer spaceId, long revision) {
        return current(scope,token,userId,spaceId,revision)!=null;
    }

    /**
     * Signs a grant for a sibling space. It keeps the source's password time and expiry,
     * so delegated entry cannot outlive the original proof.
     */
    @Transactional
    public Issued inherit(DocumentScope scope, String sourceToken, Long userId, Integer sourceId, long sourceRevision, Integer targetId, long targetRevision) {
        var source=current(scope,sourceToken,userId,sourceId,sourceRevision);
        return source==null?null:start(scope,userId,targetId,targetRevision,source.authSessionId,source.verifiedAt,source.expiresAt);
    }

    /**
     * A server-held reference for a connection that outlives the grant it was opened with, such as a
     * terminal. It is valid while the password session is, cannot be renewed, and must never be sent to a client.
     */
    @Transactional(readOnly=true)
    public String hold(DocumentScope scope, String token) {
        var grant=tokens.readPasswordGrant(scope,token).orElse(null);
        if(grant==null)return token;
        var s=sessions.findById(grant.sessionId()).orElse(null);
        if(s==null)return token;
        long remaining=Duration.between(now(),s.verifiedAt.plus(maxLifetime)).toMillis();
        return remaining<=0?token:tokens.createPasswordGrant(scope,grant.userId(),grant.spaceId(),grant.revision(),s.id,null,remaining);
    }

    @Scheduled(fixedDelay=3600000) @Transactional
    public void cleanup(){sessions.deleteStale(now().minusDays(1));}

    private PasswordGrantSession current(DocumentScope scope, String token, Long userId, Integer spaceId, long revision) {
        var grant=tokens.readPasswordGrant(scope,token,userId,spaceId,revision).orElse(null);
        if(grant==null)return null;
        var s=sessions.findById(grant.sessionId()).orElse(null);var now=now();
        if(!live(s,grant,scope,userId,spaceId,now))return null;
        return grant.rotation()==null||grant.rotation()>=s.rotation||justReplaced(s,grant,now)?s:null;
    }

    private Issued start(DocumentScope scope, Long userId, Integer spaceId, long revision, String authSessionId, LocalDateTime verifiedAt, LocalDateTime expiresAt) {
        var s=new PasswordGrantSession();
        s.id=UUID.randomUUID().toString();s.userId=userId;s.scope=scope.wireName();s.spaceId=spaceId;s.authSessionId=authSessionId;
        s.verifiedAt=verifiedAt;s.expiresAt=expiresAt;
        sessions.save(s);
        return sign(scope,s,revision,now());
    }

    /** Signing is repeatable: tabs renewing at the same time receive the same successor. */
    private Issued sign(DocumentScope scope, PasswordGrantSession s, long revision, LocalDateTime now) {
        long remaining=Duration.between(now,s.expiresAt).toMillis();
        return new Issued(tokens.createPasswordGrant(scope,s.userId,s.spaceId,revision,s.id,s.rotation+1,remaining),remaining);
    }

    private boolean live(PasswordGrantSession s, PasswordGrant grant, DocumentScope scope, Long userId, Integer spaceId, LocalDateTime now) {
        if(s==null||s.revokedAt!=null||!s.expiresAt.isAfter(now)||!s.userId.equals(userId)||!s.spaceId.equals(spaceId)||!s.scope.equals(scope.wireName()))return false;
        if(grant.rotation()!=null&&grant.rotation()>s.rotation+1)return false;
        if(s.authSessionId==null)return true;
        // Requests relayed by the broker carry no login token; the stored session is still checked.
        String presented=authSessions.currentSessionId();
        return (presented==null||presented.equals(s.authSessionId))&&authSessions.isActive(s.authSessionId,userId);
    }

    private static boolean justReplaced(PasswordGrantSession s, PasswordGrant grant, LocalDateTime now) {
        return grant.rotation()==s.rotation-1&&s.rotatedAt!=null&&s.rotatedAt.plus(ROTATION_GRACE).isAfter(now);
    }

    private LocalDateTime nextExpiry(LocalDateTime verifiedAt, LocalDateTime now) {
        LocalDateTime idle=now.plus(idleLifetime),cap=verifiedAt.plus(maxLifetime);
        return idle.isBefore(cap)?idle:cap;
    }
}
