package com.endpoint.frelog.domain.canvas.service;

import com.endpoint.frelog.global.exception.CustomException;
import com.endpoint.frelog.global.exception.ErrorCode;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URLEncoder;
import java.security.*;
import java.util.*;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * The Kubernetes objects drawn on a canvas, in that canvas's namespace: a Deployment
 * (from a container or Deployment object), a standalone Pod and a Service in front of
 * one of them. Only a fixed subset of the Kubernetes API is exposed.
 */
@Service
public class KubernetesDeployments {
    public static final String CONTAINER = "container", DEPLOYMENT = "kube-deployment", POD = "kube-pod", SERVICE = "kube-service";
    public static final Set<String> ROLES = Set.of(CONTAINER, DEPLOYMENT, POD, SERVICE);
    private static final Set<String> READS = Set.of("status", "logs", "request", "overview");
    private static final Map<String, Set<String>> OPERATIONS = Map.of(
            CONTAINER, Set.of("status", "apply", "scale", "restart", "delete", "logs", "pod_delete"),
            DEPLOYMENT, Set.of("status", "apply", "scale", "restart", "delete", "logs", "pod_delete"),
            POD, Set.of("status", "apply", "delete", "logs"),
            SERVICE, Set.of("status", "apply", "delete", "request"));
    private static final String OWNER = "agora.io/workload", OBJECT = "agora.io/object", REVISION = "agora.io/revision",
            TARGET = "agora.io/target", NAME = "agora.io/name";
    private static final int MAX_PODS = 16, MAX_ENDPOINTS = 32, MAX_IDS = 200, LOG_BYTES = 65_536, REPLY_BYTES = 4096;
    private static final Pattern OBJECT_ID = Pattern.compile("[a-zA-Z0-9_-]{1,128}");
    private static final Pattern SERVICE_NAME = Pattern.compile("[a-z]([-a-z0-9]{0,61}[a-z0-9])?");
    private static final Pattern REQUEST_PATH = Pattern.compile("/[A-Za-z0-9/_.~%?&=+,:@!*'();$-]{0,1023}");
    private static final Pattern IMAGE = Pattern.compile(
        "(?:[a-z0-9]+(?:[._-]+[a-z0-9]+)*(?::[0-9]{1,5})?/)*[a-z0-9]+(?:[._-]+[a-z0-9]+)*"+
        "(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?(?:@sha256:[0-9a-f]{64})?");
    private final KubernetesApi api;
    private final Set<String> registries;

    public KubernetesDeployments(KubernetesApi api, @Value("${AGORA_KUBE_REGISTRIES:docker.io}") String registries) {
        this.api = api;
        this.registries = new HashSet<>(Arrays.asList(registries.split("\\s*,\\s*")));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Request(String objectId, String operation, String version, Integer replicas,
                          String image, String command, List<String> env, String passwordGrant,
                          String name, Integer port, Integer targetPort, String targetId, String pod, String path,
                          String revision, List<String> ids) {
        public Request(String objectId, String operation, String version, Integer replicas,
                       String image, String command, List<String> env, String passwordGrant) {
            this(objectId, operation, version, replicas, image, command, env, passwordGrant, null, null, null, null, null, null, null, null);
        }
    }

    public static boolean changes(String operation) { return !READS.contains(operation); }

    static String workload(int canvas, String objectId) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest((canvas+":"+objectId).getBytes(UTF_8));
            return "workload-" + HexFormat.of().formatHex(hash,0,16);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static void require(boolean valid) { require(valid, "Kubernetes 요청 값을 확인하세요."); }
    private static void require(boolean valid, String message) {
        if (!valid) throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, message);
    }
    private static boolean port(Integer value) { return value != null && value >= 1 && value <= 65535; }

    private static String deployments(int canvas) { return "/apis/apps/v1/namespaces/" + KubernetesApi.namespace(canvas) + "/deployments"; }
    private static String core(int canvas, String kind) { return "/api/v1/namespaces/" + KubernetesApi.namespace(canvas) + "/" + kind; }
    private static String owned(String name) { return "?labelSelector=" + URLEncoder.encode(name == null ? OWNER : OWNER + "=" + name, UTF_8); }

