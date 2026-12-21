package com.endpoint.frelog.domain.canvas.desktop;

import com.endpoint.frelog.domain.canvas.controller.CanvasRuntimeController;
import com.endpoint.frelog.domain.canvas.dto.CanvasDocument;
import com.endpoint.frelog.domain.canvas.dto.DocumentScope;
import com.endpoint.frelog.domain.canvas.password.PasswordGrantService;
import com.endpoint.frelog.domain.canvas.service.CanvasGroupPermissions;
import com.endpoint.frelog.domain.canvas.service.CanvasRuntimeService;
import com.endpoint.frelog.domain.canvas.bot.CanvasBotService;
import com.endpoint.frelog.domain.auth.mfa.MfaService;
import com.endpoint.frelog.domain.auth.session.AuthSessionService;
import com.endpoint.frelog.global.security.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.AbstractWebSocketHandler;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;

import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Binary RFB (VNC) WebSocket relay paired with JSON text frames for multi-user
 * collaborative cursor positions and session status over a single /api/desktop/ws socket.
 */
@Component
public class CanvasDesktopSocket extends AbstractWebSocketHandler {
    private static final String[] PEER_COLORS = {
        "#7c3aed", "#0284c7", "#059669", "#d97706", "#dc2626", "#db2777", "#0d9488", "#4f46e5"
    };

    private final CanvasRuntimeController access;
    private final CanvasRuntimeService runtime;
    private final JwtTokenProvider tokens;
    private final CustomUserDetailsService users;
    private final MfaService mfa;
    private final CanvasBotService bots;
    private final AuthSessionService authSessions;
    private final PasswordGrantService passwordGrants;
    private final ObjectMapper json = new ObjectMapper();
    private final ConcurrentHashMap<String, Ticket> tickets = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Connection> connections = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, CopyOnWriteArraySet<Connection>> rooms = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newScheduledThreadPool(2,
        Thread.ofPlatform().daemon(true).name("desktop-watchdog-", 0).factory());
    private final SecureRandom random = new SecureRandom();

    static final class Ticket {
        final DocumentScope scope;
        final int canvas;
        final String object, mode, sessionId, grant, token, ip, nickname, color;
        final CustomUserDetails user;
        final boolean isAdmin, viewOnly;
        final long expires;
        String sessionTokenId, email, mfaVersion, tokenIp;
        Long tokenUserId;

        Ticket(DocumentScope scope, int canvas, String object, String mode, String sessionId,
               String grant, String token, String ip, CustomUserDetails user, boolean isAdmin,
               boolean viewOnly, String nickname, String color) {
            this.scope = scope;
            this.canvas = canvas;
            this.object = object;
            this.mode = mode;
            this.sessionId = sessionId;
            this.grant = grant;
            this.token = token;
            this.ip = ip;
            this.user = user;
            this.isAdmin = isAdmin;
            this.viewOnly = viewOnly;
            this.nickname = nickname == null || nickname.isBlank() ? ("User#" + user.getUserId()) : nickname;
            this.color = color;
            this.expires = System.nanoTime() + 15_000_000_000L;
        }

        String roomKey() {
            return scope.name() + ":" + canvas + ":" + mode + ":" + ("shared".equals(mode) ? sessionId : user.getUserId());
        }
    }

    static final class Connection {
        final String id;
        final WebSocketSession socket;
        final AtomicBoolean closed = new AtomicBoolean();
        volatile Ticket ticket;
        volatile CanvasRuntimeService.DesktopBridge bridge;
        volatile String transport = "rfb";
        volatile ScheduledFuture<?> monitor;
        volatile double cursorX = -1, cursorY = -1;
        volatile boolean clicking = false;
        volatile long lastCursorSentNs = 0;

        Connection(String id, WebSocketSession socket) {
            this.id = id;
            this.socket = new ConcurrentWebSocketSessionDecorator(socket, 5000, 2 * 1024 * 1024);
        }
    }

