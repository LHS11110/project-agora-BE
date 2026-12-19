package com.endpoint.frelog.global.security;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTokenProviderTest {

    private JwtTokenProvider jwtTokenProvider;
    private static final String SECRET = "this-is-a-very-long-secret-key-for-testing-jwt-token-provider-2026";
    private static final long EXPIRATION_MS = 60000; // 1 minute

    @BeforeEach
    void setUp() {
        jwtTokenProvider = new JwtTokenProvider(SECRET, EXPIRATION_MS);
    }

    @Test
    @DisplayName("JWT 토큰 생성 및 유효성 검증 성공")
    void createAndValidateToken_Success() {
        // given
        String email = "test@agora.com";
        Long userId = 1L;
        String nickname = "테스터";
        String role = "ROLE_USER";

        Integer tagNumber = 1234;
        var user = new com.endpoint.frelog.domain.user.entity.User(email, null, nickname, tagNumber, com.endpoint.frelog.domain.user.entity.Role.ROLE_USER);
        user.setUserId(userId);
        String token = jwtTokenProvider.createUserAccessToken(user, "127.0.0.1", null, "session-1");

        // then
        assertThat(token).isNotBlank();
        assertThat(jwtTokenProvider.validateToken(token)).isTrue();
        assertThat(jwtTokenProvider.getEmailFromToken(token)).isEqualTo(email);
        assertThat(jwtTokenProvider.getTagNumberFromToken(token)).isEqualTo(tagNumber);
        assertThat(jwtTokenProvider.isUserAccessToken(token)).isTrue();
        assertThat(jwtTokenProvider.getSessionId(token)).isEqualTo("session-1");
    }

    @Test
    @DisplayName("캔버스 접근 토큰과 비밀번호 grant는 로그인 access token으로 인정하지 않는다")
    void otherTokenKindsAreNotUserAccessTokens() {
        String canvas = jwtTokenProvider.createCanvasAccessToken("테스터", 1, 1, "127.0.0.1", "server-hash", 0L);
        String grant = jwtTokenProvider.createPasswordGrant(com.endpoint.frelog.domain.canvas.dto.DocumentScope.CANVAS, 1L, 1, 0L, "grant-session", 1L, 60_000L);
        assertThat(jwtTokenProvider.isUserAccessToken(canvas)).isFalse();
        assertThat(jwtTokenProvider.isUserAccessToken(grant)).isFalse();
    }

    @Test
    @DisplayName("캔버스 토큰은 비밀키 길이에 관계없이 C++ 검증기와 동일한 HS256으로 서명한다")
    void canvasToken_UsesHs256ForSupportedKeyLengths() {
        for (String secret : List.of("0123456789abcdef0123456789abcdef", SECRET)) {
            JwtTokenProvider provider = new JwtTokenProvider(secret, EXPIRATION_MS);
            String token = provider.createCanvasAccessToken("테스터", 1234, 1, "127.0.0.1", "server-hash", 0L);
            String header = new String(Base64.getUrlDecoder().decode(token.split("\\.")[0]), StandardCharsets.UTF_8);
            String payload = new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]), StandardCharsets.UTF_8);

            assertThat(header).contains("\"alg\":\"HS256\"");
            assertThat(payload).doesNotContain("\"userId\"");
            assertThat(provider.validateToken(token)).isTrue();
        }
    }

    @Test
    @DisplayName("32바이트 미만의 JWT 비밀키는 거부한다")
    void rejectsShortSecret() {
        assertThatThrownBy(() -> new JwtTokenProvider("short-secret", EXPIRATION_MS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least 32 bytes");
    }

    @Test
    @DisplayName("유효하지 않은 JWT 토큰 검증 시 false 반환")
    void validateToken_Invalid() {
        // given
        String invalidToken = "invalid.token.value";

        // when & then
        assertThat(jwtTokenProvider.validateToken(invalidToken)).isFalse();
    }

    @Test
    @DisplayName("만료된 JWT 토큰 검증 시 false 반환")
    void validateToken_Expired() {
        // given: 만료 시간이 -1000ms인 provider
        JwtTokenProvider expiredProvider = new JwtTokenProvider(SECRET, -1000, -1000, null);
        var user = new com.endpoint.frelog.domain.user.entity.User("test@agora.com", null, "테스터", 1234, com.endpoint.frelog.domain.user.entity.Role.ROLE_USER);
        String token = expiredProvider.createUserAccessToken(user, "127.0.0.1", null, "session-1");

        // when & then
        assertThat(jwtTokenProvider.validateToken(token)).isFalse();
    }
    @Test
    @DisplayName("비밀번호 grant는 사용자·캔버스·비밀번호 revision에 묶이고 이전 세대는 거부한다")
    void passwordGrantsAreBoundAndVersioned() {
        var scope=com.endpoint.frelog.domain.canvas.dto.DocumentScope.CANVAS;
        String grant=jwtTokenProvider.createPasswordGrant(scope,1L,20,7L,"grant-session",3L,60_000L);
        var read=jwtTokenProvider.readPasswordGrant(scope,grant,1L,20,7L).orElseThrow();
        assertThat(read.sessionId()).isEqualTo("grant-session");
        assertThat(read.rotation()).isEqualTo(3L);
        assertThat(jwtTokenProvider.readPasswordGrant(scope,grant,2L,20,7L)).isEmpty();
        assertThat(jwtTokenProvider.readPasswordGrant(scope,grant,1L,21,7L)).isEmpty();
        assertThat(jwtTokenProvider.readPasswordGrant(scope,grant,1L,20,8L)).isEmpty();
        assertThat(jwtTokenProvider.readPasswordGrant(scope,jwtTokenProvider.createPasswordGrant(scope,1L,20,7L,"grant-session",3L,-1000L))).isEmpty();
        var key=new javax.crypto.spec.SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8),"HmacSHA256");
        String old=io.jsonwebtoken.Jwts.builder().subject("canvas-password-grant").claim("userId",1L).claim("canvasId",20)
                .claim("settingsRevision",7L).claim("grantVersion",2L).expiration(new java.util.Date(System.currentTimeMillis()+120000)).signWith(key,io.jsonwebtoken.Jwts.SIG.HS256).compact();
        assertThat(jwtTokenProvider.readPasswordGrant(scope,old)).isEmpty();
    }

    @Test
    @DisplayName("캔버스 토큰은 요청한 로그인 세션을 담고, 로그인 토큰으로는 쓸 수 없다")
    void canvasTokenCarriesRequestLoginSession() {
        var user = new com.endpoint.frelog.domain.user.entity.User("a@agora.com", null, "tester", 1, com.endpoint.frelog.domain.user.entity.Role.ROLE_USER);
        user.setUserId(1L);
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + jwtTokenProvider.createUserAccessToken(user, "127.0.0.1", null, "session-1"));
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
                new org.springframework.web.context.request.ServletRequestAttributes(request));
        try {
            String canvas = jwtTokenProvider.createCanvasAccessToken("tester", 1, 5, "127.0.0.1", "hash", 0L);
            assertThat(canvasClaims(canvas).get(JwtTokenProvider.AUTH_SESSION_CLAIM, String.class)).isEqualTo("session-1");
            assertThat(jwtTokenProvider.isUserAccessToken(canvas)).isFalse();
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
        // Bots and background work have no login session to bind.
        String detached = jwtTokenProvider.createCanvasAccessToken("tester", 1, 5, "127.0.0.1", "hash", 0L);
        assertThat(canvasClaims(detached).get(JwtTokenProvider.AUTH_SESSION_CLAIM, String.class)).isNull();
    }

    private io.jsonwebtoken.Claims canvasClaims(String token) {
        var key = new javax.crypto.spec.SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        return io.jsonwebtoken.Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
    }
}
