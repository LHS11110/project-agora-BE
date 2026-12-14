package com.endpoint.frelog.domain.canvas.service;

import com.endpoint.frelog.global.exception.CustomException;
import com.endpoint.frelog.global.exception.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.*;
import java.util.regex.Pattern;
import static java.nio.charset.StandardCharsets.UTF_8;

/** One Deployment per canvas container. Only a fixed subset of the Kubernetes API is exposed. */
@Service
public class KubernetesDeployments {
    private final ObjectMapper json;
    private final String endpoint;
    private final Path credentials;
    private final Set<String> registries;
    private volatile HttpClient client;
    private static final String OWNER = "agora.io/workload";
    private static final Pattern IMAGE = Pattern.compile(
        "(?:[a-z0-9]+(?:[._-]+[a-z0-9]+)*(?::[0-9]{1,5})?/)*[a-z0-9]+(?:[._-]+[a-z0-9]+)*"+
        "(?::[A-Za-z0-9_][A-Za-z0-9_.-]{0,127})?(?:@sha256:[0-9a-f]{64})?");

    public KubernetesDeployments(ObjectMapper json, @Value("${AGORA_KUBE_API:}") String endpoint,
            @Value("${AGORA_KUBE_DIR:/run/agora-kube}") String directory,
            @Value("${AGORA_KUBE_REGISTRIES:docker.io}") String registries) {
        this.json = json;
        this.endpoint = endpoint.strip().replaceAll("/+$", "");
        this.credentials = Path.of(directory);
        this.registries = new HashSet<>(Arrays.asList(registries.split("\\s*,\\s*")));
    }

    public record Request(String objectId, String operation, String version, Integer replicas,
                          String image, String command, List<String> env, String passwordGrant) {}

    static String workload(int canvas, String objectId) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest((canvas+":"+objectId).getBytes(UTF_8));
            return "workload-" + HexFormat.of().formatHex(hash,0,16);
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static void require(boolean valid) {
        if (!valid) throw new CustomException(ErrorCode.INVALID_INPUT_VALUE, "Kubernetes 요청 값을 확인하세요.");
    }

    private Map<String,Object> pod(Request input) {
        String image = input.image();
        require(image != null && image.length() <= 255 && IMAGE.matcher(image).matches());
        String first = image.split("/",2)[0];
        boolean qualified = image.contains("/") && (first.contains(".") || first.contains(":") || first.equals("localhost"));
        String registry = qualified ? first : "docker.io";
        require(registries.contains(registry));
        if (!qualified) image = "docker.io/" + (image.contains("/") ? "" : "library/") + image;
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
        app.put("resources", Map.of("requests", Map.of("cpu","50m","memory","64Mi"),
                "limits",Map.of("cpu","500m","memory","512Mi","ephemeral-storage","512Mi")));
        app.put("securityContext",Map.of("allowPrivilegeEscalation",false,"capabilities",Map.of("drop",List.of("ALL"))));
        return Map.of("automountServiceAccountToken",false,"enableServiceLinks",false,
                "securityContext",Map.of("runAsNonRoot",true,"runAsUser",10001,"runAsGroup",10001,
                        "seccompProfile",Map.of("type","RuntimeDefault")),
                "containers",List.of(app));
    }

    public Map<String,Object> execute(int canvas, Request input) {
        require(canvas>0 && input!=null && input.objectId()!=null && input.objectId().matches("[a-zA-Z0-9_-]{1,128}"));
        String op = input.operation();
        require(op!=null && Set.of("status","apply","scale","restart","delete").contains(op));
        if (op.equals("scale") || op.equals("apply"))
            require(input.replicas()!=null && input.replicas()>=0 && input.replicas()<=12);
        var template = op.equals("apply") ? pod(input) : null;
        String name = workload(canvas,input.objectId());
        String root = "/apis/apps/v1/namespaces/agora-canvas-"+canvas+"/deployments";
        String path = root+"/"+name;
        JsonNode current = call(canvas,"GET",path,null);
        if (current!=null) {
            if (!name.equals(current.path("metadata").path("labels").path(OWNER).asText()))
                throw new CustomException(ErrorCode.ACCESS_DENIED);
        }
        if (op.equals("status")) return summary(name,current);
        String version = current==null ? "" : current.path("metadata").path("resourceVersion").asText();
        if (!version.equals(input.version()) || (current==null && !op.equals("apply")) ||
                (current!=null && current.path("metadata").hasNonNull("deletionTimestamp")))
            throw new CustomException(ErrorCode.KUBE_CONFLICT);
        if (op.equals("delete")) {
            call(canvas,"DELETE",path,Map.of("propagationPolicy","Foreground","preconditions",
                    Map.of("uid",current.path("metadata").path("uid").asText(),"resourceVersion",version)));
            return Map.of("name",name,"phase","deleting");
        }
        var spec = new LinkedHashMap<String,Object>();
        if (!op.equals("restart")) spec.put("replicas",input.replicas());
        if (op.equals("restart")) {
            spec.put("template",Map.of("metadata",Map.of("annotations",
                    Map.of("agora.io/restart",UUID.randomUUID().toString()))));
        }
        if (op.equals("apply")) {
            var labels = Map.of(OWNER,name);
            spec.put("template",Map.of("metadata",Map.of("labels",labels),"spec",template));
            if (current==null) {
                spec.put("selector",Map.of("matchLabels",labels));
                spec.put("revisionHistoryLimit",2);
                spec.put("progressDeadlineSeconds",180);
                spec.put("strategy",Map.of("type","RollingUpdate","rollingUpdate",Map.of("maxSurge",1,"maxUnavailable",0)));
                return summary(name,call(canvas,"POST",root,Map.of("kind","Deployment","apiVersion","apps/v1",
                        "metadata",Map.of("name",name,"labels",labels),"spec",spec)));
            }
        }
        return summary(name,call(canvas,"PATCH",path,Map.of("metadata",Map.of("resourceVersion",version),"spec",spec)));
    }