    public Map<String,Object> execute(int canvas, String role, Request input) {
        require(canvas > 0 && input != null && input.objectId() != null && OBJECT_ID.matcher(input.objectId()).matches());
        String op = input.operation();
        require(op != null && OPERATIONS.getOrDefault(role, Set.of()).contains(op));
        require(input.revision() == null || input.revision().matches("[a-z0-9]{1,64}"));
        if (!api.configured()) throw new CustomException(ErrorCode.KUBE_UNAVAILABLE);
        String name = workload(canvas, input.objectId());
        if (op.equals("logs")) return logs(canvas, name, input.pod());
        if (op.equals("pod_delete")) return deletePod(canvas, name, input.pod());
        return switch (role) {
            case SERVICE -> service(canvas, name, input);
            case POD -> barePod(canvas, name, input);
            default -> deployment(canvas, name, input);
        };
    }

    // --- Pods -----------------------------------------------------------------

    private Map<String,Object> pod(Request input) {
        String image = input.image();
        require(image != null && image.length() <= 255 && IMAGE.matcher(image).matches(), "Kubernetes에서 실행할 이미지 이름을 확인하세요.");
        String first = image.split("/",2)[0];
        boolean qualified = image.contains("/") && (first.contains(".") || first.contains(":") || first.equals("localhost"));
        String registry = qualified ? first : "docker.io";
        require(registries.contains(registry), "이 서버의 Kubernetes에서 허용하지 않는 이미지 레지스트리입니다.");
        if (!qualified) image = "docker.io/" + (image.contains("/") ? "" : "library/") + image;
        require(input.port() == null || port(input.port()));
        var env = new ArrayList<Map<String,String>>();
        var keys = new HashSet<String>();
        if (input.env()!=null) {
            require(input.env().size() <= 32);
            for (String line : input.env()) {
                require(line != null && line.length() <= 4096 && line.indexOf(0)<0);
                String[] pair = line.split("=",2);
                require(pair.length==2 && pair[0].matches("[A-Za-z_][A-Za-z0-9_]{0,63}") && keys.add(pair[0]));
                env.add(Map.of("name",pair[0],"value",pair[1].replace("$","$$")));
            }
        }
        Map<String,Object> app = new LinkedHashMap<>();
        app.put("name","app");
        app.put("image",image);
        app.put("imagePullPolicy","Always");
        app.put("env",env);
        if (input.command()!=null && !input.command().isBlank()) {
            require(input.command().length()<=4096 && input.command().indexOf(0)<0);
            app.put("command",List.of("/bin/sh","-c",input.command().replace("$","$$")));
        }
        if (input.port() != null) {
            app.put("ports", List.of(Map.of("containerPort", input.port(), "protocol", "TCP")));
            // A rollout waits for the new version to listen before the old one goes.
            app.put("readinessProbe", Map.of("tcpSocket", Map.of("port", input.port()), "periodSeconds", 3, "failureThreshold", 3));
        }
        app.put("resources", Map.of("requests", Map.of("cpu","50m","memory","64Mi"),
                "limits",Map.of("cpu","500m","memory","512Mi","ephemeral-storage","512Mi")));
        app.put("securityContext",Map.of("allowPrivilegeEscalation",false,"capabilities",Map.of("drop",List.of("ALL"))));
        return Map.of("automountServiceAccountToken",false,"enableServiceLinks",false,
                "securityContext",Map.of("runAsNonRoot",true,"runAsUser",10001,"runAsGroup",10001,
                        "seccompProfile",Map.of("type","RuntimeDefault")),
                "containers",List.of(app));
    }

    private List<JsonNode> pods(int canvas, String name) { return items(api.call(canvas, "GET", core(canvas, "pods") + owned(name), null)); }

    private static List<JsonNode> items(JsonNode list) {
        var found = new ArrayList<JsonNode>();
        if (list != null) list.path("items").forEach(found::add);
        found.sort(Comparator.comparing(item -> item.at("/metadata/creationTimestamp").asText() + item.at("/metadata/name").asText()));
        return found;
    }

    private JsonNode ownedPod(int canvas, String name, String pod) {
        require(pod != null && pod.matches("[a-z0-9]([-a-z0-9.]{0,251}[a-z0-9])?"));
        JsonNode found = api.call(canvas, "GET", core(canvas, "pods") + "/" + pod, null);
        if (found == null) throw new CustomException(ErrorCode.KUBE_CONFLICT);
        if (!name.equals(owner(found))) throw new CustomException(ErrorCode.ACCESS_DENIED);
        return found;
    }

