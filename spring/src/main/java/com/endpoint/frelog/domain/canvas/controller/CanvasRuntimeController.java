package com.endpoint.frelog.domain.canvas.controller;

import com.endpoint.frelog.domain.canvas.dto.CanvasDocument;
import com.endpoint.frelog.domain.canvas.dto.DocumentScope;
import com.endpoint.frelog.domain.canvas.service.CanvasService;
import com.endpoint.frelog.domain.canvas.service.KubernetesDeployments;
import com.endpoint.frelog.domain.canvas.service.CanvasRuntimeService;
import com.endpoint.frelog.domain.canvas.service.CanvasGroupPermissions;
import com.endpoint.frelog.global.exception.CustomException;
import com.endpoint.frelog.global.exception.ErrorCode;
import com.endpoint.frelog.global.security.CustomUserDetails;
import com.endpoint.frelog.domain.canvas.password.PasswordGrantService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/canvases")
public class CanvasRuntimeController {
    private final CanvasService canvases;
    private final CanvasRuntimeService runtime;
    private final PasswordGrantService passwordGrants;

    private final KubernetesDeployments deployments;

    public CanvasRuntimeController(CanvasService canvases, CanvasRuntimeService runtime, PasswordGrantService passwordGrants,
                                   KubernetesDeployments deployments) {
        this.deployments = deployments;
        this.canvases = canvases;
        this.runtime = runtime;
        this.passwordGrants = passwordGrants;
    }

    public record ExecuteRequest(String language, String code, String passwordGrant, String stdin, String objectId) {
        public ExecuteRequest(String language, String code, String passwordGrant) { this(language, code, passwordGrant, null, null); }
        public ExecuteRequest(String language, String code, String passwordGrant, String stdin) { this(language, code, passwordGrant, stdin, null); }
    }

    public record ResetRequest(String passwordGrant) {}
    public record ConfigureRequest(String language, Map<String, Object> config, Long revision, String passwordGrant) {}