    public CanvasDesktopSocket(CanvasRuntimeController access, CanvasRuntimeService runtime,
                               JwtTokenProvider tokens, CustomUserDetailsService users,
                               MfaService mfa, CanvasBotService bots,
                               AuthSessionService authSessions, PasswordGrantService passwordGrants) {
        this.access = access;
        this.runtime = runtime;
        this.tokens = tokens;
        this.users = users;
        this.mfa = mfa;
        this.bots = bots;
        this.authSessions = authSessions;
        this.passwordGrants = passwordGrants;
    }

    public Map<String, Object> issue(DocumentScope scope, int canvas, String objectId, String mode,
                                     String sessionId, boolean viewOnly, String grant,
                                     String authorization, String ip, CustomUserDetails user) {
        String safeMode = "shared".equals(mode) ? "shared" : "private";
        String safeSession = (sessionId == null || sessionId.isBlank()) ? "main" : sessionId.trim();
        if (scope == null || objectId == null || !objectId.matches("[a-zA-Z0-9_-]{1,128}")
            || !safeSession.matches("[a-zA-Z0-9_-]{1,64}")
            || authorization == null || !authorization.startsWith("Bearer ")) {
            throw new IllegalArgumentException("Invalid desktop ticket request");
        }
        CanvasDocument doc = access.authorizeDesktop(scope, canvas, objectId, grant, user);
        boolean isAdmin = doc != null && CanvasGroupPermissions.admin(doc, user.getUserId());
        String nickname = user.getNickname() != null ? user.getNickname() : "";
        String color = PEER_COLORS[(int) (Math.abs(user.getUserId()) % PEER_COLORS.length)];
        tickets.entrySet().removeIf(e -> e.getValue().expires < System.nanoTime());
        if (tickets.size() >= 1024) throw new IllegalStateException("Desktop ticket capacity reached");
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var ticket = new Ticket(scope, canvas, objectId, safeMode, safeSession,
            passwordGrants.hold(scope, grant), authorization.substring(7), ip, user, isAdmin, viewOnly, nickname, color);
        if (!CanvasBotService.serviceToken(ticket.token)) {
            if (!tokens.validateToken(ticket.token) || !tokens.isUserAccessToken(ticket.token)) {
                throw new SecurityException("Authentication expired");
            }
            ticket.sessionTokenId = tokens.getSessionId(ticket.token);
            ticket.email = tokens.getEmailFromToken(ticket.token);
            ticket.mfaVersion = tokens.getMfaVersion(ticket.token);
            ticket.tokenIp = tokens.getClientIpFromToken(ticket.token);
            ticket.tokenUserId = tokens.getUserIdFromToken(ticket.token);
        }
        tickets.put(secret, ticket);
        return Map.of(
            "ticket", secret,
            "expiresIn", 15,
            "path", "/api/desktop/ws",
            "mode", safeMode,
            "sessionId", safeSession,
            "color", color
        );
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) throws Exception {
        socket.setTextMessageSizeLimit(16384);
        socket.setBinaryMessageSizeLimit(2 * 1024 * 1024);
        if (connections.size() >= 64) {
            socket.close(CloseStatus.SERVICE_OVERLOAD);
            return;
        }
        var connection = new Connection(socket.getId(), socket);
        connections.put(socket.getId(), connection);
        timer.schedule(() -> {
            if (connection.ticket == null) close(connection, CloseStatus.POLICY_VIOLATION);
        }, 5, TimeUnit.SECONDS);
    }

