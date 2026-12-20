package com.endpoint.frelog.domain.canvas.desktop;

import com.endpoint.frelog.domain.canvas.controller.CanvasRuntimeController;
import com.endpoint.frelog.domain.canvas.dto.DocumentScope;
import com.endpoint.frelog.domain.canvas.service.CanvasRuntimeService;
import com.endpoint.frelog.global.security.CustomUserDetails;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/canvases")
public class CanvasDesktopTicketController {
    private final CanvasDesktopSocket socket;
    private final CanvasRuntimeController access;
    private final CanvasRuntimeService runtime;

    public CanvasDesktopTicketController(CanvasDesktopSocket socket,
                                         CanvasRuntimeController access,
                                         CanvasRuntimeService runtime) {
        this.socket = socket;
        this.access = access;
        this.runtime = runtime;
    }

    public record TicketRequest(String objectId, String mode, String sessionId, boolean viewOnly, String passwordGrant) {}
    public record ControlRequest(String objectId, String passwordGrant, Map<String, Object> request) {}

    @PostMapping("/{canvasId}/runtime/desktop/ticket")
    public ResponseEntity<Map<String, Object>> issue(@PathVariable Integer canvasId,
                                                     @RequestBody TicketRequest body,
                                                     @RequestHeader("Authorization") String auth,
                                                     HttpServletRequest request,
                                                     @AuthenticationPrincipal CustomUserDetails user) {
        var result = socket.issue(
            DocumentScope.CANVAS,
            canvasId,
            body.objectId(),
            body.mode(),
            body.sessionId(),
            body.viewOnly(),
            body.passwordGrant(),
            auth,
            request.getRemoteAddr(),
            user
        );
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    @PostMapping("/{canvasId}/runtime/desktop")
    public ResponseEntity<Map<String, Object>> control(@PathVariable Integer canvasId,
                                                       @RequestBody ControlRequest body,
                                                       @AuthenticationPrincipal CustomUserDetails user) {
        String obj = body.objectId() == null || body.objectId().isBlank() ? ("desktop-service-" + canvasId) : body.objectId();
        var doc = access.authorizeDesktop(DocumentScope.CANVAS, canvasId, obj, body.passwordGrant(), user);
        boolean isAdmin = doc != null && com.endpoint.frelog.domain.canvas.service.CanvasGroupPermissions.admin(doc, user.getUserId());
        Map<String, Object> payload = new java.util.HashMap<>(body.request() == null ? Map.of() : body.request());
        payload.put("owner", user.getUserId());
        payload.put("isAdmin", isAdmin);
        payload.put("nickname", user.getNickname() == null ? "" : user.getNickname());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.desktop(canvasId, payload));
    }
}
