package com.endpoint.frelog.domain.canvas.service;

import com.endpoint.frelog.domain.canvas.dto.DocumentScope;
import com.endpoint.frelog.global.exception.CustomException;
import com.endpoint.frelog.global.exception.ErrorCode;
import com.endpoint.frelog.domain.canvas.client.CppRuntimeClient;
import com.endpoint.frelog.domain.canvas.repository.CanvasInfoRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;

@Service
public class CanvasRuntimeService {
    private static final Logger log = LoggerFactory.getLogger(CanvasRuntimeService.class);
    private static final Set<String> LANGUAGES = Set.of("python", "javascript", "c", "cpp", "bash", "java", "rust", "lean4");
    private static final int MAX_CODE_BYTES = 65536;
    private static final int MAX_RESPONSE_BYTES = 400000;
    private final ObjectMapper json = new ObjectMapper();
    private final String socketPath;
    private final CppRuntimeClient cppRuntime;
    private final CanvasInfoRepository canvasInfoRepository;

    @Autowired
    public CanvasRuntimeService(@Value("${AGORA_RUNTIME_SOCKET:/run/agora-runtime/manager.sock}") String socketPath,
                                CppRuntimeClient cppRuntime, CanvasInfoRepository canvasInfoRepository) {
        this.socketPath = socketPath;
        this.cppRuntime = cppRuntime;
        this.canvasInfoRepository = canvasInfoRepository;
    }

    // The local constructor remains useful for isolated manager protocol fixtures.
    CanvasRuntimeService(String socketPath) {
        this.socketPath = socketPath;
        this.cppRuntime = null;
        this.canvasInfoRepository = null;
    }

    public Map<String, Object> execute(Integer canvasId, String language, String code) {
        return execute(canvasId, language, code, null);
    }

    public Map<String, Object> execute(Integer canvasId, String language, String code, String stdin) {
        return executeRequest(canvasId, language, code, stdin, false);
    }

    public Map<String, Object> execute(Integer canvasId, String language, String code, String stdin,
                                       Long userId, Long settingsRevision, String objectId) {
        return executeRequest(canvasId, language, code, stdin, false, userId, settingsRevision, objectId);
    }

    public Map<String, Object> build(Integer canvasId, String language, String code) {
        return executeRequest(canvasId, language, code, null, true);
    }

    public Map<String, Object> build(Integer canvasId, String language, String code,
                                     Long userId, Long settingsRevision, String objectId) {
        return executeRequest(canvasId, language, code, null, true, userId, settingsRevision, objectId);
    }

    private Map<String, Object> executeRequest(Integer canvasId, String language, String code, String stdin, boolean build) {
        return executeRequest(canvasId, language, code, stdin, build, null, null, null);
    }

