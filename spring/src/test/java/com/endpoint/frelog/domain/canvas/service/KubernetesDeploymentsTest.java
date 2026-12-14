package com.endpoint.frelog.domain.canvas.service;

import com.endpoint.frelog.domain.canvas.service.KubernetesDeployments.Request;
import com.endpoint.frelog.global.exception.CustomException;
import com.endpoint.frelog.global.exception.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class KubernetesDeploymentsTest {
    final ObjectMapper mapper = new ObjectMapper();
    class Fixture extends KubernetesDeployments {
        String method, path;
        JsonNode sent, current;
        Fixture(){ super(mapper,"","/tmp","docker.io"); }
        @Override JsonNode call(int canvas,String method,String path,Object body){
            this.method=method;
            this.path=path;
            sent=mapper.valueToTree(body);
            if(method.equals("POST"))current=sent;
            return current;
        }
    }
    final Fixture kube=new Fixture();
    Request apply(String version,int replicas,String image) {
        return new Request("box","apply",version,replicas,image,"echo $(date)",List.of("MODE=dev"),null);
    }
    @Test void onlyFixedDeploymentShapeAndRegistry(){
        kube.execute(12,apply("",2,"nginx:alpine"));
        assertEquals("/apis/apps/v1/namespaces/agora-canvas-12/deployments",kube.path);
        var spec=kube.sent.at("/spec/template/spec");
        assertEquals("docker.io/library/nginx:alpine",spec.at("/containers/0/image").asText());
        assertEquals("echo $$(date)",spec.at("/containers/0/command/2").asText());
        assertEquals("dev",spec.at("/containers/0/env/0/value").asText());
        assertFalse(spec.path("automountServiceAccountToken").asBoolean(true));
        assertTrue(spec.at("/securityContext/runAsNonRoot").asBoolean());
        assertFalse(spec.has("volumes"));
        assertNotEquals(KubernetesDeployments.workload(12,"box"),KubernetesDeployments.workload(13,"box"));
        assertThrows(CustomException.class,()->kube.execute(13,apply("",1,"nginx")));
        for(String image:List.of("other.example/x","localhost:5000/x","a/../b","nginx --privileged","a\nb"))
            assertThrows(CustomException.class,()->kube.execute(12,apply("",1,image)));
        assertThrows(CustomException.class,()->kube.execute(12,apply("",13,"nginx")));
        assertThrows(CustomException.class,()->kube.execute(12,apply("",-1,"nginx")));
    }
    @Test void rolloutRequiresCurrentGeneration(){
        var doc=mapper.createObjectNode();
        doc.putObject("metadata").put("generation",2);
        doc.putObject("spec").put("replicas",2);
        var status=doc.putObject("status").put("readyReplicas",2).put("updatedReplicas",2)
                .put("availableReplicas",2).put("replicas",2).put("observedGeneration",1);
        assertEquals("progressing",KubernetesDeployments.summary("test",doc).get("phase"));
        status.put("observedGeneration",2);
        assertEquals("ready",KubernetesDeployments.summary("test",doc).get("phase"));
        status.putArray("conditions").addObject().put("reason","ProgressDeadlineExceeded");
        assertEquals("failed",KubernetesDeployments.summary("test",doc).get("phase"));
    }

    // Run only against a disposable, loopback envtest control plane.
    @Test @EnabledIfEnvironmentVariable(named="AGORA_KUBE_TEST_DIR",matches=".+")
    void liveApi() {
        var live=new KubernetesDeployments(mapper,"https://127.0.0.1:23681",System.getenv("AGORA_KUBE_TEST_DIR"),"docker.io");
        String id="smoke-"+UUID.randomUUID();
        var state=live.execute(12,new Request(id,"status",null,null,null,null,null,null));
        assertEquals("missing",state.get("phase"));
        state=live.execute(12,new Request(id,"apply","",2,"nginx:alpine",null,List.of("MODE=test"),null));
        assertEquals(2,state.get("desired"));
        assertEquals(ErrorCode.KUBE_CONFLICT,assertThrows(CustomException.class,()->live.execute(12,
            new Request(id,"scale","stale",3,null,null,null,null))).getErrorCode());
        state=live.execute(12,new Request(id,"scale",(String)state.get("version"),3,null,null,null,null));
        assertEquals(3,state.get("desired"));
        state=live.execute(12,new Request(id,"restart",(String)state.get("version"),null,null,null,null,null));
        state=live.execute(12,new Request(id,"apply",(String)state.get("version"),1,"busybox:1.37","sleep 3600",List.of(),null));
        assertEquals("docker.io/library/busybox:1.37",state.get("image"));
        state=live.execute(12,new Request(id,"scale",(String)state.get("version"),0,null,null,null,null));
        assertEquals(0,state.get("desired"));
        state=live.execute(12,new Request(id,"delete",(String)state.get("version"),null,null,null,null,null));
        assertEquals("deleting",state.get("phase"));
    }
}
