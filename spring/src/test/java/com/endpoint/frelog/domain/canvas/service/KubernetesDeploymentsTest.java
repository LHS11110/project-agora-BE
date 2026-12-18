package com.endpoint.frelog.domain.canvas.service;

import com.endpoint.frelog.domain.canvas.service.KubernetesDeployments.Request;
import com.endpoint.frelog.global.exception.CustomException;
import com.endpoint.frelog.global.exception.ErrorCode;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import java.nio.file.*;
import java.util.*;
import java.util.function.Predicate;
import static com.endpoint.frelog.domain.canvas.service.KubernetesDeployments.*;
import static org.junit.jupiter.api.Assertions.*;

class KubernetesDeploymentsTest {
    final ObjectMapper mapper = new ObjectMapper();

    /** Keeps one Deployment; every list is empty. */
    class Fixture extends KubernetesApi {
        String path;
        JsonNode sent, current;
        int conflicts, writes;
        Fixture(){ super(mapper,"https://cluster.invalid","/tmp",""); }
        @Override public JsonNode call(int canvas,String method,String path,Object body){
            if(method.equals("GET"))return path.contains("?labelSelector")?mapper.createObjectNode():current;
            this.path=path; sent=mapper.valueToTree(body); writes++;
            if(conflicts-->0)throw new CustomException(ErrorCode.KUBE_CONFLICT);
            if(method.equals("POST"))current=sent;
            return current;
        }
    }
    final Fixture cluster=new Fixture();
    final KubernetesDeployments kube=new KubernetesDeployments(cluster,"docker.io");

    Request apply(String version,int replicas,String image) {
        return new Request("box","apply",version,replicas,image,"echo $(date)",List.of("MODE=dev"),null);
    }
    static Request of(String id,String op,Object version,Integer replicas){ return new Request(id,op,(String)version,replicas,null,null,null,null); }
    static Request service(String id,Object version,String name,int port,int targetPort,String target){
        return new Request(id,"apply",(String)version,null,null,null,null,null,name,port,targetPort,target,null,null,"r1",null);
    }

    @Test void onlyFixedDeploymentShapeAndRegistry(){
        kube.execute(12,CONTAINER,apply("",2,"nginx:alpine"));
        assertEquals("/apis/apps/v1/namespaces/agora-canvas-12/deployments",cluster.path);
        var spec=cluster.sent.at("/spec/template/spec");
        assertEquals("docker.io/library/nginx:alpine",spec.at("/containers/0/image").asText());
        assertEquals("echo $$(date)",spec.at("/containers/0/command/2").asText());
        assertEquals("dev",spec.at("/containers/0/env/0/value").asText());
        assertFalse(spec.path("automountServiceAccountToken").asBoolean(true));
        assertTrue(spec.at("/securityContext/runAsNonRoot").asBoolean());
        assertFalse(spec.has("volumes"));
        assertFalse(spec.at("/containers/0").has("readinessProbe"));
        assertEquals("box",cluster.sent.at("/metadata/annotations").path("agora.io/object").asText());
        assertNotEquals(workload(12,"box"),workload(13,"box"));
        assertThrows(CustomException.class,()->kube.execute(13,CONTAINER,apply("",1,"nginx")));
        for(String image:List.of("other.example/x","localhost:5000/x","a/../b","nginx --privileged","a\nb"))
            assertThrows(CustomException.class,()->kube.execute(12,CONTAINER,apply("",1,image)));
        assertThrows(CustomException.class,()->kube.execute(12,CONTAINER,apply("",13,"nginx")));
        assertThrows(CustomException.class,()->kube.execute(12,CONTAINER,apply("",-1,"nginx")));
        assertThrows(CustomException.class,()->kube.execute(12,SERVICE,of("box","scale","",1)));
        assertThrows(CustomException.class,()->kube.execute(12,POD,of("box","restart","",null)));
        assertThrows(CustomException.class,()->kube.execute(12,"network-switch",of("box","status",null,null)));
    }