    @GetMapping("/{canvasId}/runtime/settings")
    public ResponseEntity<Map<String, Object>> settings(@PathVariable Integer canvasId,
            @RequestHeader(value="X-Canvas-Password-Grant", required=false) String passwordGrant,
            @AuthenticationPrincipal CustomUserDetails user) {
        authorize(canvasId, passwordGrant, user, "read");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.settings(canvasId));
    }

    @PutMapping("/{canvasId}/runtime/settings")
    public ResponseEntity<Map<String, Object>> configure(@PathVariable Integer canvasId,
            @RequestBody ConfigureRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        authorize(canvasId, request.passwordGrant(), user, "manage_runtime");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(runtime.configure(canvasId, request.language(), request.config(), request.revision()));
    }


    public record ResourcesRequest(String template, Long revision, String passwordGrant) {}

    @PutMapping("/{canvasId}/runtime/resources")
    public ResponseEntity<Map<String, Object>> resources(@PathVariable Integer canvasId,
            @RequestBody ResourcesRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        authorize(canvasId, request.passwordGrant(), user, "manage_runtime");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(runtime.resources(canvasId, request.template(), request.revision()));
    }

    public record BackendRequest(String backend, Long revision, String passwordGrant) {}

    @PutMapping("/{canvasId}/runtime/backend")
    public ResponseEntity<Map<String, Object>> backend(@PathVariable Integer canvasId,
            @RequestBody BackendRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        authorize(canvasId, request.passwordGrant(), user, "manage_runtime");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(runtime.backend(canvasId, request.backend(), request.revision()));
    }

    public record GpuRequest(String passwordGrant, Map<String, Object> request) {}

    @PostMapping("/{canvasId}/runtime/gpu")
    public ResponseEntity<Map<String, Object>> gpu(@PathVariable Integer canvasId,
            @RequestBody GpuRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        authorize(canvasId, request.passwordGrant(), user, "execute");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(runtime.gpu(canvasId, request.request() == null ? Map.of("operation", "status") : request.request()));
    }

    public record DiskRequest(Integer sizeGiB, Long revision, String passwordGrant) {}

    @PutMapping("/{canvasId}/runtime/disk")
    public ResponseEntity<Map<String, Object>> disk(@PathVariable Integer canvasId,
            @RequestBody DiskRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        authorize(canvasId, request.passwordGrant(), user, "manage_runtime");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(runtime.disk(canvasId, request.sizeGiB(), request.revision()));
    }

    public record InstallJavaRequest(String passwordGrant) {}

    @PostMapping("/{canvasId}/runtime/java/dependencies")
    public ResponseEntity<Map<String, Object>> installJavaDependencies(@PathVariable Integer canvasId,
            @RequestBody InstallJavaRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        authorize(canvasId, request.passwordGrant(), user, "manage_runtime");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.installJavaDependencies(canvasId));
    }

    @PostMapping("/{canvasId}/runtime/reset")
    public ResponseEntity<Map<String, Object>> reset(@PathVariable Integer canvasId,
            @RequestBody ResetRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        authorize(canvasId, request.passwordGrant(), user, "manage_runtime");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.reset(canvasId));
    }

    @PostMapping("/{canvasId}/runtime/execute")
    public ResponseEntity<Map<String, Object>> execute(@PathVariable Integer canvasId,
            @RequestBody ExecuteRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        var document = authorize(canvasId, request.passwordGrant(), user, "execute");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(runtime.execute(canvasId, request.language(), request.code(), request.stdin(),
                        user.getUserId(), revision(document), request.objectId()));
    }
    @PostMapping(value="/{canvasId}/runtime/execute/stream", produces="application/x-ndjson")
    public ResponseEntity<org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody> executeStream(
            @PathVariable Integer canvasId, @RequestBody ExecuteRequest request,
            @AuthenticationPrincipal CustomUserDetails user, jakarta.servlet.http.HttpServletResponse servletResponse) {
        var document = authorize(canvasId, request.passwordGrant(), user, "execute");
        org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody body = output -> {
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            java.util.function.Consumer<Map<String,Object>> send = frame -> {
                try { output.write(json.writeValueAsBytes(frame)); output.write('\n'); output.flush(); servletResponse.flushBuffer(); }
                catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
            };
            try {
                var result = runtime.executeStream(canvasId, request.language(), request.code(), request.stdin(),
                        user.getUserId(), revision(document), request.objectId(), send);
                send.accept(Map.of("type", "result", "result", result));
            } catch (java.io.UncheckedIOException disconnected) {
                // The manager drains the guest execution even after this HTTP client leaves.
            } catch (CustomException error) {
                send.accept(Map.of("type", "error", "code", error.getErrorCode().getCode(), "message", error.getMessage()));
            } catch (RuntimeException error) {
                send.accept(Map.of("type", "error", "message", "코드 실행 스트림이 종료되었습니다."));
            }
        };
        return ResponseEntity.ok().contentType(org.springframework.http.MediaType.parseMediaType("application/x-ndjson"))
                .cacheControl(CacheControl.noStore()).header("X-Accel-Buffering", "no").body(body);
    }

    @PostMapping("/{canvasId}/runtime/build")
    public ResponseEntity<Map<String, Object>> build(@PathVariable Integer canvasId,
            @RequestBody ExecuteRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        var document = authorize(canvasId, request.passwordGrant(), user, "execute");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(runtime.build(canvasId, request.language(), request.code(), user.getUserId(),
                        revision(document), request.objectId()));
    }

    public record TerminalRequest(String objectId, String operation, String data, Integer cols, Integer rows, Long offset, String passwordGrant) {}
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record TerminalAccountRequest(String username, String password, String displayName, String shell, String startDir, String promptMode, String passwordGrant) {}

    @PostMapping("/{canvasId}/runtime/terminal")
    public ResponseEntity<Map<String,Object>> terminal(@PathVariable Integer canvasId,
            @RequestBody TerminalRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        var doc = authorizeTerminal(canvasId,request.objectId(),request.passwordGrant(),user);
        boolean isAdmin = doc != null && CanvasGroupPermissions.admin(doc, user.getUserId());
        String nickname = user.getNickname() != null ? user.getNickname() : "";
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.terminal(canvasId,user.getUserId(),
                request.objectId(),request.operation(),request.data(),request.cols(),request.rows(),request.offset(),
                isAdmin,nickname,null));
    }

    @GetMapping("/{canvasId}/runtime/terminal/account")
    public ResponseEntity<Map<String, Object>> terminalAccount(@PathVariable Integer canvasId,
            @RequestHeader(value="X-Canvas-Password-Grant", required=false) String passwordGrant,
            @AuthenticationPrincipal CustomUserDetails user) {
        var doc = authorizeTerminalAccount(DocumentScope.CANVAS, canvasId, passwordGrant, user);
        boolean isAdmin = doc != null && CanvasGroupPermissions.admin(doc, user.getUserId());
        String nickname = user.getNickname() != null ? user.getNickname() : "";
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(runtime.terminalAccount(canvasId, user.getUserId(), isAdmin, nickname, "get", null));
    }

    @PutMapping("/{canvasId}/runtime/terminal/account")
    public ResponseEntity<Map<String, Object>> upsertTerminalAccount(@PathVariable Integer canvasId,
            @RequestBody TerminalAccountRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        var doc = authorizeTerminalAccount(DocumentScope.CANVAS, canvasId, request.passwordGrant(), user);
        boolean isAdmin = doc != null && CanvasGroupPermissions.admin(doc, user.getUserId());
        String nickname = user.getNickname() != null ? user.getNickname() : "";
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(runtime.terminalAccount(canvasId, user.getUserId(), isAdmin, nickname, "upsert", toAccountMap(request)));
    }

    public static Map<String, Object> toAccountMap(TerminalAccountRequest request) {
        var account = new java.util.LinkedHashMap<String, Object>();
        if (request.username() != null) account.put("username", request.username());
        if (request.password() != null && !request.password().isEmpty()) account.put("password", request.password());
        if (request.displayName() != null) account.put("displayName", request.displayName());
        if (request.shell() != null) account.put("shell", request.shell());
        if (request.startDir() != null) account.put("startDir", request.startDir());
        if (request.promptMode() != null) account.put("promptMode", request.promptMode());
        return account;
    }

    public record NotebookRequest(String objectId,String operation,String code,String passwordGrant) {}
    @PostMapping("/{canvasId}/runtime/notebook")
    public ResponseEntity<Map<String,Object>> notebook(@PathVariable Integer canvasId,@RequestBody NotebookRequest request,@AuthenticationPrincipal CustomUserDetails user) {
        var document=authorizeRuntimeObject(canvasId,request.objectId(),request.passwordGrant(),user,"notebook");
        if("prepare".equals(request.operation())&&!CanvasGroupPermissions.allows(document,user,"write"))throw new CustomException(ErrorCode.ACCESS_DENIED,"실행 환경을 변경할 권한이 없습니다.");
        var result=runtime.notebook(canvasId,request.objectId(),request.operation(),request.code()==null?"":request.code(),
                user.getUserId(),revision(document));
        authorizeRuntimeObject(canvasId,request.objectId(),request.passwordGrant(),user,"notebook");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    @com.fasterxml.jackson.annotation.JsonIgnoreProperties(ignoreUnknown = true)
    public record ContainerRequest(String operation, String objectId, Map<String,Object> image, String command,
            java.util.List<String> env, Integer tail, java.util.List<String> containers, java.util.List<String> images,
            String passwordGrant, Map<String,Object> topology, Long basis, Boolean network, Map<String,Object> app) {
        public ContainerRequest(String operation, String objectId, Map<String,Object> image, String command,
                java.util.List<String> env, Integer tail, java.util.List<String> containers, java.util.List<String> images,
                String passwordGrant, Map<String,Object> topology, Long basis, Boolean network) {
            this(operation, objectId, image, command, env, tail, containers, images, passwordGrant, topology, basis, network, null);
        }
        public ContainerRequest(String operation, String objectId, Map<String,Object> image, String command,
                java.util.List<String> env, Integer tail, java.util.List<String> containers, java.util.List<String> images, String passwordGrant) {
            this(operation, objectId, image, command, env, tail, containers, images, passwordGrant, null, null, null);
        }
    }

    private static final java.util.Set<String> NETWORK_OBJECT_ROLES = java.util.Set.of("network-switch", "network-router", "network-lb", "network-acl", "container");

/** VM resource monitor: since is the last sample time the client holds (ms), detail adds per-resource tables. */
    public record MetricsRequest(Long since, Boolean detail, String passwordGrant) {}

    @PostMapping("/{canvasId}/runtime/metrics")
    public ResponseEntity<Map<String,Object>> metrics(@PathVariable Integer canvasId,
            @RequestBody MetricsRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        // Process names and usage of everyone's work in the VM: for members who may run code in it.
        authorize(canvasId, request.passwordGrant(), user, "execute");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(runtime.metrics(canvasId, request.since(), request.detail()));
    }

    /** Kubernetes objects of this canvas, in the canvas's own namespace of the configured cluster. */
    @PostMapping("/{canvasId}/runtime/kubernetes")
    public ResponseEntity<Map<String,Object>> kubernetes(@PathVariable Integer canvasId,
            @RequestBody KubernetesDeployments.Request request, @AuthenticationPrincipal CustomUserDetails user) {
        String operation = request.operation() == null ? "" : request.operation();
        Map<String,Object> result;
        if ("overview".equals(operation) || "prune".equals(operation)) {
            var ids = request.ids() != null && request.ids().isEmpty() ? java.util.List.<String>of() : boundedContainers(request.ids());
            var doc = authorizeItems(canvasId, request.passwordGrant(), user, ids);
            result = "prune".equals(operation) ? deployments.prune(canvasId, deletedObjects(doc, ids))
                    : deployments.overview(canvasId, kubernetesRoles(doc, ids, user));
        } else {
            String id = request.objectId();
            CanvasDocument doc = authorizeRuntimeObject(DocumentScope.CANVAS, canvasId, id, request.passwordGrant(), user, KubernetesDeployments.ROLES);
            String role = kubernetesRole(doc, id);
            if (KubernetesDeployments.changes(operation)) {
                var item = (Map<?,?>) doc.getItems().get(id);
                if (Boolean.TRUE.equals(item.get("locked"))) throw new CustomException(ErrorCode.ACCESS_DENIED);
                if (!CanvasGroupPermissions.admin(doc,user.getUserId()))
                    checkRuntimeGroups(doc,user,item,true);
            }
            // A service sends traffic to its target: the member must be able to run that object too.
            if (KubernetesDeployments.SERVICE.equals(role) && "apply".equals(operation)) {
                var workloads = new java.util.HashSet<>(KubernetesDeployments.ROLES);
                workloads.remove(KubernetesDeployments.SERVICE);
                authorizeRuntimeObject(DocumentScope.CANVAS, canvasId, request.targetId(), request.passwordGrant(), user, workloads);
            }
            result = deployments.execute(canvasId, role, request);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    private static String kubernetesRole(CanvasDocument doc, String id) {
        Object role = doc.getItems().get(id) instanceof Map<?,?> item && "shape".equals(item.get("kind")) ? item.get("runtimeRole") : null;
        if (!(role instanceof String name) || !KubernetesDeployments.ROLES.contains(name))
            throw new CustomException(ErrorCode.ACCESS_DENIED,"실행 객체가 없거나 접근할 수 없습니다.");
        return name;
    }

    /** Of the objects asked about, those this member may execute. */
    private Map<String,String> kubernetesRoles(CanvasDocument doc, java.util.List<String> ids, CustomUserDetails user) {
        var roles = new java.util.LinkedHashMap<String,String>();
        boolean admin = CanvasGroupPermissions.admin(doc, user.getUserId());
        for (String id : ids) {
            try {
                String role = kubernetesRole(doc, id);
                if (!admin) checkRuntimeGroups(doc, user, (Map<?,?>) doc.getItems().get(id), false);
                roles.put(id, role);
            } catch (CustomException hidden) { /* deleted meanwhile, or of a group without execute permission */ }
        }
        return roles;
    }

    /** Container and image objects: Podman inside this canvas's VM, never on the host. */
    @PostMapping("/{canvasId}/runtime/containers")
    public ResponseEntity<Map<String,Object>> containers(@PathVariable Integer canvasId,
            @RequestBody ContainerRequest request, @AuthenticationPrincipal CustomUserDetails user) {
        String operation = request.operation() == null ? "" : request.operation();
        CanvasDocument doc;
        switch (operation) {
            case "paas_status", "paas_logs", "paas_get", "paas_deploy", "paas_scale", "paas_restart", "paas_delete" -> {
                doc = authorizeRuntimeObject(canvasId, request.objectId(), request.passwordGrant(), user, "paas-app");
                if (!java.util.Set.of("paas_status","paas_logs","paas_get").contains(operation)) {
                    var item = (Map<?,?>) doc.getItems().get(request.objectId());
                    if (Boolean.TRUE.equals(item.get("locked"))) throw new CustomException(ErrorCode.ACCESS_DENIED);
                    if (!CanvasGroupPermissions.admin(doc,user.getUserId())) checkRuntimeGroups(doc,user,item,true);
                }
                return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                        runtime.paas(canvasId, operation, request.objectId(), request.app()));
            }
            case "status" -> doc = authorize(canvasId, request.passwordGrant(), user, "execute");
            case "prune" -> doc = authorizeItems(canvasId, request.passwordGrant(), user, boundedContainers(request.containers()));
            case "image_prepare", "image_remove" -> doc = authorizeImage(canvasId, request.objectId(), request.passwordGrant(), user);
            case "start", "stop", "remove", "logs", "exec" -> doc = authorizeRuntimeObject(canvasId, request.objectId(), request.passwordGrant(), user, "container");
            case "network_apply" -> doc = authorizeRuntimeObjects(canvasId, CanvasRuntimeService.topologyObjects(request.topology()), request.passwordGrant(), user);
            case "network_status" -> {
                String id = request.objectId();
                doc = authorize(canvasId, request.passwordGrant(), user, "execute", id);
                Object raw = id == null ? null : doc.getItems().get(id);
                String role = raw instanceof Map<?,?> item ? String.valueOf(item.get("runtimeRole")) : "";
                if (!NETWORK_OBJECT_ROLES.contains(role)) throw new CustomException(ErrorCode.ACCESS_DENIED, "실행 객체가 없거나 접근할 수 없습니다.");
                authorizeRuntimeObjects(canvasId, Map.of(id, role), request.passwordGrant(), user);
            }
            default -> throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "지원하지 않는 컨테이너 요청입니다.");
        }
        // A start that carries the drawn network may only name objects this member can execute.
        if ("start".equals(operation) && request.topology() != null)
            authorizeRuntimeObjects(canvasId, CanvasRuntimeService.topologyObjects(request.topology()), request.passwordGrant(), user);
        // Discarding a container's files or a built image changes the canvas environment.
        if (("remove".equals(operation) || "image_remove".equals(operation)) && !CanvasGroupPermissions.allows(doc, user, "write"))
            throw new CustomException(ErrorCode.ACCESS_DENIED, "실행 환경을 변경할 권한이 없습니다.");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(runtime.container(canvasId, operation,
                request.objectId(), request.image(), request.command(), request.env(), request.tail(),
                // Only what the canvas itself no longer has: a client may not see every object.
                "prune".equals(operation) ? deletedObjects(doc, request.containers()) : request.containers(), request.images(), request.topology(), request.basis(), request.network()));
    }

    /** An image object, or a frame that builds the code in it. */
    private CanvasDocument authorizeImage(Integer canvasId, String objectId, String passwordGrant, CustomUserDetails user) {
        if (objectId == null || !objectId.matches("[a-zA-Z0-9_-]{1,128}")) throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "실행 객체를 확인하세요.");
        CanvasDocument doc = authorize(canvasId, passwordGrant, user, "execute", objectId);
        if (!(doc.getItems().get(objectId) instanceof Map<?,?> item)
                || !("frame".equals(item.get("kind")) ? item.get("frameRoles") instanceof java.util.Collection<?> roles && roles.contains("build")
                        : "shape".equals(item.get("kind")) && "container-image".equals(item.get("runtimeRole"))))
            throw new CustomException(ErrorCode.ACCESS_DENIED, "실행 객체가 없거나 접근할 수 없습니다.");
        if (!CanvasGroupPermissions.admin(doc, user.getUserId())) checkRuntimeGroups(doc, user, item, false);
        return doc;
    }

    private static java.util.List<String> boundedContainers(java.util.List<String> ids) {
        if (ids == null || ids.isEmpty() || ids.size() > 200 || ids.stream().anyMatch(id -> id == null || id.isBlank() || id.length() > 128))
            throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "컨테이너 객체를 확인하세요.");
        return ids;
    }

    private static java.util.List<String> deletedObjects(CanvasDocument doc, java.util.List<String> ids) {
        return ids.stream().distinct().filter(id -> !doc.getItems().containsKey(id)).toList();
    }

    public CanvasDocument authorizeTerminal(Integer canvasId, String objectId, String passwordGrant, CustomUserDetails user) {
        return authorizeTerminal(DocumentScope.CANVAS,canvasId,objectId,passwordGrant,user);
    }

    public CanvasDocument authorizeTerminal(DocumentScope scope, Integer spaceId, String objectId, String passwordGrant, CustomUserDetails user) {
        if (objectId != null && objectId.matches("mgmt-terminal-[a-zA-Z0-9_-]{1,100}")) {
            return authorize(scope, spaceId, passwordGrant, user, "execute", null);
        }
        return authorizeRuntimeObject(scope,spaceId,objectId,passwordGrant,user,"terminal");
    }

    public CanvasDocument authorizeTerminalAccount(DocumentScope scope, Integer spaceId, String passwordGrant, CustomUserDetails user) {
        return authorize(scope, spaceId, passwordGrant, user, "execute", null);
    }

    public CanvasDocument authorizeDesktop(DocumentScope scope, Integer spaceId, String objectId, String passwordGrant, CustomUserDetails user) {
        if (objectId != null && objectId.matches("desktop-service-[a-zA-Z0-9_-]{1,100}")) {
            return authorize(scope, spaceId, passwordGrant, user, "execute", null);
        }
        return authorizeRuntimeObject(scope, spaceId, objectId, passwordGrant, user, "desktop");
    }

    private CanvasDocument authorizeRuntimeObject(Integer canvasId, String objectId, String passwordGrant, CustomUserDetails user,String role) {
        return authorizeRuntimeObject(DocumentScope.CANVAS,canvasId,objectId,passwordGrant,user,role);
    }

    private CanvasDocument authorizeRuntimeObject(DocumentScope scope, Integer spaceId, String objectId, String passwordGrant, CustomUserDetails user,String role) {
        return authorizeRuntimeObject(scope, spaceId, objectId, passwordGrant, user, java.util.Set.of(role));
    }

    private CanvasDocument authorizeRuntimeObject(DocumentScope scope, Integer spaceId, String objectId, String passwordGrant, CustomUserDetails user, java.util.Set<String> roles) {
        if(objectId==null||!objectId.matches("[a-zA-Z0-9_-]{1,128}"))throw new CustomException(ErrorCode.INVALID_INPUT_VALUE,"실행 객체를 확인하세요.");
        CanvasDocument doc = authorize(scope,spaceId,passwordGrant,user,"execute",objectId);
        Object raw = doc.getItems().get(objectId);
        if (!(raw instanceof Map<?,?> item) || !"shape".equals(item.get("kind")) || !(item.get("runtimeRole") instanceof String role) || !roles.contains(role))
            throw new CustomException(ErrorCode.ACCESS_DENIED,"실행 객체가 없거나 접근할 수 없습니다.");
        if (!CanvasGroupPermissions.admin(doc,user.getUserId())) checkRuntimeGroups(doc,user,item,false);
        return doc;
    }

    // A public canvas's initial group only applies to users without an explicit membership.
    private void checkRuntimeGroups(CanvasDocument doc, CustomUserDetails user, Map<?,?> item, boolean write) {
        var bits = new com.endpoint.frelog.domain.canvas.service.CanvasGroupBits(doc);
        var groups = new java.util.HashSet<String>();
        doc.getInnerGroup().forEach((name,members)->{
            if(members!=null && members.contains(user.getUserId())) groups.add(name);
        });
        if(groups.isEmpty() && "public".equals(doc.getVisibility()) && doc.getInitGroup()!=null
                && !"admin-group".equals(doc.getInitGroup())) groups.add(doc.getInitGroup());
        groups.removeIf(name -> !CanvasGroupPermissions.group(doc,name,"read")
                || !CanvasGroupPermissions.group(doc,name,"execute")
                || (write && !CanvasGroupPermissions.group(doc,name,"write")));
        if ((bits.permissionMask(item.get("permission")) & bits.mask(groups)) == 0)
            throw new CustomException(ErrorCode.ACCESS_DENIED,"실행 객체의 그룹 권한을 확인하세요.");
    }

    /** Execute permission on several runtime objects at once, each with the role it is used as. */
    private CanvasDocument authorizeRuntimeObjects(Integer canvasId, Map<String,String> roles, String passwordGrant, CustomUserDetails user) {
        CanvasDocument doc = authorizeItems(canvasId, passwordGrant, user, java.util.List.copyOf(roles.keySet()));
        if (roles.isEmpty() || CanvasGroupPermissions.admin(doc, user.getUserId())) {
            for (var entry : roles.entrySet()) requireRole(doc, entry.getKey(), entry.getValue());
            return doc;
        }
        var bits = new com.endpoint.frelog.domain.canvas.service.CanvasGroupBits(doc);
        var groups = new java.util.HashSet<String>();
        doc.getInnerGroup().forEach((name,members)->{
            if (((members != null && members.contains(user.getUserId())) || ("public".equals(doc.getVisibility()) && name.equals(doc.getInitGroup())))
                    && CanvasGroupPermissions.group(doc,name,"read") && CanvasGroupPermissions.group(doc,name,"execute")) groups.add(name);
        });
        long mask = bits.mask(groups);
        for (var entry : roles.entrySet()) {
            Map<?,?> item = requireRole(doc, entry.getKey(), entry.getValue());
            if ((bits.permissionMask(item.get("permission")) & mask) == 0)
                throw new CustomException(ErrorCode.ACCESS_DENIED,"실행 객체의 실행 권한이 없습니다.");
        }
        return doc;
    }

    private static Map<?,?> requireRole(CanvasDocument doc, String objectId, String role) {
        Object raw = doc.getItems().get(objectId);
        if (!(raw instanceof Map<?,?> item) || !"shape".equals(item.get("kind")) || !role.equals(item.get("runtimeRole")))
            throw new CustomException(ErrorCode.ACCESS_DENIED,"실행 객체가 없거나 접근할 수 없습니다.");
        return item;
    }

    private CanvasDocument authorize(Integer canvasId, String passwordGrant, CustomUserDetails user, String capability) {
        return authorize(DocumentScope.CANVAS,canvasId,passwordGrant,user,capability,null);
    }

    private CanvasDocument authorizeItems(Integer canvasId, String passwordGrant, CustomUserDetails user, java.util.List<String> itemIds) {
        return allowed(canvases.getCanvasItemsDocument(canvasId, user, itemIds), DocumentScope.CANVAS, canvasId, passwordGrant, user, "execute");
    }

    private static long revision(CanvasDocument document) {
        return document.getSettingsRevision() == null ? 0L : document.getSettingsRevision();
    }
    public CanvasDocument authorize(Integer canvasId, String passwordGrant, CustomUserDetails user, String capability, String itemId) {
        return authorize(DocumentScope.CANVAS,canvasId,passwordGrant,user,capability,itemId);
    }

    public CanvasDocument authorize(DocumentScope scope, Integer spaceId, String passwordGrant, CustomUserDetails user, String capability, String itemId) {
        // The authoritative live canvas document checks current membership or public visibility.
        CanvasDocument doc = itemId == null ? canvases.getCanvasDocument(spaceId, user) : canvases.getCanvasItemDocument(spaceId, user, itemId);
        return allowed(doc, scope, spaceId, passwordGrant, user, capability);
    }

    private CanvasDocument allowed(CanvasDocument doc, DocumentScope scope, Integer spaceId, String passwordGrant, CustomUserDetails user, String capability) {
        boolean allowed="manage_runtime".equals(capability)
                ? CanvasGroupPermissions.allows(doc,user,"write")&&CanvasGroupPermissions.allows(doc,user,"execute")
                : CanvasGroupPermissions.allows(doc,user,capability);
        if(!allowed)throw new CustomException(ErrorCode.ACCESS_DENIED,"이 그룹에는 해당 작업의 권한이 없습니다.");
        String hash = doc.getCanvasPasswordHash();
        long revision = doc.getPasswordRevision();
        if ("public".equals(doc.getVisibility()) && hash != null && !hash.isBlank()) {
            if (!passwordGrants.accepts(scope, passwordGrant, user.getUserId(), spaceId, revision)) {
                throw new CustomException(scope.passwordRequiredError());
            }
        }
        return doc;
    }

}