    static Map<String,Object> summary(String name, JsonNode deployment) {
        if (deployment==null) return Map.of("name",name,"phase","missing","version","","desired",0,"ready",0);
        var meta = deployment.path("metadata");
        var spec = deployment.path("spec");
        var status = deployment.path("status");
        int desired=spec.path("replicas").asInt(1), ready=status.path("readyReplicas").asInt();
        int updated=status.path("updatedReplicas").asInt(), total=status.path("replicas").asInt();
        boolean observed=status.path("observedGeneration").asLong(-1)>=meta.path("generation").asLong();
        String phase = "progressing";
        if (observed && updated==desired && ready==desired && total==desired && status.path("availableReplicas").asInt()==desired)
            phase = desired==0 ? "stopped" : "ready";
        if (observed) for (var condition : status.path("conditions")) {
            if ("ProgressDeadlineExceeded".equals(condition.path("reason").asText()) ||
                ("ReplicaFailure".equals(condition.path("type").asText()) && "True".equals(condition.path("status").asText())))
                phase="failed";
        }
        if(meta.hasNonNull("deletionTimestamp"))phase="deleting";
        return Map.of("name",name,"version",meta.path("resourceVersion").asText(),"phase",phase,
            "desired",desired,"ready",ready,"updated",updated,"total",total,
            "image",spec.at("/template/spec/containers/0/image").asText());
    }

    private synchronized HttpClient client() throws Exception {
        if (client!=null) return client;
        URI server = URI.create(endpoint);
        if (!"https".equals(server.getScheme()) || server.getHost()==null || server.getUserInfo()!=null ||
                !server.getPath().isEmpty() || server.getQuery()!=null || server.getFragment()!=null)
            throw new CustomException(ErrorCode.KUBE_UNAVAILABLE);
        var store=KeyStore.getInstance(KeyStore.getDefaultType());
        store.load(null,null);
        try(var file=Files.newInputStream(credentials.resolve("ca.crt"))) {
            int i=0;
            for(var cert:CertificateFactory.getInstance("X.509").generateCertificates(file))
                store.setCertificateEntry("ca"+i++,cert);
        }
        var trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        var tls=SSLContext.getInstance("TLS");
        tls.init(null,trust.getTrustManagers(),null);
        client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).sslContext(tls).build();
        return client;
    }

    JsonNode call(int canvas, String method, String path, Object body) {
        try {
            var transport=client();
            String token=Files.readString(credentials.resolve(canvas+".token")).strip();
            if(token.isBlank())throw new CustomException(ErrorCode.KUBE_UNAVAILABLE);
            var request=HttpRequest.newBuilder(URI.create(endpoint+path)).timeout(Duration.ofSeconds(8))
                    .header("Authorization","Bearer "+token).header("Accept","application/json")
                    .header("Content-Type",method.equals("PATCH")?"application/merge-patch+json":"application/json")
                    .method(method,body==null?HttpRequest.BodyPublishers.noBody():
                            HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body))).build();
            var reply=transport.send(request,HttpResponse.BodyHandlers.ofByteArray());
            int code=reply.statusCode();
            if(code==404 && method.equals("GET"))return null;
            if(code==409 || code==404)throw new CustomException(ErrorCode.KUBE_CONFLICT);
            if(code==422)throw new CustomException(ErrorCode.INVALID_INPUT_VALUE,"Kubernetes 배포 설정을 확인하세요.");
            if(code==403)throw new CustomException(ErrorCode.ACCESS_DENIED,"Kubernetes 권한 또는 리소스 할당량을 확인하세요.");
            if(code<200 || code>=300)throw new CustomException(ErrorCode.KUBE_UNAVAILABLE);
            return json.readTree(reply.body());
        } catch(CustomException e){throw e;}
        catch(Exception e){
            if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            throw new CustomException(ErrorCode.KUBE_UNAVAILABLE);
        }
    }
}