    private Map<String, Object> executeRequest(Integer canvasId, String language, String code, String stdin, boolean build,
                                               Long userId, Long settingsRevision, String objectId) {
        if (stdin != null && stdin.getBytes(StandardCharsets.UTF_8).length > 65536) {
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "표준 입력은 64KB 이하여야 합니다.");
        }
        if (language == null || !LANGUAGES.contains(language) || code == null ||
                code.getBytes(StandardCharsets.UTF_8).length > MAX_CODE_BYTES) {
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "지원하는 언어와 64KB 이하의 코드를 입력하세요.");
        }
        var payload = new java.util.HashMap<String, Object>();
        payload.put("canvasId", canvasId); payload.put("language", language); payload.put("code", code);
        if (stdin != null) payload.put("stdin", stdin);
        if (build) payload.put("action", "build");
        addBrokerAuthorization(payload, userId, settingsRevision, objectId);
        return exchange(payload);
    }

    public Map<String, Object> terminal(Integer canvasId, Long owner, String terminal, String operation,
            String data, Integer cols, Integer rows, Long offset) {
        return terminal(canvasId, owner, terminal, operation, data, cols, rows, offset, false, "", null);
    }

    public Map<String, Object> terminal(Integer canvasId, Long owner, String terminal, String operation,
            String data, Integer cols, Integer rows, Long offset, boolean isAdmin, String nickname,
            Map<String, Object> account) {
        if (terminal == null || !terminal.matches("[a-zA-Z0-9_-]{1,128}") || operation == null ||
                !Set.of("open","poll","input","resize","close").contains(operation) || data == null ||
                data.getBytes(StandardCharsets.UTF_8).length > 8192 || cols == null || cols < 2 || cols > 300 ||
                rows == null || rows < 2 || rows > 150 || offset == null || offset < 0) {
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE,"터미널 요청과 크기를 확인하세요.");
        }
        var payload = new java.util.HashMap<String, Object>();
        payload.put("canvasId", canvasId);
        payload.put("action", "terminal");
        payload.put("owner", owner);
        payload.put("terminal", terminal);
        payload.put("operation", operation);
        payload.put("data", data);
        payload.put("cols", cols);
        payload.put("rows", rows);
        payload.put("offset", offset);
        payload.put("isAdmin", isAdmin);
        payload.put("nickname", nickname == null ? "" : nickname);
        if (account != null) payload.put("account", account);
        return exchange(payload);
    }

    public TerminalBridge attachTerminal(Integer canvasId, Long owner, String terminal, int cols, int rows, long offset,
            java.util.function.Consumer<Map<String,Object>> receive, Runnable disconnected) throws IOException {
        return attachTerminal(canvasId, owner, terminal, cols, rows, offset, false, "", null, receive, disconnected);
    }

    public TerminalBridge attachTerminal(Integer canvasId, Long owner, String terminal, int cols, int rows, long offset,
            boolean isAdmin, String nickname, Map<String, Object> account,
            java.util.function.Consumer<Map<String,Object>> receive, Runnable disconnected) throws IOException {
        var initial = new java.util.HashMap<String, Object>();
        initial.put("canvasId", canvasId);
        initial.put("action", "terminal_attach");
        initial.put("owner", owner);
        initial.put("terminal", terminal);
        initial.put("operation", "open");
        initial.put("data", "");
        initial.put("cols", cols);
        initial.put("rows", rows);
        initial.put("offset", offset);
        initial.put("isAdmin", isAdmin);
        initial.put("nickname", nickname == null ? "" : nickname);
        if (account != null) initial.put("account", account);
        return new TerminalBridge(initial, receive, disconnected);
    }

    public Map<String, Object> terminalAccount(Integer canvasId, Long owner, boolean isAdmin, String nickname,
            String operation, Map<String, Object> account) {
        if (owner == null || owner <= 0 || !Set.of("get", "upsert").contains(operation)) {
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "터미널 계정 요청이 올바르지 않습니다.");
        }
        if ("upsert".equals(operation) && account == null) {
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "터미널 계정 설정을 입력하세요.");
        }
        var payload = new java.util.HashMap<String, Object>();
        payload.put("canvasId", canvasId);
        payload.put("action", "terminal_account");
        payload.put("owner", owner);
        payload.put("operation", operation);
        payload.put("isAdmin", isAdmin);
        payload.put("nickname", nickname == null ? "" : nickname);
        if (account != null) payload.put("account", account);
        return exchange(payload);
    }

    public final class TerminalBridge implements AutoCloseable {
        private final SocketChannel channel;
        private final Object writer = new Object();
        private volatile boolean closed;
        TerminalBridge(Map<String,Object> initial, java.util.function.Consumer<Map<String,Object>> receive, Runnable disconnected) throws IOException {
            channel=SocketChannel.open(StandardProtocolFamily.UNIX);
            try { channel.connect(UnixDomainSocketAddress.of(socketPath));send(initial); }
            catch(IOException error){channel.close();throw error;}
            Thread.ofVirtual().name("terminal-output").start(()->{
                try {
                    var line=new ByteArrayOutputStream();var input=ByteBuffer.allocate(8192);
                    while(!closed){
                        int count=channel.read(input);if(count<0)break;input.flip();
                        while(input.hasRemaining()){
                            byte b=input.get();
                            if(b=='\n'){
                                Map<String,Object> frame=json.readValue(line.toByteArray(),new TypeReference<>(){});line.reset();
                                if(frame.containsKey("error")){
                                    receive.accept(Map.of("type","error","retryable",false,"message",String.valueOf(frame.getOrDefault("message","터미널 연결에 실패했습니다."))));
                                    throw new IOException("Terminal unavailable");
                                }
                                receive.accept(frame);
                            }else{if(line.size()>=100000)throw new IOException("Terminal frame too large");line.write(b);}
                        }
                        input.clear();
                    }
                }catch(Exception ignored){}finally{close();disconnected.run();}
            });
        }
        public void send(Map<String,Object> frame) throws IOException {
            byte[] bytes=(json.writeValueAsString(frame)+"\n").getBytes(StandardCharsets.UTF_8);
            if(bytes.length>60000)throw new IOException("Terminal input too large");
            synchronized(writer){if(closed)throw new IOException("Terminal closed");var buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())channel.write(buffer);}
        }
        public void close(){closed=true;try{channel.close();}catch(IOException ignored){}}
    }

    public Map<String, Object> desktop(Integer canvasId, Map<String, Object> request) {
        if (canvasId == null || canvasId <= 0 || request == null) {
            throw new IllegalArgumentException("Invalid desktop request");
        }
        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("action", "desktop");
        payload.put("canvasId", canvasId);
        payload.put("request", request);
        return exchange(payload);
    }

    public DesktopBridge attachDesktop(Integer canvasId, Long owner, String mode, String sessionId,
                                       int width, int height, boolean isAdmin, String nickname,
                                       java.util.function.Consumer<byte[]> onBinary,
                                       java.util.function.Consumer<Map<String, Object>> onAck,
                                       Runnable disconnected) throws IOException {
        return attachDesktop(canvasId, owner, mode, sessionId, width, height, isAdmin, nickname,
                false, "rfb", 5000, 60, onBinary, onAck, disconnected);
    }

    public DesktopBridge attachDesktop(Integer canvasId, Long owner, String mode, String sessionId,
                                       int width, int height, boolean isAdmin, String nickname,
                                       boolean webCodecs, String transport, int bitrateKbps, int fps,
                                       java.util.function.Consumer<byte[]> onBinary,
                                       java.util.function.Consumer<Map<String, Object>> onAck,
                                       Runnable disconnected) throws IOException {
        Map<String, Object> initial = new java.util.HashMap<>();
        initial.put("action", "desktop_attach");
        initial.put("canvasId", canvasId);
        initial.put("owner", owner);
        initial.put("mode", mode);
        initial.put("sessionId", sessionId);
        initial.put("width", width);
        initial.put("height", height);
        initial.put("isAdmin", isAdmin);
        initial.put("nickname", nickname == null ? "" : nickname);
        initial.put("webCodecs", webCodecs);
        initial.put("transport", "rfb".equals(transport) ? "rfb" : "auto");
        initial.put("bitrateKbps", Math.max(500, Math.min(20000, bitrateKbps)));
        initial.put("fps", Math.max(15, Math.min(60, fps)));
        return new DesktopBridge(initial, onBinary, onAck, disconnected);
    }

    public final class DesktopBridge implements AutoCloseable {
        private final SocketChannel channel;
        private final Object writer = new Object();
        private volatile boolean closed;

        DesktopBridge(Map<String, Object> initial,
                      java.util.function.Consumer<byte[]> onBinary,
                      java.util.function.Consumer<Map<String, Object>> onAck,
                      Runnable disconnected) throws IOException {
            channel = SocketChannel.open(StandardProtocolFamily.UNIX);
            try {
                channel.connect(UnixDomainSocketAddress.of(socketPath));
                byte[] header = (json.writeValueAsString(initial) + "\n").getBytes(StandardCharsets.UTF_8);
                var buf = ByteBuffer.wrap(header);
                while (buf.hasRemaining()) channel.write(buf);
            } catch (IOException error) {
                channel.close();
                throw error;
            }
            Thread.ofVirtual().name("desktop-stream").start(() -> {
                try {
                    var ackLine = new ByteArrayOutputStream();
                    var input = ByteBuffer.allocate(131072);
                    boolean acked = false;
                    boolean framedH264 = false;
                    var frameBuf = new ByteArrayOutputStream();
                    int expectedLen = -1;
                    byte[] lenBytes = new byte[4];
                    int lenPos = 0;
                    while (!closed) {
                        int count = channel.read(input);
                        if (count < 0) break;
                        input.flip();
                        if (!acked) {
                            while (input.hasRemaining() && !acked) {
                                byte b = input.get();
                                if (b == '\n') {
                                    Map<String, Object> ack = json.readValue(ackLine.toByteArray(), new TypeReference<>() {});
                                    acked = true;
                                    framedH264 = "h264".equals(ack.get("transport"));
                                    onAck.accept(ack);
                                    if (!Boolean.TRUE.equals(ack.get("ok"))) return;
                                } else {
                                    if (ackLine.size() >= 65536) throw new IOException("Desktop ack too large");
                                    ackLine.write(b);
                                }
                            }
                        }
                        if (acked && input.hasRemaining()) {
                            if (framedH264) {
                                // Emit exact length-prefixed H.264 access units so WebCodecs receives complete frames.
                                while (input.hasRemaining()) {
                                    if (expectedLen < 0) {
                                        lenBytes[lenPos++] = input.get();
                                        if (lenPos == 4) {
                                            expectedLen = ((lenBytes[0] & 0xFF) << 24)
                                                | ((lenBytes[1] & 0xFF) << 16)
                                                | ((lenBytes[2] & 0xFF) << 8)
                                                | (lenBytes[3] & 0xFF);
                                            lenPos = 0;
                                            if (expectedLen <= 0 || expectedLen > 2 * 1024 * 1024) {
                                                throw new IOException("Invalid H.264 frame size: " + expectedLen);
                                            }
                                            frameBuf.reset();
                                        }
                                    } else {
                                        int need = expectedLen - frameBuf.size();
                                        int take = Math.min(need, input.remaining());
                                        byte[] slice = new byte[take];
                                        input.get(slice);
                                        frameBuf.write(slice);
                                        if (frameBuf.size() == expectedLen) {
                                            onBinary.accept(frameBuf.toByteArray());
                                            frameBuf.reset();
                                            expectedLen = -1;
                                        }
                                    }
                                }
                            } else {
                                byte[] chunk = new byte[input.remaining()];
                                input.get(chunk);
                                onBinary.accept(chunk);
                            }
                        }
                        input.clear();
                    }
                } catch (Exception ignored) {
                } finally {
                    close();
                    disconnected.run();
                }
            });
        }

        public void sendBytes(byte[] bytes) throws IOException {
            if (bytes == null || bytes.length == 0) return;
            sendBuffer(ByteBuffer.wrap(bytes));
        }

        public void sendBuffer(ByteBuffer payload) throws IOException {
            if (payload == null || !payload.hasRemaining()) return;
            synchronized (writer) {
                if (closed) throw new IOException("Desktop closed");
                while (payload.hasRemaining()) channel.write(payload);
            }
        }

        @Override
        public void close() {
            closed = true;
            try { channel.close(); } catch (IOException ignored) {}
        }
    }

    public Map<String,Object> notebook(Integer canvasId,String objectId,String operation,String code) {
        return notebook(canvasId,objectId,operation,code,null,null);
    }

    public Map<String,Object> notebook(Integer canvasId,String objectId,String operation,String code,
                                       Long userId,Long settingsRevision) {
        if(objectId==null||!objectId.matches("[a-zA-Z0-9_-]{1,128}")||!Set.of("prepare","execute","reset").contains(operation==null?"":operation)||code==null||code.getBytes(StandardCharsets.UTF_8).length>65536)
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE,"노트북 요청을 확인하세요.");
        var payload = new java.util.HashMap<String,Object>();
        payload.put("canvasId",canvasId);payload.put("action","notebook");payload.put("operation",operation);payload.put("notebook",objectId);payload.put("code",code);
        if ("execute".equals(operation)) addBrokerAuthorization(payload,userId,settingsRevision,objectId);
        return exchange(payload);
    }

    private static final java.util.regex.Pattern OBJECT_ID = java.util.regex.Pattern.compile("[a-zA-Z0-9_-]{1,128}");

    public Map<String, Object> container(Integer canvasId, String operation, String objectId, Map<String, Object> image,
            String command, java.util.List<String> env, Integer tail, java.util.List<String> containers, java.util.List<String> images) {
        return container(canvasId, operation, objectId, image, command, env, tail, containers, images, null, null, null);
    }

    /** Topology keys and the object role each list holds; the guest validates the rest. */
    public static final Map<String, String> NETWORK_ROLES = Map.of("switches", "network-switch", "routers", "network-router",
            "balancers", "network-lb", "acls", "network-acl", "containers", "container");
    private static final int MAX_TOPOLOGY_BYTES = 150_000;

    /** Every object a drawn topology names, with the role it must have on the canvas. */
    public static Map<String, String> topologyObjects(Map<String, Object> topology) {
        var found = new java.util.LinkedHashMap<String, String>();
        if (topology == null) return found;
        for (var entry : NETWORK_ROLES.entrySet()) {
            if (!(topology.get(entry.getKey()) instanceof java.util.List<?> list)) continue;
            if (list.size() > 128) throw invalidContainer("네트워크 구성이 너무 큽니다.");
            for (Object node : list) {
                if (!(node instanceof Map<?, ?> map) || !(map.get("id") instanceof String id) || !OBJECT_ID.matcher(id).matches())
                    throw invalidContainer("네트워크 객체를 확인하세요.");
                if (found.put(id, entry.getValue()) != null) throw invalidContainer("네트워크 객체가 중복되었습니다.");
            }
        }
        return found;
    }

    private Map<String, Object> networkTopology(Map<String, Object> topology) {
        if (topology == null) throw invalidContainer("네트워크 구성이 필요합니다.");
        if (!Set.of("switches", "routers", "balancers", "acls", "containers", "links").containsAll(topology.keySet()))
            throw invalidContainer("네트워크 구성을 확인하세요.");
        topologyObjects(topology);
        try {
            if (json.writeValueAsBytes(topology).length > MAX_TOPOLOGY_BYTES) throw invalidContainer("네트워크 구성이 너무 큽니다.");
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw invalidContainer("네트워크 구성을 확인하세요.");
        }
        return topology;
    }

    private static Long networkBasis(Long basis) {
        if (basis != null && basis < 0) throw invalidContainer("네트워크 구성의 기준 버전을 확인하세요.");
        return basis;
    }

    public Map<String, Object> container(Integer canvasId, String operation, String objectId, Map<String, Object> image,
            String command, java.util.List<String> env, Integer tail, java.util.List<String> containers, java.util.List<String> images,
            Map<String, Object> topology, Long basis, Boolean network) {
        var request = new java.util.LinkedHashMap<String, Object>();
        request.put("operation", operation);
        switch (operation == null ? "" : operation) {
            case "status" -> {
                if (Boolean.TRUE.equals(network)) request.put("network", true);
                request.put("containers", boundedIds(containers));
                if (images != null && (images.size() > 200 || images.stream().anyMatch(value -> value == null || value.isBlank() || value.length() > 255)))
                    throw invalidContainer("이미지 목록을 확인하세요.");
                request.put("images", images == null ? java.util.List.of() : images);
            }
            case "image_prepare", "image_remove" -> request.put("image", containerImage(image));
            case "start" -> {
                request.put("container", containerId(objectId));
                request.put("image", containerImage(image));
                request.put("command", boundedCommand(command, false));
                if (env != null && (env.size() > 32 || env.stream().anyMatch(value -> value == null || value.length() > 1100)))
                    throw invalidContainer("환경 변수는 32개, 각 1100자 이하로 입력하세요.");
                request.put("env", env == null ? java.util.List.of() : env);
                if (topology != null) request.put("topology", networkTopology(topology));
                if (networkBasis(basis) != null) request.put("basis", basis);
            }
            case "network_apply" -> {
                request.put("topology", networkTopology(topology));
                if (networkBasis(basis) != null) request.put("basis", basis);
            }
            case "network_status" -> request.put("object", containerId(objectId));
            case "stop", "remove" -> request.put("container", containerId(objectId));
            // Containers whose objects were deleted; the caller has checked that they are gone.
            case "prune" -> {
                if (containers == null || containers.isEmpty()) return Map.of("stopped", java.util.List.of());
                request.put("containers", boundedIds(containers));
            }
            case "logs" -> {
                request.put("container", containerId(objectId));
                int lines = tail == null ? 200 : tail;
                if (lines < 1 || lines > 500) throw invalidContainer("로그 줄 수는 1~500이어야 합니다.");
                request.put("tail", lines);
            }
            case "exec" -> {
                request.put("container", containerId(objectId));
                request.put("command", boundedCommand(command, true));
            }
            default -> throw invalidContainer("지원하지 않는 컨테이너 요청입니다.");
        }
        return exchange(Map.of("canvasId", canvasId, "action", "container", "request", request));
    }

    public Map<String,Object> paas(Integer canvasId, String operation, String objectId, Map<String,Object> app) {
        var request = new java.util.LinkedHashMap<String,Object>();
        request.put("operation", operation);
        request.put("container", containerId(objectId));
        if ("paas_deploy".equals(operation) || "paas_scale".equals(operation)) {
            var fields = "paas_scale".equals(operation) ? java.util.Set.of("instances")
                    : java.util.Set.of("image","port","route","memory","env","instances");
            if (app == null || !fields.equals(app.keySet()) || !(app.get("instances") instanceof Integer count)
                    || count < 0 || count > 12) throw invalidContainer("앱 설정과 인스턴스 수를 확인하세요.");
            if ("paas_deploy".equals(operation) && (!(app.get("image") instanceof String image) || image.length()>255
                    || !(app.get("env") instanceof String env) || env.length()>8192
                    || !(app.get("port") instanceof Integer port) || port<1 || port>65535
                    || !(app.get("route") instanceof Integer route) || route<1024 || route>65535
                    || !(app.get("memory") instanceof Integer memory) || memory<32 || memory>2048))
                throw invalidContainer("이미지, 환경 변수, 포트 및 메모리를 확인하세요.");
            request.put("spec", app);
        }
        return exchange(Map.of("canvasId",canvasId,"action","container","request",request));
    }

    /** Live resource use of a canvas VM; the manager never boots a stopped VM for it. */
    public Map<String, Object> metrics(Integer canvasId, Long since, Boolean detail) {
        var request = new java.util.LinkedHashMap<String, Object>();
        if (since != null) {
            if (since < 0 || since > 9_007_199_254_740_991L) throw invalidContainer("모니터링 기준 시각을 확인하세요.");
            request.put("since", since);
        }
        request.put("detail", !Boolean.FALSE.equals(detail));
        return exchange(Map.of("canvasId", canvasId, "action", "metrics", "request", request));
    }

    private static CustomException invalidContainer(String message) {
        return new CustomException(ErrorCode.INVALID_INPUT_VALUE, message);
    }

    private static String containerId(String value) {
        if (value == null || !OBJECT_ID.matcher(value).matches()) throw invalidContainer("컨테이너 객체를 확인하세요.");
        return value;
    }

    private static java.util.List<String> boundedIds(java.util.List<String> values) {
        if (values == null) return java.util.List.of();
        if (values.size() > 200) throw invalidContainer("상태를 확인할 객체가 너무 많습니다.");
        values.forEach(CanvasRuntimeService::containerId);
        return values;
    }

    private static String boundedCommand(String value, boolean required) {
        String command = value == null ? "" : value;
        if (command.length() > 4096 || (required && command.isBlank())) throw invalidContainer("명령은 1~4096자로 입력하세요.");
        return command;
    }

    private static final int MAX_BUILD_BYTES = 384 * 1024;

    private static boolean isDockerfile(Object value) {
        return value instanceof String text && !text.isBlank() && text.getBytes(StandardCharsets.UTF_8).length <= 65536;
    }

    /** Texts by relative path; the VM checks the paths again. Returns their size. */
    private static int putBuildFiles(Map<String, Object> spec, Object value) {
        if (value == null) return 0;
        if (!(value instanceof Map<?, ?> files) || files.size() > 80) throw invalidContainer("빌드 파일은 80개까지 넣을 수 있습니다.");
        var texts = new java.util.LinkedHashMap<String, Object>();
        long bytes = 0;
        for (var file : files.entrySet()) {
            if (!(file.getKey() instanceof String path) || path.isBlank() || path.length() > 200 || path.startsWith("/")
                    || java.util.Arrays.asList(path.split("/", -1)).stream().anyMatch(part -> part.isEmpty() || part.equals(".") || part.equals(".."))
                    || !(file.getValue() instanceof String text))
                throw invalidContainer("빌드 파일 이름을 확인하세요.");
            bytes += text.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_BUILD_BYTES) throw invalidContainer("빌드 파일은 모두 합쳐 384KB 이하여야 합니다.");
            texts.put(path, text);
        }
        spec.put("files", texts);
        return (int) bytes;
    }

    private static Map<String, Object> containerImage(Map<String, Object> image) {
        if (image == null) throw invalidContainer("컨테이너에 이미지 객체를 연결하세요.");
        Object source = image.get("source");
        if ("registry".equals(source) && image.get("reference") instanceof String reference
                && !reference.isBlank() && reference.length() <= 255 && image.size() == 2)
            return Map.of("source", "registry", "reference", reference);
        if ("dockerfile".equals(source) && isDockerfile(image.get("dockerfile"))
                && Set.of("source", "dockerfile", "files", "requires", "owner").containsAll(image.keySet())) {
            var spec = new java.util.LinkedHashMap<String, Object>(Map.of("source", "dockerfile", "dockerfile", image.get("dockerfile")));
            // Code objects that the Dockerfile copies, and the images it starts from (compilers, packages).
            int bytes = putBuildFiles(spec, image.get("files"));
            if (image.get("owner") != null) {
                if (!(image.get("owner") instanceof String owner)) throw invalidContainer("빌드 요청을 확인하세요.");
                spec.put("owner", containerId(owner));
            }
            if (image.get("requires") != null) {
                if (!(image.get("requires") instanceof java.util.List<?> stages) || stages.size() > 4) throw invalidContainer("빌드 요청을 확인하세요.");
                var requires = new java.util.ArrayList<Map<String, Object>>();
                for (Object raw : stages) {
                    if (!(raw instanceof Map<?, ?> stage) || !Set.of("dockerfile", "files").containsAll(stage.keySet()) || !isDockerfile(stage.get("dockerfile")))
                        throw invalidContainer("빌드 요청을 확인하세요.");
                    var entry = new java.util.LinkedHashMap<String, Object>(Map.of("dockerfile", stage.get("dockerfile")));
                    bytes += putBuildFiles(entry, stage.get("files"));
                    requires.add(entry);
                }
                spec.put("requires", requires);
            }
            if (bytes > MAX_BUILD_BYTES) throw invalidContainer("빌드 파일은 모두 합쳐 384KB 이하여야 합니다.");
            return spec;
        }
        throw invalidContainer("이미지는 레지스트리 이름 또는 64KB 이하의 Dockerfile로 지정하세요.");
    }

    private static CustomException containerFailure(String code, Object message) {
        String detail = message instanceof String text && !text.isBlank() ? text : null;
        return switch (code) {
            case "CONTAINER_REQUEST_INVALID" -> new CustomException(ErrorCode.INVALID_INPUT_VALUE, detail == null ? "컨테이너 요청을 확인하세요." : detail);
            case "CONTAINER_NETWORK_MISSING" -> new CustomException(ErrorCode.RUNTIME_VM_UNAVAILABLE,
                    "이 캔버스 VM에는 네트워크 기능 도구가 아직 없습니다. 운영자가 게스트 이미지를 업그레이드해야 합니다.");
            case "CONTAINER_ENGINE_MISSING" -> new CustomException(ErrorCode.RUNTIME_VM_UNAVAILABLE,
                    "이 캔버스 VM에는 컨테이너 엔진이 아직 없습니다. 운영자가 게스트 이미지를 업그레이드해야 합니다.");
            case "CONTAINER_AGENT_UPGRADE_REQUIRED" -> new CustomException(ErrorCode.RUNTIME_VM_UNAVAILABLE,
                    "실행 중인 캔버스 VM이 이전 버전입니다. VM이 종료된 뒤 다시 시도해주세요. 종료 시점은 실행 환경 설정의 VM 유지 시간을 따릅니다.");
            default -> new CustomException(ErrorCode.RUNTIME_VM_UNAVAILABLE,
                    detail == null ? "컨테이너 엔진을 사용할 수 없습니다." : "컨테이너 엔진 오류: " + detail);
        };
    }

    public Map<String, Object> settings(Integer canvasId) {
        return exchange(Map.of("canvasId", canvasId, "action", "settings_get"));
    }

    public Map<String, Object> configure(Integer canvasId, String language, Map<String, Object> config, Long revision) {
        if (language == null || !LANGUAGES.contains(language) || config == null || config.size() > 12 || revision == null || revision < 0) {
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "실행 언어와 옵션, 설정 버전을 확인하세요.");
        }
        return exchange(Map.of("canvasId", canvasId, "action", "settings_set", "language", language, "config", config, "revision", revision));
    }

    public Map<String, Object> resources(Integer canvasId, String template, Long revision) {
        if (template == null || !Set.of("small", "medium", "large").contains(template) || revision == null || revision < 0) {
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "VM 리소스 템플릿과 설정 버전을 확인하세요.");
        }
        return exchange(Map.of("canvasId", canvasId, "action", "resources_set", "template", template, "revision", revision));
    }

    public Map<String, Object> backend(Integer canvasId, String backend, Long revision) {
        if (backend == null || !Set.of("cloud-hypervisor", "qemu").contains(backend) || revision == null || revision < 0) {
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "VM 백엔드와 설정 버전을 확인하세요.");
        }
        return exchange(Map.of("canvasId", canvasId, "action", "backend_set", "backend", backend, "revision", revision));
    }

    public Map<String, Object> gpu(Integer canvasId, Map<String, Object> request) {
        if (request == null || !(request.getOrDefault("operation", "status") instanceof String op)
                || !Set.of("status", "cuda_check", "python_cuda", "jobs").contains(op)) {
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "GPU 요청을 확인하세요.");
        }
        return exchange(Map.of("canvasId", canvasId, "action", "gpu", "request", request));
    }

    public Map<String, Object> disk(Integer canvasId, Integer sizeGiB, Long revision) {
        if (sizeGiB == null || !Set.of(6, 12, 24).contains(sizeGiB) || revision == null || revision < 0) {
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "디스크 용량과 설정 버전을 확인하세요.");
        }
        return exchange(Map.of("canvasId", canvasId, "action", "disk_set", "sizeGiB", sizeGiB, "revision", revision));
    }

    public Map<String, Object> installJavaDependencies(Integer canvasId) {
        return exchange(Map.of("canvasId",canvasId,"action","java_dependencies"));
    }

    public void delete(Integer canvasId) {
        if (!Boolean.TRUE.equals(exchange(Map.of("canvasId",canvasId,"action","delete")).get("deleted"))) {
            throw new CustomException(ErrorCode.RUNTIME_VM_UNAVAILABLE);
        }
    }

    public Map<String, Object> reset(Integer canvasId) {
        return exchange(Map.of("canvasId", canvasId, "action", "reset"));
    }

    public Map<String, Object> executeStream(Integer canvasId, String language, String code, String stdin,
                                              java.util.function.Consumer<Map<String, Object>> onOutput) {
        return executeStream(canvasId,language,code,stdin,null,null,null,onOutput);
    }

    public Map<String, Object> executeStream(Integer canvasId, String language, String code, String stdin,
                                              Long userId, Long settingsRevision, String objectId,
                                              java.util.function.Consumer<Map<String, Object>> onOutput) {
        if (language == null || !LANGUAGES.contains(language) || code == null || code.getBytes(StandardCharsets.UTF_8).length > MAX_CODE_BYTES ||
                (stdin != null && stdin.getBytes(StandardCharsets.UTF_8).length > 65536)) {
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "지원하는 언어와 64KB 이하의 코드·입력을 사용하세요.");
        }
        var payload = new java.util.HashMap<String, Object>();
        payload.put("canvasId", canvasId); payload.put("language", language); payload.put("code", code); payload.put("stream", true);
        if (stdin != null) payload.put("stdin", stdin);
        addBrokerAuthorization(payload,userId,settingsRevision,objectId);
        return exchange(payload, onOutput);
    }

    private static void addBrokerAuthorization(Map<String,Object> payload, Long userId, Long settingsRevision, String objectId) {
        if (userId == null || settingsRevision == null) return;
        payload.put("userId",userId);payload.put("settingsRevision",settingsRevision);
        if(objectId!=null&&!objectId.isBlank())payload.put("objectId",objectId);
    }

    private Map<String, Object> exchange(Map<String, Object> payload) { return exchange(payload, null); }

    private Map<String, Object> exchange(Map<String, Object> payload, java.util.function.Consumer<Map<String,Object>> onOutput) {
        if (cppRuntime != null && canvasInfoRepository != null && requiresCppBroker(payload)) {
            int spaceId = ((Number) payload.get("canvasId")).intValue();
            LocalDateTime cutoff = LocalDateTime.now(ZoneOffset.UTC).minusSeconds(15);
            Integer serverId = canvasInfoRepository.findActiveCppServerId(spaceId, cutoff)
                    .orElseThrow(() -> new CustomException(ErrorCode.RUNTIME_CPP_SERVER_UNAVAILABLE,
                            "캔버스에 활성 C++ 브로커가 할당되지 않았습니다. 캔버스 연결을 다시 확인해주세요."));
            if (!(payload.get("userId") instanceof Number) || !(payload.get("settingsRevision") instanceof Number))
                throw new CustomException(ErrorCode.ACCESS_DENIED,"브로커 권한 확인에 필요한 사용자 정보가 없습니다.");
            return cppRuntime.forward(serverId,payload,onOutput);
        }
        boolean managerConnected = false;
        try (SocketChannel channel = SocketChannel.open(StandardProtocolFamily.UNIX);
             Selector selector = Selector.open()) {
            channel.configureBlocking(false);
            channel.connect(UnixDomainSocketAddress.of(socketPath));
            long deadline = System.nanoTime() + (("java_dependencies".equals(payload.get("action"))||("notebook".equals(payload.get("action"))&&"prepare".equals(payload.get("operation")))) ? 220_000_000_000L : "build".equals(payload.get("action")) ? 100_000_000_000L : 55_000_000_000L);
            channel.register(selector, SelectionKey.OP_CONNECT);
            while (!channel.finishConnect()) waitFor(selector, deadline);
            managerConnected = true;
            byte[] request = (json.writeValueAsString(payload) + "\n")
                    .getBytes(StandardCharsets.UTF_8);
            ByteBuffer output = ByteBuffer.wrap(request);
            channel.keyFor(selector).interestOps(SelectionKey.OP_WRITE);
            while (output.hasRemaining()) {
                if (channel.write(output) == 0) waitFor(selector, deadline);
            }
            channel.keyFor(selector).interestOps(SelectionKey.OP_READ);
            var response = new ByteArrayOutputStream();
            ByteBuffer input = ByteBuffer.allocate(8192);
            int streamedBytes = 0;
            while (true) {
                int count = channel.read(input);
                if (count < 0) throw new IOException("Runtime disconnected");
                if (count == 0) { waitFor(selector, deadline); continue; }
                input.flip();
                while (input.hasRemaining()) {
                    byte b = input.get();
                    if (b == '\n') {
                        Map<String, Object> result = json.readValue(response.toByteArray(), new TypeReference<>() {});
                        response.reset();
                        if (onOutput != null && "output".equals(result.get("type"))) {
                            if (!(result.get("output") instanceof String text)) throw new IOException("Invalid output frame");
                            streamedBytes += text.getBytes(StandardCharsets.UTF_8).length;
                            if (streamedBytes > 196608) throw new IOException("Output stream too large");
                            onOutput.accept(result);
                            continue;
                        }
                        if ("RUNTIME_CONFIG_INVALID".equals(result.get("error"))) {
                            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, String.valueOf(result.getOrDefault("message", "실행 환경 설정을 확인하세요.")));
                        }
                        if (result.get("error") instanceof String code && code.startsWith("CONTAINER_"))
                            throw containerFailure(code, result.get("message"));
                        if (result.containsKey("error")) throw new IOException("Runtime unavailable");
                        return result;
                    }
                    if (response.size() >= MAX_RESPONSE_BYTES) throw new IOException("Runtime response too large");
                    response.write(b);
                }
                input.clear();
            }
        } catch (IOException e) {
            String action=String.valueOf(payload.getOrDefault("action","execute"));
            ErrorCode code=managerConnected?ErrorCode.RUNTIME_VM_UNAVAILABLE:ErrorCode.RUNTIME_MANAGER_UNAVAILABLE;
            log.warn("캔버스 실행환경 요청 실패: canvasId={}, action={}, managerConnected={}, cause={}",
                    payload.get("canvasId"),action,managerConnected,e.toString());
            throw new CustomException(code);
        }
    }

    private static boolean requiresCppBroker(Map<String,Object> payload) {
        String action=String.valueOf(payload.getOrDefault("action","execute"));
        return action.equals("execute")||action.equals("build")
                ||(action.equals("notebook")&&"execute".equals(payload.get("operation")));
    }

    private static void waitFor(Selector selector, long deadline) throws IOException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) throw new IOException("Runtime deadline exceeded");
        selector.select(Math.max(1, Math.min(1000, remaining / 1_000_000)));
        selector.selectedKeys().clear();
    }
}
