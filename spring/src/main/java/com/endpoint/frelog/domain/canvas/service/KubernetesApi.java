package com.endpoint.frelog.domain.canvas.service;

import com.endpoint.frelog.domain.canvas.runtime.RuntimeCleanupCoordinator;
import com.endpoint.frelog.global.exception.CustomException;
import com.endpoint.frelog.global.exception.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.concurrent.*;

/**
 * HTTPS calls to the cluster with the token of one canvas's namespace. The server
 * holds no cluster-wide credential: when a canvas has no token yet it leaves a
 * request file, and the access service next to the cluster answers with one.
 */
@Component
public class KubernetesApi {
    private static final Logger log = LoggerFactory.getLogger(KubernetesApi.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final int MAX_JSON = 16_000_000, TOKEN_WAIT_MS = 6000;
    private final ObjectMapper json;
    private final String endpoint;
    private final Path credentials;
    private final Path requests;
    private volatile HttpClient client;

    /** What a Service or a log answered: text only, cut at the caller's limit. */
    public record Reply(int status, String type, String text, boolean truncated) {}

    public KubernetesApi(ObjectMapper json, @Value("${AGORA_KUBE_API:}") String endpoint,
            @Value("${AGORA_KUBE_DIR:/run/agora-kube}") String directory,
            @Value("${AGORA_KUBE_REQUESTS:}") String requests) {
        this.json = json;
        this.endpoint = endpoint.strip().replaceAll("/+$", "");
        this.credentials = Path.of(directory);
        this.requests = requests.isBlank() ? null : Path.of(requests);
    }

    public boolean configured() { return !endpoint.isBlank(); }

    static String namespace(int canvas) { return "agora-canvas-" + canvas; }

    /** null when a GET finds nothing. */
    public JsonNode call(int canvas, String method, String path, Object body) {
        try {
            var request = request(canvas, path).header("Accept", "application/json")
                    .header("Content-Type", method.equals("PATCH") ? "application/merge-patch+json" : "application/json")
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
            var reply = client().send(request, HttpResponse.BodyHandlers.ofInputStream());
            byte[] bytes = read(reply.body(), MAX_JSON);
            int code = reply.statusCode();
            if (code == 404 && method.equals("GET")) return null;
            if (code == 409 || code == 404) throw new CustomException(ErrorCode.KUBE_CONFLICT);
            if (code == 422) throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "Kubernetes 배포 설정을 확인하세요.");
            if (code == 403) throw new CustomException(ErrorCode.ACCESS_DENIED, "Kubernetes 권한 또는 리소스 할당량을 확인하세요.");
            if (code == 401) ask(canvas);
            if (code < 200 || code >= 300) throw new CustomException(ErrorCode.KUBE_UNAVAILABLE);
            return json.readTree(bytes);
        } catch (Exception e) { throw failure(e); }
    }

    /** A log or the answer of a Service, whatever its status. Redirects are not followed. */
    public Reply text(int canvas, String path, int limit) {
        try {
            var reply = client().send(request(canvas, path).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            byte[] bytes = read(reply.body(), limit + 1);
            boolean truncated = bytes.length > limit;
            return new Reply(reply.statusCode(), reply.headers().firstValue("Content-Type").orElse(""),
                    new String(bytes, 0, Math.min(limit, bytes.length), StandardCharsets.UTF_8).replace("\u0000", ""), truncated);
        } catch (Exception e) { throw failure(e); }
    }

    private static CustomException failure(Exception e) {
        if (e instanceof CustomException known) return known;
        if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        else log.warn("Kubernetes request failed ({})", e.toString());
        return new CustomException(ErrorCode.KUBE_UNAVAILABLE);
    }

    /** The request timeout ends with the headers; a body that never ends is cut off here. */
    private static byte[] read(InputStream body, int limit) throws Exception {
        var reading = CompletableFuture.supplyAsync(() -> {
            try { return body.readNBytes(limit); }
            catch (IOException e) { throw new CompletionException(e); }
        }, READERS);
        try { return reading.get(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS); }
        finally { body.close(); }
    }
    private static final ExecutorService READERS = Executors.newVirtualThreadPerTaskExecutor();

    private HttpRequest.Builder request(int canvas, String path) throws Exception {
        return HttpRequest.newBuilder(URI.create(endpoint + path)).timeout(TIMEOUT)
                .header("Authorization", "Bearer " + token(canvas));
    }

    private String token(int canvas) throws Exception {
        Path file = credentials.resolve(canvas + ".token");
        if (requests != null && !Files.exists(file)) {
            ask(canvas);
            for (int waited = 0; waited < TOKEN_WAIT_MS && !Files.exists(file); waited += 250) Thread.sleep(250);
            if (!Files.exists(file)) throw new CustomException(ErrorCode.KUBE_UNAVAILABLE, "Kubernetes에 이 캔버스의 공간을 준비하고 있습니다. 잠시 후 다시 시도하세요.");
        }
        String token = Files.readString(file).strip();
        if (token.isBlank()) throw new CustomException(ErrorCode.KUBE_UNAVAILABLE);
        return token;
    }

    private void ask(int canvas) { leave(canvas + ".request"); }

    private void leave(String name) {
        if (requests == null) return;
        try { Files.write(requests.resolve(name), new byte[0]); }
        catch (IOException e) { log.warn("Kubernetes access request could not be written ({})", e.toString()); }
    }

    /** The canvas is gone: so are its namespace and everything running in it. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void canvasDeleted(RuntimeCleanupCoordinator.Deleted event) {
        if (configured()) leave(event.canvasId() + ".remove");
    }

    private synchronized HttpClient client() throws Exception {
        if (client != null) return client;
        URI server = URI.create(endpoint);
        if (!"https".equals(server.getScheme()) || server.getHost() == null || server.getUserInfo() != null ||
                !server.getPath().isEmpty() || server.getQuery() != null || server.getFragment() != null)
            throw new CustomException(ErrorCode.KUBE_UNAVAILABLE);
        var store = KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null, null);
        try (var file = Files.newInputStream(credentials.resolve("ca.crt"))) {
            int i = 0;
            for (var cert : CertificateFactory.getInstance("X.509").generateCertificates(file))
                store.setCertificateEntry("ca" + i++, cert);
        }
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        var tls = SSLContext.getInstance("TLS");
        tls.init(null, trust.getTrustManagers(), null);
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).sslContext(tls).build();
        return client;
    }
}