    private Map<String,Object> logs(int canvas, String name, String pod) {
        ownedPod(canvas, name, pod);
        var reply = api.text(canvas, core(canvas, "pods") + "/" + pod + "/log?container=app&tailLines=200&limitBytes=" + LOG_BYTES, LOG_BYTES);
        // A container that never started has no log; the cluster says why in words.
        return Map.of("pod", pod, "output", reply.status() == 200 ? reply.text() : "", "available", reply.status() == 200);
    }

    /** The Deployment replaces it: this is how one sees the cluster heal itself. */
    private Map<String,Object> deletePod(int canvas, String name, String pod) {
        JsonNode found = ownedPod(canvas, name, pod);
        api.call(canvas, "DELETE", core(canvas, "pods") + "/" + pod, Map.of("preconditions", Map.of("uid", found.at("/metadata/uid").asText())));
        return deploymentState(canvas, name, api.call(canvas, "GET", deployments(canvas) + "/" + name, null));
    }

    private Map<String,Object> barePod(int canvas, String name, Request input) {
        var current = pods(canvas, name);
        if (input.operation().equals("status")) return podState(name, current);
        JsonNode newest = live(current);
        if (!Objects.equals(uid(newest), input.version() == null || input.version().isEmpty() ? null : input.version()))
            throw new CustomException(ErrorCode.KUBE_CONFLICT);
        String root = core(canvas, "pods");
        if (input.operation().equals("apply")) {
            // A pod cannot be changed in place: the new one is accepted before the old one goes.
            api.call(canvas, "POST", root, Map.of("kind","Pod","apiVersion","v1",
                    "metadata", metadata(name + "-" + UUID.randomUUID().toString().substring(0, 5), name, input, null), "spec", pod(input)));
        }
        for (JsonNode old : current) if (!old.path("metadata").hasNonNull("deletionTimestamp"))
            api.call(canvas, "DELETE", root + "/" + old.at("/metadata/name").asText(), Map.of("preconditions", Map.of("uid", uid(old))));
        return podState(name, pods(canvas, name));
    }

    private static JsonNode live(List<JsonNode> pods) {
        JsonNode newest = null;
        for (JsonNode pod : pods) if (!pod.path("metadata").hasNonNull("deletionTimestamp")) newest = pod;
        return newest;
    }
    private static String uid(JsonNode object) { return object == null ? null : object.at("/metadata/uid").asText(); }
    private static String owner(JsonNode object) { return object.path("metadata").path("labels").path(OWNER).asText(); }
    private static String annotation(JsonNode object, String key) { return object.path("metadata").path("annotations").path(key).asText(""); }

    private Map<String,Object> podState(String name, List<JsonNode> pods) {
        JsonNode pod = live(pods);
        if (pod == null) return state(name, pods.isEmpty() ? "missing" : "deleting", "", pods, null);
        var summary = podSummary(pod);
        String phase = switch ((String) summary.get("phase")) {
            case "running" -> "ready"; case "succeeded" -> "stopped"; case "failed" -> "failed"; default -> "progressing"; };
        return state(name, phase, uid(pod), pods, pod);
    }

    private static Map<String,Object> state(String name, String phase, String version, List<JsonNode> pods, JsonNode source) {
        var state = new LinkedHashMap<String,Object>();
        state.put("name", name); state.put("phase", phase); state.put("version", version);
        if (source != null && !annotation(source, REVISION).isEmpty()) state.put("revision", annotation(source, REVISION));
        if (pods != null) state.put("pods", pods.stream().skip(Math.max(0, pods.size() - MAX_PODS)).map(KubernetesDeployments::podSummary).toList());
        return state;
    }

    private static String cut(String text, int limit) { return text.length() > limit ? text.substring(0, limit) : text; }

