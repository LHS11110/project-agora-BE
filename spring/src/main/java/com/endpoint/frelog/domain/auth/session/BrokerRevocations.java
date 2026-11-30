package com.endpoint.frelog.domain.auth.session;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManagerFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Tells the broker to close live canvas/workspace sockets when the access behind them is revoked,
 * so revocation applies immediately instead of waiting for the socket's token to expire.
 * Closed clients reconnect through {@code /access}; only those that are still authorized get back in.
 * Notices are sent after the revoking transaction commits, off the request thread, and never fail it.
 */
@Component
public class BrokerRevocations {
    private static final Logger log = LoggerFactory.getLogger(BrokerRevocations.class);
    private static final String PATH = "/internal/broker/disconnect";

    private final RestClient restClient;
    private final URI endpoint;
    private final String internalToken;
    private final ExecutorService sender = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "broker-revocations");
        thread.setDaemon(true);
        return thread;
    });

    @Autowired
    public BrokerRevocations(@Value("${app.cpp.internal-api-token:}") String internalToken,
                             @Value("${app.service-tls-ca}") String caPath,
                             @Value("${app.wall.cpp-api-origin}") String wallOrigin) throws Exception {
        var trustStore = KeyStore.getInstance(KeyStore.getDefaultType());
        trustStore.load(null);
        try (var input = Files.newInputStream(Path.of(caPath))) {
            int index = 0;
            for (var certificate : CertificateFactory.getInstance("X.509").generateCertificates(input)) {
                trustStore.setCertificateEntry("service-ca-" + index++, certificate);
            }
        }
        var trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trustStore);
        var sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, trustManagers.getTrustManagers(), null);
        var tls = new SSLParameters();
        tls.setProtocols(new String[]{"TLSv1.3"});
        var httpClient = HttpClient.newBuilder().sslParameters(tls).sslContext(sslContext)
                .connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER).build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(3));
        this.restClient = RestClient.builder().requestFactory(requestFactory).build();
        this.endpoint = URI.create(wallOrigin.replaceAll("/$", "") + PATH);
        this.internalToken = internalToken;
    }

    /** For tests: posts through the given client. */
    BrokerRevocations(RestClient restClient, URI endpoint, String internalToken) {
        this.restClient = restClient;
        this.endpoint = endpoint;
        this.internalToken = internalToken;
    }

    /** Closes the sockets opened under one login session. */
    public void session(String sessionId) {
        if (sessionId != null && !sessionId.isBlank()) send(Map.of("session_id", sessionId));
    }

    /** Closes every socket of a user, except those opened under {@code keepSessionId} (null keeps none). */
    public void userExcept(Long userId, String keepSessionId) {
        if (userId == null || userId <= 0) return;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("user_id", userId);
        if (keepSessionId != null && !keepSessionId.isBlank()) body.put("keep_session_id", keepSessionId);
        send(body);
    }

    public void user(Long userId) {
        userExcept(userId, null);
    }

    private void send(Map<String, Object> body) {
        Runnable post = () -> sender.execute(() -> post(body));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { post.run(); }
            });
        } else {
            post.run();
        }
    }

    void post(Map<String, Object> body) {
        if (internalToken == null || internalToken.isBlank()) return;
        try {
            restClient.post().uri(endpoint)
                    .header("X-Agora-Internal-Token", internalToken)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();
        } catch (Exception e) {
            // Logged without the body: it names users and sessions.
            log.warn("브로커에 세션 종료를 알리지 못했습니다: {}", e.getMessage());
        }
    }
}