    @Test void aMovingStatusIsNoConflictButAnotherChangeIs(){
        kube.execute(12,DEPLOYMENT,apply("",2,"nginx"));
        ((ObjectNode)cluster.current.path("metadata")).put("uid","u1").put("generation",3).put("resourceVersion","100");
        cluster.conflicts=2; cluster.writes=0;
        kube.execute(12,DEPLOYMENT,of("box","scale","u1.3",4));
        assertEquals(3,cluster.writes,"the write is repeated on the newest resourceVersion");
        assertEquals("100",cluster.sent.at("/metadata/resourceVersion").asText());
        for(String stale:List.of("u1.2","u0.3",""))
            assertEquals(ErrorCode.KUBE_CONFLICT,assertThrows(CustomException.class,()->kube.execute(12,DEPLOYMENT,of("box","scale",stale,4))).getErrorCode());
    }

    @Test void rolloutRequiresCurrentGeneration(){
        var doc=mapper.createObjectNode();
        doc.putObject("metadata").put("generation",2);
        doc.putObject("spec").put("replicas",2);
        var status=doc.putObject("status").put("readyReplicas",2).put("updatedReplicas",2)
                .put("availableReplicas",2).put("replicas",2).put("observedGeneration",1);
        assertEquals("progressing",summary("test",doc,List.of()).get("phase"));
        status.put("observedGeneration",2);
        assertEquals("ready",summary("test",doc,List.of()).get("phase"));
        status.putArray("conditions").addObject().put("reason","ProgressDeadlineExceeded").put("message","too slow");
        assertEquals("failed",summary("test",doc,List.of()).get("phase"));
        assertEquals("too slow",summary("test",doc,List.of()).get("message"));
    }

    @Test void podsSayWhyTheyDoNotRun() throws Exception {
        var pod=mapper.readTree("""
            {"metadata":{"name":"a"},"spec":{"containers":[{"image":"x"}]},"status":{"phase":"Running","podIP":"10.1.1.1","containerStatuses":[
             {"ready":false,"restartCount":4,"state":{"waiting":{"reason":"CrashLoopBackOff","message":"back-off"}},"lastState":{"terminated":{"exitCode":1}}}]}}""");
        var summary=podSummary(pod);
        assertEquals("waiting",summary.get("phase"));
        assertEquals("CrashLoopBackOff",summary.get("reason"));
        assertEquals(1,summary.get("exitCode"));
        assertEquals(4,summary.get("restarts"));
        pod=mapper.readTree("""
            {"metadata":{"name":"a"},"spec":{"containers":[{"image":"x"}]},"status":{"phase":"Pending","conditions":[
             {"type":"PodScheduled","status":"False","reason":"Unschedulable","message":"Insufficient cpu"}]}}""");
        assertEquals("Unschedulable",podSummary(pod).get("reason"));
        assertEquals("pending",podSummary(pod).get("phase"));
    }

    @Test void serviceInputIsChecked(){
        for(String name:List.of("Web","-a","a-","a.b","a/b","1a",""))
            assertThrows(CustomException.class,()->kube.execute(12,SERVICE,service("s","",name,80,80,"box")));
        assertThrows(CustomException.class,()->kube.execute(12,SERVICE,service("s","","web",0,80,"box")));
        for(String path:List.of("x","/../a","/%2e%2e/a","/a b","/a\r\nb","//"+"a".repeat(1100)))
            assertThrows(CustomException.class,()->kube.execute(12,SERVICE,new Request("s","request",null,null,null,null,null,null,null,null,null,null,null,path,null,null)));
    }

    @Test void anUnconfiguredClusterIsToldApartAndTokensAreRequested() throws Exception {
        assertEquals(false,new KubernetesDeployments(new KubernetesApi(mapper,"","/tmp",""),"docker.io").overview(12,Map.of("a",DEPLOYMENT)).get("configured"));
        Path dir=Files.createTempDirectory("kube"), requests=Files.createDirectory(dir.resolve("requests"));
        var api=new KubernetesApi(mapper,"https://127.0.0.1:1",dir.toString(),requests.toString());
        api.canvasDeleted(new com.endpoint.frelog.domain.canvas.runtime.RuntimeCleanupCoordinator.Deleted(9));
        assertTrue(Files.exists(requests.resolve("9.remove")));
        var issuer=Thread.ofVirtual().start(()->{ try{ while(!Files.exists(requests.resolve("7.request")))Thread.sleep(20); Files.writeString(dir.resolve("7.token"),"t"); }catch(Exception e){ throw new RuntimeException(e); } });
        assertThrows(CustomException.class,()->api.call(7,"GET","/x",null),"nothing listens on this port");
        issuer.join();
    }