    /** One pod in the words of `kubectl get pods`, with the reason when it does not run. */
    static Map<String,Object> podSummary(JsonNode pod) {
        var status = pod.path("status");
        var container = status.at("/containerStatuses/0");
        var waiting = container.at("/state/waiting");
        var ended = container.at("/state/terminated");
        boolean ready = container.path("ready").asBoolean();
        String phase, reason = "", message = "";
        if (pod.path("metadata").hasNonNull("deletionTimestamp")) phase = "terminating";
        else if (waiting.isObject()) {
            reason = waiting.path("reason").asText(); message = waiting.path("message").asText();
            boolean starting = Set.of("ContainerCreating", "PodInitializing", "").contains(reason);
            phase = starting ? "starting" : "waiting";
            if (starting) reason = "";
        } else if (ended.isObject()) {
            phase = ended.path("exitCode").asInt() == 0 ? "succeeded" : "failed"; reason = ended.path("reason").asText(); message = ended.path("message").asText();
        } else if (container.at("/state/running").isObject()) phase = ready ? "running" : "not-ready";
        else {
            phase = "Failed".equals(status.path("phase").asText()) ? "failed" : "pending";
            reason = status.path("reason").asText(); message = status.path("message").asText();
            for (var condition : status.path("conditions")) if ("PodScheduled".equals(condition.path("type").asText()) && "False".equals(condition.path("status").asText())) {
                reason = condition.path("reason").asText(); message = condition.path("message").asText();
            }
        }
        var last = container.at("/lastState/terminated");
        var summary = new LinkedHashMap<String,Object>();
        summary.put("name", pod.at("/metadata/name").asText());
        summary.put("phase", phase);
        summary.put("ready", ready && !phase.equals("terminating"));
        summary.put("restarts", container.path("restartCount").asInt());
        if (!reason.isEmpty()) summary.put("reason", cut(reason, 80));
        if (!message.isEmpty()) summary.put("message", cut(message, 240));
        if (ended.isObject() || last.isObject()) summary.put("exitCode", (ended.isObject() ? ended : last).path("exitCode").asInt());
        if (status.hasNonNull("podIP")) summary.put("ip", status.path("podIP").asText());
        if (pod.path("spec").hasNonNull("nodeName")) summary.put("node", cut(pod.at("/spec/nodeName").asText(), 80));
        summary.put("image", cut(pod.at("/spec/containers/0/image").asText(), 255));
        if (status.hasNonNull("startTime")) summary.put("started", status.path("startTime").asText());
        String template = pod.at("/metadata/labels/pod-template-hash").asText("");
        if (!template.isEmpty()) summary.put("template", template);
        return summary;
    }

    private static Map<String,Object> metadata(String objectName, String workload, Request input, String target) {
        var notes = new LinkedHashMap<String,String>();
        notes.put(OBJECT, input.objectId());
        notes.put(REVISION, input.revision() == null ? "" : input.revision());
        notes.put(NAME, input.name() == null ? "" : cut(input.name(), 80));
        if (target != null) notes.put(TARGET, target);
        return Map.of("name", objectName, "labels", Map.of(OWNER, workload), "annotations", notes);
    }

    // --- Deployments ----------------------------------------------------------

    private Map<String,Object> deployment(int canvas, String name, Request input) {
        String op = input.operation();
        if (op.equals("scale") || op.equals("apply"))
            require(input.replicas()!=null && input.replicas()>=0 && input.replicas()<=12, "복제본은 0~12개로 지정하세요.");
        var template = op.equals("apply") ? pod(input) : null;
        String root = deployments(canvas), path = root+"/"+name;
        // The controller writes the status all the time, which moves resourceVersion;
        // only a change of what someone asked for (the generation) is a conflict.
        for (int attempt = 0; ; attempt++) {
            JsonNode current = api.call(canvas,"GET",path,null);
            if (current!=null && !name.equals(owner(current))) throw new CustomException(ErrorCode.ACCESS_DENIED);
            if (op.equals("status")) return deploymentState(canvas, name, current);
            if (!version(current).equals(input.version()) || (current==null && !op.equals("apply")) ||
                    (current!=null && current.path("metadata").hasNonNull("deletionTimestamp")))
                throw new CustomException(ErrorCode.KUBE_CONFLICT);
            try {
                JsonNode result = change(canvas, name, root, path, current, template, input);
                return result == null ? Map.of("name",name,"phase","deleting","version","") : deploymentState(canvas, name, result);
            } catch (CustomException e) {
                if (e.getErrorCode() != ErrorCode.KUBE_CONFLICT || attempt >= 4) throw e;
            }
        }
    }