    private void verifyStillAuthorized(Ticket ticket) {
        CustomUserDetails current;
        if (CanvasBotService.serviceToken(ticket.token)) {
            var identity = bots.authenticate(ticket.token);
            if (identity == null || !bots.allowed(identity, "POST", "/api/canvases/" + ticket.canvas + "/runtime/desktop")) {
                throw new SecurityException("Bot revoked");
            }
            current = identity.user();
        } else {
            if (ticket.sessionTokenId == null
                || !authSessions.isActive(ticket.sessionTokenId, ticket.user.getUserId())
                || !Objects.equals(ticket.user.getUserId(), ticket.tokenUserId)
                || !Objects.equals(ticket.ip, ticket.tokenIp)) {
                throw new SecurityException("Authentication expired");
            }
            current = (CustomUserDetails) users.loadUserByUsername(ticket.email);
            if (!current.isEnabled() || !current.isAccountNonLocked()
                || !Objects.equals(current.getUserId(), ticket.user.getUserId())
                || !mfa.acceptsVersion(current.getUserId(), ticket.mfaVersion)) {
                throw new SecurityException("Account revoked");
            }
        }
        CanvasDocument doc = access.authorizeDesktop(ticket.scope, ticket.canvas, ticket.object, ticket.grant, current);
        if (doc != null && CanvasGroupPermissions.admin(doc, current.getUserId()) != ticket.isAdmin) {
            throw new SecurityException("Desktop admin privilege changed");
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) throws Exception {
        var c = connections.get(socket.getId());
        if (c == null || c.closed.get()) return;
        try {
            var node = json.readTree(message.getPayload());
            if (c.ticket == null) {
                String secret = node.path("ticket").asText("");
                Ticket ticket = tickets.remove(secret);
                if (ticket == null || ticket.expires < System.nanoTime() || !Objects.equals(ticket.ip, socket.getAttributes().get("clientIp"))) {
                    close(c, CloseStatus.POLICY_VIOLATION);
                    return;
                }
                int width = Math.max(640, Math.min(1920, node.path("width").asInt(1280)));
                int height = Math.max(480, Math.min(1080, node.path("height").asInt(720)));
                boolean webCodecs = node.path("webCodecs").asBoolean(false);
                String transport = "rfb".equals(node.path("transport").asText("auto")) ? "rfb" : "auto";
                int bitrateKbps = Math.max(500, Math.min(20000, node.path("bitrateKbps").asInt(5000)));
                int fps = Math.max(15, Math.min(60, node.path("fps").asInt(60)));
                c.ticket = ticket;
                String roomKey = ticket.roomKey();
                rooms.computeIfAbsent(roomKey, k -> new CopyOnWriteArraySet<>()).add(c);
                var bridge = runtime.attachDesktop(
                    ticket.canvas,
                    ticket.user.getUserId(),
                    ticket.mode,
                    ticket.sessionId,
                    width,
                    height,
                    ticket.isAdmin,
                    ticket.nickname,
                    webCodecs,
                    transport,
                    bitrateKbps,
                    fps,
                    bytes -> sendBinary(c, bytes),
                    ack -> {
                        if (!Boolean.TRUE.equals(ack.get("ok"))) {
                            sendJson(c, Map.of(
                                "type", "error",
                                "code", String.valueOf(ack.getOrDefault("error", "DESKTOP_UNAVAILABLE")),
                                "message", String.valueOf(ack.getOrDefault("message", "원격 데스크톱 연결에 실패했습니다."))
                            ));
                            close(c, CloseStatus.NORMAL);
                        } else {
                            c.transport = "h264".equals(ack.get("transport")) ? "h264" : "rfb";
                            sendJson(c, Map.of("type", "ready", "selfId", c.id, "color", ticket.color, "mode", ticket.mode, "transport", c.transport, "info", ack));
                            if ("shared".equals(ticket.mode)) broadcastCursors(roomKey);
                        }
                    },
                    () -> close(c, CloseStatus.NORMAL)
                );
                c.bridge = bridge;
                c.monitor = timer.scheduleAtFixedRate(() -> {
                    if (c.closed.get()) return;
                    try { verifyStillAuthorized(ticket); }
                    catch (Exception ex) { close(c, CloseStatus.POLICY_VIOLATION); }
                }, 20, 20, TimeUnit.SECONDS);
                return;
            }

            String type = node.path("type").asText("");
            if ("cursor".equals(type) && "shared".equals(c.ticket.mode)) {
                long now = System.nanoTime();
                if (now - c.lastCursorSentNs < 25_000_000L) return; // cap at ~40 Hz
                c.lastCursorSentNs = now;
                double x = node.path("x").asDouble(-1);
                double y = node.path("y").asDouble(-1);
                if (!Double.isFinite(x) || !Double.isFinite(y)) return;
                c.cursorX = x < 0 ? -1 : Math.min(1.0, x);
                c.cursorY = y < 0 ? -1 : Math.min(1.0, y);
                c.clicking = node.path("clicking").asBoolean(false);
                broadcastCursors(c.ticket.roomKey());
            } else if ("close".equals(type)) {
                close(c, CloseStatus.NORMAL);
            } else if ("h264".equals(c.transport) && c.bridge != null
                    && Set.of("ptr", "wheel", "key", "keyframe", "bitrate").contains(type)) {
                if (c.ticket.viewOnly && Set.of("ptr", "wheel", "key").contains(type)) return;
                byte[] line = (message.getPayload() + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                c.bridge.sendBuffer(ByteBuffer.wrap(line));
            }
        } catch (Exception ex) {
            sendJson(c, Map.of("type", "error", "code", "DESKTOP_ERROR", "message", ex.getMessage() == null ? "원격 데스크톱 오류" : ex.getMessage()));
            close(c, CloseStatus.SERVER_ERROR);
        }
    }

    @Override
    protected void handleBinaryMessage(WebSocketSession socket, BinaryMessage message) {
        var c = connections.get(socket.getId());
        if (c == null || c.closed.get() || c.bridge == null) return;
        try {
            c.bridge.sendBuffer(message.getPayload());
        } catch (Exception ex) {
            close(c, CloseStatus.SERVER_ERROR);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        var c = connections.remove(socket.getId());
        if (c != null) close(c, status);
    }

    private void broadcastCursors(String roomKey) {
        var room = rooms.get(roomKey);
        if (room == null || room.isEmpty()) return;
        List<Map<String, Object>> peers = new ArrayList<>();
        for (Connection member : room) {
            if (member.closed.get() || member.ticket == null) continue;
            Map<String, Object> entry = new HashMap<>();
            entry.put("id", member.id);
            entry.put("userId", member.ticket.user.getUserId());
            entry.put("nickname", member.ticket.nickname);
            entry.put("color", member.ticket.color);
            entry.put("viewOnly", member.ticket.viewOnly);
            entry.put("x", member.cursorX);
            entry.put("y", member.cursorY);
            entry.put("clicking", member.clicking);
            peers.add(entry);
        }
        Map<String, Object> packet = Map.of("type", "cursors", "users", peers);
        for (Connection member : room) {
            if (!member.closed.get()) sendJson(member, packet);
        }
    }

    private void sendJson(Connection c, Map<String, Object> payload) {
        try {
            if (c.socket.isOpen()) c.socket.sendMessage(new TextMessage(json.writeValueAsString(payload)));
        } catch (Exception ignored) {}
    }

    private void sendBinary(Connection c, byte[] bytes) {
        try {
            if (c.socket.isOpen()) c.socket.sendMessage(new BinaryMessage(bytes));
        } catch (Exception ignored) {
            close(c, CloseStatus.SERVER_ERROR);
        }
    }

    private void close(Connection c, CloseStatus status) {
        if (!c.closed.compareAndSet(false, true)) return;
        connections.remove(c.id);
        if (c.monitor != null) c.monitor.cancel(false);
        if (c.bridge != null) c.bridge.close();
        Ticket ticket = c.ticket;
        if (ticket != null) {
            String roomKey = ticket.roomKey();
            var room = rooms.get(roomKey);
            if (room != null) {
                room.remove(c);
                if (room.isEmpty()) rooms.remove(roomKey, room);
                else if ("shared".equals(ticket.mode)) broadcastCursors(roomKey);
            }
        }
        try { if (c.socket.isOpen()) c.socket.close(status); } catch (Exception ignored) {}
    }

    @jakarta.annotation.PreDestroy
    public void destroy() {
        connections.values().forEach(c -> close(c, CloseStatus.GOING_AWAY));
        timer.shutdownNow();
        tickets.clear();
        rooms.clear();
    }
}
