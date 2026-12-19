package com.endpoint.frelog.domain.canvas.password;

import com.endpoint.frelog.TestSessions;
import com.endpoint.frelog.domain.auth.session.AuthSessionRepository;
import com.endpoint.frelog.domain.auth.session.AuthSessionService;
import com.endpoint.frelog.domain.auth.session.BrokerRevocations;
import com.endpoint.frelog.domain.canvas.client.CppServerClient;
import com.endpoint.frelog.domain.canvas.dto.CanvasDocument;
import com.endpoint.frelog.domain.canvas.dto.DocumentScope;
import com.endpoint.frelog.domain.canvas.entity.CanvasInfo;
import com.endpoint.frelog.domain.canvas.repository.CanvasInfoRepository;
import com.endpoint.frelog.domain.canvas.service.*;
import com.endpoint.frelog.domain.loadbalancer.dto.AllocateServerResponse;
import com.endpoint.frelog.domain.loadbalancer.service.LoadBalancerService;
import com.endpoint.frelog.domain.user.entity.*;
import com.endpoint.frelog.domain.user.repository.*;
import com.endpoint.frelog.global.security.JwtTokenProvider;
import com.fasterxml.jackson.databind.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.*;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Password grants through the real access endpoint, login sessions and database transactions. */
@SpringBootTest
class PasswordGrantIntegrationTest {
    @MockitoBean CppServerClient cpp;
    @MockitoBean CanvasRedisDocumentReader redis;
    @MockitoBean CanvasElasticsearchService documents;
    @MockitoBean LoadBalancerService loadBalancer;
    @MockitoBean BrokerRevocations revocations;
    @Autowired WebApplicationContext context;
    @Autowired UserRepository users;
    @Autowired UserSessionRepository userSessions;
    @Autowired AuthSessionRepository logins;
    @Autowired AuthSessionService authSessions;
    @Autowired CanvasInfoRepository canvases;
    @Autowired PasswordGrantSessionRepository sessions;
    @Autowired PasswordGrantService grants;
    @Autowired JwtTokenProvider tokens;
    @Autowired JdbcTemplate sql;
    final ObjectMapper json = new ObjectMapper();
    MockMvc mvc;
    User user;
    String login;
    int canvas;
    CanvasDocument doc;