    private JsonNode change(int canvas, String name, String root, String path, JsonNode current, Map<String,Object> template, Request input) {
        String op = input.operation();
        if (op.equals("delete")) {
            api.call(canvas,"DELETE",path,Map.of("propagationPolicy","Foreground","preconditions",Map.of("uid",uid(current))));
            return null;
        }
        var spec = new LinkedHashMap<String,Object>();
        if (!op.equals("restart")) spec.put("replicas",input.replicas());
        else spec.put("template",Map.of("metadata",Map.of("annotations",Map.of("agora.io/restart",UUID.randomUUID().toString()))));
        var metadata = new LinkedHashMap<String,Object>();
        if (op.equals("apply")) {
            var labels = Map.of(OWNER,name);
            spec.put("template",Map.of("metadata",Map.of("labels",labels),"spec",template));
            metadata.putAll(metadata(name, name, input, null));
            if (current==null) {
                spec.put("selector",Map.of("matchLabels",labels));
                spec.put("revisionHistoryLimit",2);
                spec.put("progressDeadlineSeconds",180);
                spec.put("strategy",Map.of("type","RollingUpdate","rollingUpdate",Map.of("maxSurge",1,"maxUnavailable",0)));
                return api.call(canvas,"POST",root,Map.of("kind","Deployment","apiVersion","apps/v1","metadata",metadata,"spec",spec));
            }
        }
        metadata.put("resourceVersion", current.at("/metadata/resourceVersion").asText());
        return api.call(canvas,"PATCH",path,Map.of("metadata",metadata,"spec",spec));
    }

    static String version(JsonNode deployment) {
        return deployment == null ? "" : uid(deployment) + "." + deployment.at("/metadata/generation").asLong();
    }

    private Map<String,Object> deploymentState(int canvas, String name, JsonNode deployment) {
        return summary(name, deployment, pods(canvas, name));
    }

    static Map<String,Object> summary(String name, JsonNode deployment, List<JsonNode> pods) {
        if (deployment==null) {
            var gone = state(name, pods.isEmpty() ? "missing" : "deleting", "", pods, null);
            gone.putAll(Map.of("desired",0,"ready",0));
            return gone;
        }
        var meta = deployment.path("metadata");
        var spec = deployment.path("spec");
        var status = deployment.path("status");
        int desired=spec.path("replicas").asInt(1), ready=status.path("readyReplicas").asInt();
        int updated=status.path("updatedReplicas").asInt(), total=status.path("replicas").asInt();
        boolean observed=status.path("observedGeneration").asLong(-1)>=meta.path("generation").asLong();
        String phase = "progressing", message = "";
        if (observed && updated==desired && ready==desired && total==desired && status.path("availableReplicas").asInt()==desired)
            phase = desired==0 ? "stopped" : "ready";
        if (observed) for (var condition : status.path("conditions")) {
            if ("ProgressDeadlineExceeded".equals(condition.path("reason").asText()) ||
                ("ReplicaFailure".equals(condition.path("type").asText()) && "True".equals(condition.path("status").asText()))) {
                phase="failed"; message=condition.path("message").asText();
            }
        }
        if(meta.hasNonNull("deletionTimestamp"))phase="deleting";
        var result = state(name, phase, version(deployment), pods, deployment);
        result.putAll(Map.of("desired",desired,"ready",ready,"updated",updated,"total",total,
            "image",cut(spec.at("/template/spec/containers/0/image").asText(), 255)));
        if (!message.isEmpty()) result.put("message", cut(message, 400));
        return result;
    }

    // --- Services -------------------------------------------------------------

