package com.endpoint.frelog.global.security;

import com.endpoint.frelog.domain.canvas.dto.DocumentScope;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.slf4j.MDC;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Date;

@Component
public class JwtTokenProvider {

    private static final Logger log = LoggerFactory.getLogger(JwtTokenProvider.class);
    /** Version 3 grants name a server-side password session; older ones carried their own fixed expiry. */
    private static final long PASSWORD_GRANT_VERSION = 3L;

    private final SecretKey key;
    private final long expirationMs;
    private final long accessExpirationMs;
    public static final String TOKEN_USE_CLAIM = "tokenUse";
    public static final String ACCESS_TOKEN_USE = "access";
    public static final String SESSION_CLAIM = "sid";
    /** Login session behind a canvas/workspace token, so the broker can close it when that session is revoked. */
    public static final String AUTH_SESSION_CLAIM = "authSessionId";
    private final com.endpoint.frelog.domain.user.repository.UserRepository users;

    public JwtTokenProvider(String secret,long expirationMs){this(secret,expirationMs,900000L,null);}

    @org.springframework.beans.factory.annotation.Autowired
    public JwtTokenProvider(
            @Value("${jwt.secret}") String secret,
            @Value("${jwt.expiration-ms:86400000}") long expirationMs,
            @Value("${jwt.access-expiration-ms:900000}") long accessExpirationMs,
            com.endpoint.frelog.domain.user.repository.UserRepository users) {
        // Match the C++ server's HS256 verifier for every supported key length.
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < 32) {
            throw new IllegalArgumentException("JWT_SECRET must be at least 32 bytes long");
        }
        this.key = new SecretKeySpec(keyBytes, "HmacSHA256");
        this.expirationMs = expirationMs;
        this.accessExpirationMs = accessExpirationMs;
        this.users = users;
    }

    /** Login access token bound to a server-side session ({@code sid}); valid only while that session is. */
    public String createUserAccessToken(com.endpoint.frelog.domain.user.entity.User user,String clientIp,String mfaVersion,String sessionId) {
        if(sessionId==null||sessionId.isBlank())throw new IllegalArgumentException("Session id required");
        Date now=new Date();
        boolean orcid=user.getEmail()==null&&user.getOrcid()!=null;
        if(orcid&&(user.getUserId()==null||user.getOrcidIssuer()==null))throw new IllegalArgumentException("ORCID account required");
        var builder=Jwts.builder().subject(orcid?"orcid-user:"+user.getUserId():user.getEmail())
                .claim("userId",user.getUserId()).claim("tagNumber",user.getTagNumber()).claim("nickname",user.getNickname())
                .claim("role",user.getRole().name()).claim("clientIp",clientIp)
                .claim(TOKEN_USE_CLAIM,ACCESS_TOKEN_USE).claim(SESSION_CLAIM,sessionId);
        if(orcid)builder.claim("authType","orcid").claim("orcid",user.getOrcid()).claim("orcidIssuer",user.getOrcidIssuer());
        if(mfaVersion!=null)builder.claim("mfa_version",mfaVersion);
        return builder.issuedAt(now).expiration(new Date(now.getTime()+accessExpirationMs)).signWith(key,Jwts.SIG.HS256).compact();
    }
    /** Canvas, workspace and password-grant tokens share the key but never authenticate API requests. */
    public boolean isUserAccessToken(String token){
        var claims=getClaims(token);
        return ACCESS_TOKEN_USE.equals(claims.get(TOKEN_USE_CLAIM,String.class))&&claims.get(SESSION_CLAIM,String.class)!=null;
    }
    public String getSessionId(String token){return getClaims(token).get(SESSION_CLAIM,String.class);}

    /** Session id of the login access token on the current request, if any. */
    private String currentRequestSessionId() {
        if (!(org.springframework.web.context.request.RequestContextHolder.getRequestAttributes()
                instanceof org.springframework.web.context.request.ServletRequestAttributes attributes)) return null;
        String header = attributes.getRequest().getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) return null;
        String token = header.substring(7);
        try {
            return validateToken(token) && isUserAccessToken(token) ? getSessionId(token) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public boolean isOrcidToken(String token){return "orcid".equals(getClaims(token).get("authType",String.class));}
    public boolean matchesOrcidIdentity(String token,com.endpoint.frelog.domain.user.entity.User user){
        var claims=getClaims(token);return user.getOrcid()!=null&&user.getOrcidIssuer()!=null&&("orcid-user:"+user.getUserId()).equals(claims.getSubject())
            &&user.getOrcid().equals(claims.get("orcid",String.class))&&user.getOrcidIssuer().equals(claims.get("orcidIssuer",String.class));
    }

    public Long getUserIdFromToken(String token){Object value=getClaims(token).get("userId");return value instanceof Number n?n.longValue():null;}
    public String getMfaVersion(String token) { return getClaims(token).get("mfa_version",String.class); }
    public Date getIssuedAt(String token) { return getClaims(token).getIssuedAt(); }

    public String createCanvasAccessToken(String nickname, Integer tagNumber, Integer canvasId,
                                          String clientIp, String serverHash, long settingsRevision) {
        return createCanvasAccessToken(nickname,tagNumber,canvasId,clientIp,serverHash,settingsRevision,expirationMs);
    }
    public String createCanvasAccessToken(String nickname,Integer tagNumber,Integer canvasId,String clientIp,String serverHash,long settingsRevision,long lifetimeMs) {
        return createAccessToken(DocumentScope.CANVAS,nickname,tagNumber,canvasId,clientIp,serverHash,settingsRevision,lifetimeMs);
    }
    public String createAccessToken(DocumentScope scope,String nickname,Integer tagNumber,Integer targetId,String clientIp,String serverHash,long settingsRevision,long lifetimeMs) {
        Date now = new Date();
        Date validity = new Date(now.getTime() + lifetimeMs);

        var builder = Jwts.builder()
                .subject(scope.jwtSubject())
                .claim("nickname", nickname)
                .claim("tagNumber", tagNumber)
                .claim(scope.jwtIdClaim(), targetId)
                .claim("clientIp", clientIp)
                .claim("serverHash", serverHash)
                .claim("settingsRevision", settingsRevision)
                .issuedAt(now)
                .expiration(validity);
        String requestId = MDC.get("request_id");
        if (requestId != null && requestId.matches("[A-Za-z0-9._:-]{1,64}")) {
            builder.claim("requestId", requestId);
        }
        String authSessionId = currentRequestSessionId();
        if (authSessionId != null) builder.claim(AUTH_SESSION_CLAIM, authSessionId);
        return builder.signWith(key, Jwts.SIG.HS256).compact();
    }

    /** Claims of a signed password grant. A null rotation marks a reference held only by the server. */
    public record PasswordGrant(String sessionId, Long rotation, Long userId, Integer spaceId, long revision) {}

    public String createPasswordGrant(DocumentScope scope, Long userId, Integer targetId, long passwordRevision,
                                      String sessionId, Long rotation, long lifetimeMs) {
        Date now = new Date();
        var builder = Jwts.builder()
                .subject(passwordGrantSubject(scope))
                .claim("userId", userId)
                .claim(scope.jwtIdClaim(), targetId)
                .claim("settingsRevision", passwordRevision)
                .claim("grantVersion", PASSWORD_GRANT_VERSION)
                .claim("grantSession", sessionId)
                .issuedAt(now)
                .expiration(new Date(now.getTime() + lifetimeMs));
        if (rotation != null) builder.claim("rotation", rotation);
        return builder.signWith(key, Jwts.SIG.HS256).compact();
    }

    /** Checks signature, kind and expiry only. Whether the grant is still current is decided by PasswordGrantService. */
    public java.util.Optional<PasswordGrant> readPasswordGrant(DocumentScope scope, String token) {
        if (token == null || token.isBlank()) return java.util.Optional.empty();
        try {
            Claims claims = getClaims(token);
            if (!passwordGrantSubject(scope).equals(claims.getSubject())
                    || !(claims.get("grantVersion") instanceof Number version) || version.longValue() != PASSWORD_GRANT_VERSION
                    || !(claims.get("userId") instanceof Number userId)
                    || !(claims.get(scope.jwtIdClaim()) instanceof Number spaceId)
                    || !(claims.get("settingsRevision") instanceof Number revision)
                    || !(claims.get("grantSession") instanceof String sessionId)) return java.util.Optional.empty();
            Long rotation = claims.get("rotation") instanceof Number number ? number.longValue() : null;
            return java.util.Optional.of(new PasswordGrant(sessionId, rotation, userId.longValue(), spaceId.intValue(), revision.longValue()));
        } catch (JwtException | IllegalArgumentException e) {
            return java.util.Optional.empty();
        }
    }

    public java.util.Optional<PasswordGrant> readPasswordGrant(DocumentScope scope, String token, Long userId, Integer spaceId, long revision) {
        return readPasswordGrant(scope, token).filter(grant -> grant.userId().equals(userId)
                && grant.spaceId().equals(spaceId) && grant.revision() == revision);
    }

    private static String passwordGrantSubject(DocumentScope scope) {
        return scope.wireName() + "-password-grant";
    }

    public String getEmailFromToken(String token) {
        return getClaims(token).getSubject();
    }

    public String getClientIpFromToken(String token) {
        return getClaims(token).get("clientIp", String.class);
    }

    public Integer getTagNumberFromToken(String token) {
        Object tagNumber = getClaims(token).get("tagNumber");
        if (tagNumber instanceof Number number) {
            return number.intValue();
        }
        return null;
    }

    public boolean validateToken(String token) {
        try {
            Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token);
            return true;
        } catch (ExpiredJwtException e) {
            log.warn("만료된 JWT 토큰입니다: {}", e.getMessage());
        } catch (JwtException | IllegalArgumentException e) {
            log.warn("유효하지 않은 JWT 토큰입니다: {}", e.getMessage());
        }
        return false;
    }

    private Claims getClaims(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }
}