    @BeforeEach void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        sessions.deleteAll(); logins.deleteAll(); userSessions.deleteAll(); users.deleteAll();
        user = new User("grant@example.invalid", "unused", "Grant", 1, Role.ROLE_USER);
        user.setStatus(UserStatus.ACTIVE);
        user = users.save(user);
        login = TestSessions.token(authSessions, user, "127.0.0.1");
        canvas = newCanvas();
        doc = documents.getCanvasDocumentById(canvas).orElseThrow();
        when(loadBalancer.allocateServer()).thenReturn(AllocateServerResponse.of("127.0.0.1", "8000", "8002"));
    }

    int newCanvas() {
        int id = canvases.save(new CanvasInfo()).getCanvasId();
        var document = new CanvasDocument("Locked", id, 999L, CanvasPasswords.hashForStorage("open sesame"), "default");
        document.setVisibility("public");
        when(documents.getCanvasDocumentById(id)).thenReturn(Optional.of(document));
        return id;
    }

    record Reply(int status, String grant, String access, String code) {}

    Reply access(String login, Map<String, ?> body) throws Exception {
        var response = mvc.perform(post("/api/canvases/" + canvas + "/access").header("Authorization", "Bearer " + login)
                .contentType("application/json").content(json.writeValueAsString(body))).andReturn().getResponse();
        JsonNode node = json.readTree(response.getContentAsString());
        return new Reply(response.getStatus(), node.path("canvas_password_token").asText(null), node.path("canvas_access_token").asText(null), node.path("code").asText(null));
    }
    Reply enter() throws Exception { var reply = access(login, Map.of("password", "open sesame")); assertThat(reply.status()).isEqualTo(200); return reply; }
    Reply renew(String grant) throws Exception { return access(login, Map.of("canvas_password_token", grant)); }
    void needsPassword(Reply reply) { assertThat(reply.status()).isEqualTo(403); assertThat(reply.code()).isEqualTo("CANVAS_004"); assertThat(reply.grant()).isNull(); }
    boolean accepted(String grant) { return grants.accepts(DocumentScope.CANVAS, grant, user.getUserId(), canvas, doc.getPasswordRevision()); }
    JsonNode claims(String token) throws Exception { return json.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1])); }
    long secondsLeft(String token) throws Exception { return claims(token).path("exp").asLong() - Instant.now().getEpochSecond(); }
    void set(String column, LocalDateTime value) { sql.update("update space_password_sessions set " + column + "=?", value); }
    static LocalDateTime utc() { return LocalDateTime.now(ZoneOffset.UTC); }

    @Test void everyEntryIssuesAnotherGrantAndMovesTheIdleLimit() throws Exception {
        var first = enter();
        assertThat(secondsLeft(first.grant())).isBetween(4 * 3600L - 30, 4 * 3600L);
        assertThat(secondsLeft(first.access())).isBetween(3600L - 30, 3600L);
        // Almost unused for four hours.
        set("expires_at", utc().plusMinutes(5));
        var second = renew(first.grant());
        assertThat(second.status()).isEqualTo(200);
        assertThat(second.grant()).isNotEqualTo(first.grant());
        assertThat(secondsLeft(second.grant())).isBetween(4 * 3600L - 30, 4 * 3600L);
        assertThat(claims(second.access()).path("authSessionId").asText()).isEqualTo(tokens.getSessionId(login));
        assertThat(sessions.count()).isEqualTo(1);
    }

    @Test void fourUnusedHoursRequireThePasswordAgain() throws Exception {
        var entry = enter();
        set("expires_at", utc().minusSeconds(1));
        needsPassword(renew(entry.grant()));
        assertThat(accepted(entry.grant())).isFalse();
    }

    @Test void useCannotPassTheAbsoluteLimit() throws Exception {
        var entry = enter();
        set("verified_at", utc().minusDays(30).plusMinutes(10));
        var last = renew(entry.grant());
        assertThat(secondsLeft(last.grant())).isBetween(500L, 600L);
        assertThat(secondsLeft(last.access())).isBetween(500L, 600L);
        set("verified_at", utc().minusDays(31)); set("expires_at", utc().minusDays(1));
        needsPassword(renew(last.grant()));
    }

    @Test void aLostResponseCanBeRepeatedAndTabsRenewingTogetherShareTheSuccessor() throws Exception {
        var first = enter();
        var lost = renew(first.grant());
        set("rotated_at", utc().minusHours(1));
        var again = renew(first.grant());
        assertThat(again.status()).isEqualTo(200);
        assertThat(claims(again.grant()).path("rotation")).isEqualTo(claims(lost.grant()).path("rotation"));
        // One tab has moved on; another sent the grant it read a moment earlier.
        assertThat(renew(again.grant()).status()).isEqualTo(200);
        var late = renew(first.grant());
        assertThat(late.status()).isEqualTo(200);
        assertThat(accepted(late.grant())).isTrue();
    }

    @Test void presentingAReplacedGrantEndsTheWholeSession() throws Exception {
        var first = enter();
        var second = renew(first.grant());
        var third = renew(second.grant());
        set("rotated_at", utc().minusMinutes(2));
        assertThat(accepted(first.grant())).isFalse();
        assertThat(accepted(third.grant())).isTrue();
        needsPassword(renew(first.grant()));
        // The revocation survived the failed request.
        assertThat(accepted(third.grant())).isFalse();
        needsPassword(renew(third.grant()));
        verify(revocations).session(tokens.getSessionId(login));
        assertThat(enter().status()).isEqualTo(200);
    }

    @Test void grantsEndWithTheLoginAndCannotMoveToAnother() throws Exception {
        var entry = enter();
        String other = TestSessions.token(authSessions, user, "127.0.0.1");
        needsPassword(access(other, Map.of("canvas_password_token", entry.grant())));
        assertThat(renew(entry.grant()).status()).isEqualTo(200);
        mvc.perform(post("/api/auth/session/logout").header("X-Agora-Session", "1").header("Authorization", "Bearer " + login));
        assertThat(accepted(entry.grant())).isFalse();
        needsPassword(access(other, Map.of("canvas_password_token", entry.grant())));
    }

    @Test void changingThePasswordInvalidatesEveryGrant() throws Exception {
        var entry = enter();
        doc.setPasswordRevision(doc.getPasswordRevision() + 1);
        assertThat(accepted(entry.grant())).isFalse();
        needsPassword(renew(entry.grant()));
    }

    @Test void branchesKeepTheOriginalPasswordTimeAndExpiry() throws Exception {
        var entry = enter();
        set("verified_at", utc().minusDays(29)); set("expires_at", utc().plusMinutes(20));
        int branch = newCanvas();
        long revision = doc.getPasswordRevision();
        var inherited = grants.inherit(DocumentScope.CANVAS, entry.grant(), user.getUserId(), canvas, revision, branch, revision);
        assertThat(inherited.remainingMs()).isBetween(19 * 60_000L, 20 * 60_000L);
        assertThat(sql.queryForObject("select count(*) from space_password_sessions where verified_at<?", Integer.class, utc().minusDays(28))).isEqualTo(2);
        assertThat(grants.accepts(DocumentScope.CANVAS, inherited.token(), user.getUserId(), branch, revision)).isTrue();
        assertThat(grants.accepts(DocumentScope.CANVAS, inherited.token(), user.getUserId(), canvas, revision)).isFalse();
        assertThat(grants.inherit(DocumentScope.CANVAS, "forged", user.getUserId(), canvas, revision, branch, revision)).isNull();
    }

    @Test void anOpenTerminalOutlivesRotationButNotTheSession() throws Exception {
        var first = enter();
        String held = grants.hold(DocumentScope.CANVAS, first.grant());
        renew(renew(first.grant()).grant());
        set("rotated_at", utc().minusMinutes(2));
        assertThat(accepted(first.grant())).isFalse();
        assertThat(accepted(held)).isTrue();
        needsPassword(renew(held));
        set("expires_at", utc().minusSeconds(1));
        assertThat(accepted(held)).isFalse();
    }

    @Test void passwordEntryWithoutALoginSessionIsRefused() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> grants.issue(DocumentScope.CANVAS, user.getUserId(), canvas, 0L, false))
                .isInstanceOf(com.endpoint.frelog.global.exception.CustomException.class);
        assertThat(grants.issue(DocumentScope.CANVAS, user.getUserId(), canvas, 0L, true).token()).isNotBlank();
        grants.cleanup();
        assertThat(sessions.count()).isEqualTo(1);
    }
}