    private Map<String,Object> service(int canvas, String name, Request input) {
        String root = core(canvas, "services"), op = input.operation();
        var found = items(api.call(canvas, "GET", root + owned(name), null));
        JsonNode current = found.isEmpty() ? null : found.get(found.size() - 1);
        if (op.equals("status")) return serviceState(canvas, name, current);
        if (op.equals("request")) {
            String path = input.path() == null || input.path().isBlank() ? "/" : input.path();
            require(REQUEST_PATH.matcher(path).matches() && !path.contains("..") && !path.toLowerCase(Locale.ROOT).matches(".*%(2e|2f|00|0a|0d).*"), "요청 경로를 확인하세요. 예: /health");
            if (current == null) throw new CustomException(ErrorCode.KUBE_CONFLICT);
            var reply = api.text(canvas, root + "/http:" + current.at("/metadata/name").asText() + ":" + current.at("/spec/ports/0/port").asInt() + "/proxy" + path, REPLY_BYTES);
            return Map.of("status", reply.status(), "type", cut(reply.type(), 120), "body", reply.text(), "truncated", reply.truncated());
        }
        if (!(current == null ? "" : current.at("/metadata/resourceVersion").asText()).equals(input.version()) || (current == null && op.equals("delete")))
            throw new CustomException(ErrorCode.KUBE_CONFLICT);
        if (op.equals("delete")) {
            for (JsonNode old : found) deleteService(canvas, old);
            return serviceState(canvas, name, null);
        }
        require(input.name() != null && SERVICE_NAME.matcher(input.name()).matches(), "서비스 이름은 소문자로 시작하고 소문자·숫자·하이픈만 쓸 수 있습니다.");
        require(port(input.port()) && port(input.targetPort()), "포트는 1~65535로 입력하세요.");
        require(input.targetId() != null && OBJECT_ID.matcher(input.targetId()).matches());
        var metadata = metadata(input.name(), name, input, input.targetId());
        var spec = new LinkedHashMap<String,Object>();
        spec.put("type", "ClusterIP");
        spec.put("selector", Map.of(OWNER, workload(canvas, input.targetId())));
        spec.put("ports", List.of(Map.of("name","main","protocol","TCP","port",input.port(),"targetPort",input.targetPort())));
        JsonNode result;
        if (current != null && input.name().equals(current.at("/metadata/name").asText())) {
            var patch = new LinkedHashMap<String,Object>(metadata);
            patch.put("resourceVersion", input.version());
            result = api.call(canvas, "PATCH", root + "/" + input.name(), Map.of("metadata", patch, "spec", spec));
        } else {
            try { result = api.call(canvas, "POST", root, Map.of("kind","Service","apiVersion","v1","metadata",metadata,"spec",spec)); }
            catch (CustomException e) {
                if (e.getErrorCode() != ErrorCode.KUBE_CONFLICT) throw e;
                throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "이 캔버스에 같은 이름의 서비스가 이미 있습니다.");
            }
            // A name cannot be changed in place; the old one goes once the new one answers.
            for (JsonNode old : found) deleteService(canvas, old);
        }
        return serviceState(canvas, name, result);
    }

    private void deleteService(int canvas, JsonNode service) {
        api.call(canvas, "DELETE", core(canvas, "services") + "/" + service.at("/metadata/name").asText(), Map.of("preconditions", Map.of("uid", uid(service))));
    }

    private Map<String,Object> serviceState(int canvas, String name, JsonNode service) {
        return serviceSummary(name, service, service == null ? List.of() : items(api.call(canvas, "GET",
                "/apis/discovery.k8s.io/v1/namespaces/" + KubernetesApi.namespace(canvas) + "/endpointslices?labelSelector="
                + URLEncoder.encode("kubernetes.io/service-name=" + service.at("/metadata/name").asText(), UTF_8), null)));
    }

    static Map<String,Object> serviceSummary(String name, JsonNode service, List<JsonNode> slices) {
        if (service == null) return state(name, "missing", "", null, null);
        var endpoints = new ArrayList<Map<String,Object>>();
        int ready = 0;
        for (JsonNode slice : slices) for (JsonNode endpoint : slice.path("endpoints")) {
            boolean up = endpoint.at("/conditions/ready").asBoolean(true);
            if (up) ready++;
            if (endpoints.size() < MAX_ENDPOINTS) endpoints.add(Map.of("pod", endpoint.at("/targetRef/name").asText(""),
                    "ip", endpoint.at("/addresses/0").asText(""), "ready", up));
        }
        endpoints.sort(Comparator.comparing(endpoint -> (String) endpoint.get("pod")));
        var state = state(name, service.path("metadata").hasNonNull("deletionTimestamp") ? "deleting" : ready > 0 ? "ready" : "progressing",
                service.at("/metadata/resourceVersion").asText(), null, service);
        state.put("service", service.at("/metadata/name").asText());
        state.put("clusterIP", service.at("/spec/clusterIP").asText());
        state.put("port", service.at("/spec/ports/0/port").asInt());
        state.put("targetPort", service.at("/spec/ports/0/targetPort").asInt());
        state.put("target", annotation(service, TARGET));
        state.put("ready", ready);
        state.put("endpoints", endpoints);
        return state;
    }

    // --- The whole canvas -----------------------------------------------------

    /**
     * The state of every object in `roles`, read with one list per kind. `unlisted` names
     * objects that still run something here but that the caller did not ask about.
     */
    public Map<String,Object> overview(int canvas, Map<String,String> roles) {
        if (!api.configured()) return Map.of("configured", false, "objects", Map.of(), "unlisted", List.of());
        var byOwner = new HashMap<String, List<JsonNode>>();
        var unlisted = new TreeSet<String>();
        var deployments = list(canvas, deployments(canvas), roles, unlisted);
        var services = list(canvas, core(canvas, "services"), roles, unlisted);
        for (JsonNode pod : items(api.call(canvas, "GET", core(canvas, "pods") + owned(null), null))) {
            byOwner.computeIfAbsent(owner(pod), key -> new ArrayList<>()).add(pod);
            note(pod, roles, unlisted);
        }
        var slices = new HashMap<String, List<JsonNode>>();
        if (!services.isEmpty()) for (JsonNode slice : items(api.call(canvas, "GET", "/apis/discovery.k8s.io/v1/namespaces/" + KubernetesApi.namespace(canvas) + "/endpointslices", null)))
            slices.computeIfAbsent(slice.at("/metadata/labels").path("kubernetes.io/service-name").asText(), key -> new ArrayList<>()).add(slice);
        var objects = new LinkedHashMap<String,Object>();
        roles.forEach((id, role) -> {
            String name = workload(canvas, id);
            var pods = byOwner.getOrDefault(name, List.of());
            JsonNode service = services.get(name);
            objects.put(id, switch (role) {
                case SERVICE -> serviceSummary(name, service, service == null ? List.of() : slices.getOrDefault(service.at("/metadata/name").asText(), List.of()));
                case POD -> podState(name, pods);
                default -> summary(name, deployments.get(name), pods);
            });
        });
        return Map.of("configured", true, "objects", objects, "unlisted", unlisted.stream().limit(MAX_IDS).toList());
    }

    private Map<String,JsonNode> list(int canvas, String path, Map<String,String> roles, Set<String> unlisted) {
        var found = new HashMap<String,JsonNode>();
        for (JsonNode item : items(api.call(canvas, "GET", path + owned(null), null))) { found.put(owner(item), item); note(item, roles, unlisted); }
        return found;
    }

    private static void note(JsonNode item, Map<String,String> roles, Set<String> unlisted) {
        String id = annotation(item, OBJECT);
        if (OBJECT_ID.matcher(id).matches() && !roles.containsKey(id) && !item.path("metadata").hasNonNull("deletionTimestamp")) unlisted.add(id);
    }

    /** Stops what belonged to objects the canvas no longer has; they have no controls left. */
    public Map<String,Object> prune(int canvas, Collection<String> deleted) {
        require(deleted.size() <= MAX_IDS && deleted.stream().allMatch(id -> OBJECT_ID.matcher(id).matches()));
        int removed = 0;
        if (!api.configured()) return Map.of("removed", removed);
        for (String id : deleted) {
            String name = workload(canvas, id);
            JsonNode deployment = api.call(canvas, "GET", deployments(canvas) + "/" + name, null);
            if (deployment != null && name.equals(owner(deployment))) {
                api.call(canvas, "DELETE", deployments(canvas) + "/" + name, Map.of("propagationPolicy", "Background", "preconditions", Map.of("uid", uid(deployment))));
                removed++;
            } else for (JsonNode pod : pods(canvas, name)) if (!pod.path("metadata").hasNonNull("deletionTimestamp")) {
                api.call(canvas, "DELETE", core(canvas, "pods") + "/" + pod.at("/metadata/name").asText(), Map.of("preconditions", Map.of("uid", uid(pod))));
                removed++;
            }
            for (JsonNode service : items(api.call(canvas, "GET", core(canvas, "services") + owned(name), null))) { deleteService(canvas, service); removed++; }
        }
        return Map.of("removed", removed);
    }
}