    // Against a disposable cluster with working nodes; see docs/KUBERNETES.md in the frontend repository.
    Map<String,Object> await(KubernetesDeployments live,String role,String id,Predicate<Map<String,Object>> done) throws Exception {
        Map<String,Object> state=null;
        for(int i=0;i<240;i++){
            state=live.execute(12,role,of(id,"status",null,null));
            if(done.test(state))return state;
            Thread.sleep(500);
        }
        return fail(role+" did not settle: "+state);
    }
    @SuppressWarnings("unchecked") static List<Map<String,Object>> list(Map<String,Object> state,String key){ return (List<Map<String,Object>>)state.get(key); }

    @Test @EnabledIfEnvironmentVariable(named="AGORA_KUBE_TEST_DIR",matches=".+")
    void liveCluster() throws Exception {
        var live=new KubernetesDeployments(new KubernetesApi(mapper,System.getenv().getOrDefault("AGORA_KUBE_TEST_API","https://127.0.0.1:23681"),System.getenv("AGORA_KUBE_TEST_DIR"),""),"docker.io");
        String run=UUID.randomUUID().toString().substring(0,8), web="web-"+run, svc="svc-"+run, solo="solo-"+run;
        String serve="mkdir -p /tmp/w && echo $NAME-$(hostname) > /tmp/w/index.html && exec httpd -f -p 8080 -h /tmp/w";
        try {
            assertEquals("missing",live.execute(12,DEPLOYMENT,of(web,"status",null,null)).get("phase"));
            var state=live.execute(12,DEPLOYMENT,new Request(web,"apply","",2,"busybox:1.37",serve.replace("$(hostname)","`hostname`"),List.of("NAME=v1"),null,"web",8080,null,null,null,null,"r1",null));
            assertEquals(2,state.get("desired"));
            // Right after an apply the controllers keep writing: scaling must still work.
            state=live.execute(12,DEPLOYMENT,of(web,"scale",state.get("version"),3));
            String stale=(String)state.get("version");
            state=live.execute(12,DEPLOYMENT,of(web,"restart",stale,null));
            assertEquals(ErrorCode.KUBE_CONFLICT,assertThrows(CustomException.class,()->live.execute(12,DEPLOYMENT,of(web,"scale",stale,1))).getErrorCode());
            state=await(live,DEPLOYMENT,web,s->"ready".equals(s.get("phase"))&&list(s,"pods").size()==3);
            assertEquals("r1",state.get("revision"));

            var service=live.execute(12,SERVICE,service(svc,"","s"+run,80,8080,web));
            service=await(live,SERVICE,svc,s->Integer.valueOf(3).equals(s.get("ready")));
            var answers=new HashSet<String>();
            for(int i=0;i<40&&answers.size()<3;i++){
                var reply=live.execute(12,SERVICE,new Request(svc,"request",null,null,null,null,null,null,null,null,null,null,null,"/",null,null));
                assertEquals(200,reply.get("status"),reply.toString());
                answers.add(((String)reply.get("body")).strip());
            }
            assertEquals(3,answers.size(),"the service spreads requests over the pods: "+answers);
            assertEquals(404,live.execute(12,SERVICE,new Request(svc,"request",null,null,null,null,null,null,null,null,null,null,null,"/none",null,null)).get("status"));

            // A deleted pod is replaced.
            String victim=(String)list(state,"pods").get(0).get("name");
            live.execute(12,DEPLOYMENT,new Request(web,"pod_delete",null,null,null,null,null,null,null,null,null,null,victim,null,null,null));
            state=await(live,DEPLOYMENT,web,s->"ready".equals(s.get("phase"))&&list(s,"pods").size()==3&&list(s,"pods").stream().noneMatch(p->victim.equals(p.get("name"))));

            // Another pod reaches the service by name; nothing outside the namespace answers.
            String client="sleep 1; wget -qO- -T 5 http://s"+run+" && echo reached; wget -qO- -T 5 http://1.1.1.1 && echo leaked; echo done; sleep 600";
            live.execute(12,POD,new Request(solo,"apply","",null,"busybox:1.37",client,List.of(),null,"client",null,null,null,null,null,"p1",null));
            var pod=await(live,POD,solo,s->"ready".equals(s.get("phase")));
            String podName=(String)list(pod,"pods").getLast().get("name"), output="";
            for(int i=0;i<60&&!output.contains("done");i++){ Thread.sleep(500); output=(String)live.execute(12,POD,new Request(solo,"logs",null,null,null,null,null,null,null,null,null,null,podName,null,null,null)).get("output"); }
            assertTrue(output.contains("v1-")&&output.contains("reached"),output);
            assertFalse(output.contains("leaked"),output);
            assertEquals(ErrorCode.ACCESS_DENIED,assertThrows(CustomException.class,()->live.execute(12,DEPLOYMENT,new Request(web,"pod_delete",null,null,null,null,null,null,null,null,null,null,podName,null,null,null))).getErrorCode());

            // Rolling update, then a version that cannot run: the old pods stay.
            state=live.execute(12,DEPLOYMENT,new Request(web,"apply",(String)state.get("version"),2,"busybox:1.37",serve.replace("$(hostname)","`hostname`"),List.of("NAME=v2"),null,"web",8080,null,null,null,null,"r2",null));
            state=await(live,DEPLOYMENT,web,s->"ready".equals(s.get("phase"))&&list(s,"pods").size()==2);
            assertTrue(((String)live.execute(12,SERVICE,new Request(svc,"request",null,null,null,null,null,null,null,null,null,null,null,"/",null,null)).get("body")).startsWith("v2-"));
            state=live.execute(12,DEPLOYMENT,new Request(web,"apply",(String)state.get("version"),2,"nginx:alpine",null,List.of(),null,"web",8080,null,null,null,null,"r3",null));
            state=await(live,DEPLOYMENT,web,s->list(s,"pods").stream().anyMatch(p->"CrashLoopBackOff".equals(p.get("reason"))));
            assertEquals(2,state.get("ready"),"the running version keeps serving");

            // Point the service at the pod and back, rename it, then compare with the overview.
            service=live.execute(12,SERVICE,service(svc,live.execute(12,SERVICE,of(svc,"status",null,null)).get("version"),"s"+run,80,8080,solo));
            assertEquals(solo,service.get("target"));
            service=live.execute(12,SERVICE,service(svc,service.get("version"),"renamed-"+run,81,8080,web));
            assertEquals("renamed-"+run,service.get("service"));
            var all=live.overview(12,Map.of(web,DEPLOYMENT,svc,SERVICE,"never-"+run,POD));
            @SuppressWarnings("unchecked") var objects=(Map<String,Map<String,Object>>)all.get("objects");
            assertEquals(2,objects.get(web).get("desired"));
            assertEquals("missing",objects.get("never-"+run).get("phase"));
            assertEquals(81,objects.get(svc).get("port"));
            assertTrue(((List<?>)all.get("unlisted")).contains(solo));

            state=live.execute(12,DEPLOYMENT,of(web,"scale",live.execute(12,DEPLOYMENT,of(web,"status",null,null)).get("version"),0));
            assertEquals(0,state.get("desired"));
            assertEquals("deleting",live.execute(12,DEPLOYMENT,of(web,"delete",state.get("version"),null)).get("phase"));
            await(live,DEPLOYMENT,web,s->"missing".equals(s.get("phase")));
        } finally { live.prune(12,List.of(web,svc,solo)); }
        await(live,POD,solo,s->"missing".equals(s.get("phase")));
        assertEquals("missing",live.execute(12,SERVICE,of(svc,"status",null,null)).get("phase"));
    }
}
