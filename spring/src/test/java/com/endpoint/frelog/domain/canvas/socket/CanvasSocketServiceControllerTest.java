package com.endpoint.frelog.domain.canvas.socket;
import com.endpoint.frelog.domain.canvas.service.*;
import com.endpoint.frelog.domain.canvas.controller.*;
import com.endpoint.frelog.domain.canvas.bot.*;
import com.endpoint.frelog.domain.canvas.github.*;
import com.endpoint.frelog.domain.canvas.terminal.*;
import com.endpoint.frelog.domain.user.controller.*;
import com.endpoint.frelog.domain.user.repository.*;
import com.endpoint.frelog.domain.user.entity.*;
import com.endpoint.frelog.domain.canvas.dto.CanvasDocument;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import java.util.*;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class CanvasSocketServiceControllerTest {
 static final String TOKEN="test-internal-token-at-least-32-characters";
 @TempDir Path directory;
 final ObjectMapper json=new ObjectMapper();
 final CanvasService canvases=mock(CanvasService.class);final CanvasResourceService resources=mock(CanvasResourceService.class);final UserRepository users=mock(UserRepository.class);
 CanvasSocketServiceController controller(boolean write){
  return controller(write,mock(CanvasPdfController.class));
 }
 CanvasSocketServiceController controller(boolean write,CanvasPdfController pdf){
  User user=mock(User.class);when(user.getUserId()).thenReturn(2L);when(user.isActive()).thenReturn(true);when(users.findById(2L)).thenReturn(Optional.of(user));
  var doc=new CanvasDocument("Test",1,1L,null,"team");doc.setPeople(List.of(1L,2L));doc.setInnerGroup(Map.of("admin-group",List.of(1L),"team",List.of(2L)));doc.setGroupPermissions(Map.of("team",Map.of("read",true,"write",write,"execute",false)));
  when(canvases.getCanvasItemDocument(eq(1),any(),eq("socket-service-access"))).thenReturn(doc);when(resources.getCanvasDirectory(1)).thenReturn(directory);
  return new CanvasSocketServiceController(canvases,resources,mock(CanvasMediaController.class),pdf,mock(CanvasController.class),mock(CanvasBotService.class),mock(CanvasGithubService.class),mock(UserProfileController.class),mock(CanvasTerminalSocket.class),users,json,mock(com.endpoint.frelog.domain.link.LinkPreviewController.class),TOKEN);
 }
 @Test void mvcRequestConversionAndErrorStatusMatchTheDeployedJacksonVersion()throws Exception{
  var mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup(controller(true)).setControllerAdvice(new com.endpoint.frelog.global.exception.GlobalExceptionHandler()).build();
  var body="{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"api\",\"method\":\"GET\",\"path\":\"/bots\"}}";
  mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/internal/canvas/socket").header("X-Agora-Internal-Token",TOKEN).contentType("application/json").content(body)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
  mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/internal/canvas/socket").header("X-Agora-Internal-Token","wrong").contentType("application/json").content(body)).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
 }
 @Test void internalSecretIsRequiredBeforeReadingIdentity()throws Exception{
  var c=controller(true);var error=assertThrows(ResponseStatusException.class,()->c.exchange("wrong",json.readTree("{}")));assertEquals(401,error.getStatusCode().value());verifyNoInteractions(canvases);
 }
 @Test void readersCannotBeginUploads()throws Exception{
  var c=controller(false);var request=json.readTree("{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"upload_begin\",\"path\":\"/media\",\"files\":[{\"field\":\"file\",\"size\":4}]}}");
  assertEquals(403,assertThrows(ResponseStatusException.class,()->c.exchange(TOKEN,request)).getStatusCode().value());verifyNoInteractions(resources);
 }
 @Test void chunkRetriesAreIdempotentAndFutureOffsetsAreRejected()throws Exception{
  var c=controller(true);var request=json.readTree("{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"upload_begin\",\"path\":\"/media\",\"files\":[{\"field\":\"file\",\"name\":\"sample.mp4\",\"type\":\"video/mp4\",\"size\":12}]}}");
  var started=(Map<?,?>)c.exchange(TOKEN,request);var body=(com.fasterxml.jackson.databind.node.ObjectNode)request.path("request");body.remove("files");body.put("operation","upload_chunk");body.put("uploadId",started.get("uploadId").toString());body.put("index",0);body.put("offset",0);body.put("data","AQIDBA==");
  assertEquals(4L,((Map<?,?>)c.exchange(TOKEN,request)).get("offset"));assertEquals(4L,((Map<?,?>)c.exchange(TOKEN,request)).get("offset"));
  body.put("offset",5);assertEquals(409,assertThrows(ResponseStatusException.class,()->c.exchange(TOKEN,request)).getStatusCode().value());
  body.put("operation","upload_cancel");c.exchange(TOKEN,request);assertEquals(410,assertThrows(ResponseStatusException.class,()->c.exchange(TOKEN,request)).getStatusCode().value());
 }
 @Test void acceptsLargeDeclaredMediaAndPdfSizes() throws Exception {
  var c=controller(true);
  for(String path : List.of("/media","/pdfs")){
   var request=json.readTree("""
    {"canvasId":1,"userId":2,"request":{"operation":"upload_begin","path":"%s","files":[{"field":"file","size":2147483649}]}}
    """.formatted(path));
   assertTrue(((Map<?,?>)c.exchange(TOKEN,request)).containsKey("uploadId"));
  }
 }
 @Test void storesPdfLargerThanTheFormerLimitFromChunks() throws Exception {
  var c=controller(true,new CanvasPdfController(canvases,new CanvasPdfService(resources)));
  byte[] file=new byte[6*1024*1024+7];
  byte[] header="%PDF-1.7".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
  System.arraycopy(header,0,file,0,header.length);
  file[file.length-1]=42;
  var request=json.readTree("""
   {"canvasId":1,"userId":2,"request":{"operation":"upload_begin","path":"/pdfs","files":[{"field":"file","size":%d}]}}
   """.formatted(file.length));
  var started=(Map<?,?>)c.exchange(TOKEN,request);
  int limit=((Number)started.get("chunkSize")).intValue();
  var part=(com.fasterxml.jackson.databind.node.ObjectNode)request.path("request");
  part.put("uploadId",started.get("uploadId").toString());
  part.put("operation","upload_chunk");part.put("index",0);
  for(int start=0;start<file.length;start+=limit){
   int end=Math.min(start+limit,file.length);
   part.put("offset",start);part.put("data",Base64.getEncoder().encodeToString(Arrays.copyOfRange(file,start,end)));
   assertEquals((long)end,((Map<?,?>)c.exchange(TOKEN,request)).get("offset"));
  }
  part.put("operation","upload_finish");
  var saved=(Map<?,?>)c.exchange(TOKEN,request);
  String path=saved.get("src").toString();
  assertArrayEquals(file,Files.readAllBytes(directory.resolve("pdfs").resolve(path.substring(path.lastIndexOf('/')+1)+".pdf")));
 }
 @Test void storesAndReadsChunkedNotebookOriginal() throws Exception {
  var c=controller(true);
  var request=json.readTree("""
   {"canvasId":1,"userId":2,"request":{"operation":"upload_begin","path":"/notebooks","files":[{"field":"file","size":7}]}}
   """);
  var started=(Map<?,?>)c.exchange(TOKEN,request);
  var part=(com.fasterxml.jackson.databind.node.ObjectNode)request.path("request");
  part.put("uploadId",started.get("uploadId").toString());
  part.put("operation","upload_chunk");part.put("index",0);part.put("offset",0);part.put("data","AQIDBA==");
  assertEquals(4L,((Map<?,?>)c.exchange(TOKEN,request)).get("offset"));
  part.put("offset",4);part.put("data","BQYH");
  assertEquals(7L,((Map<?,?>)c.exchange(TOKEN,request)).get("offset"));
  part.put("operation","upload_finish");
  var saved=(Map<?,?>)c.exchange(TOKEN,request);
  assertEquals(saved,c.exchange(TOKEN,request));
  part.put("operation","resource");part.put("path",saved.get("src").toString().substring("/api/canvases/1".length()));part.put("offset",0);
  var fetched=(Map<?,?>)c.exchange(TOKEN,request);
  assertArrayEquals(new byte[]{1,2,3,4,5,6,7},Base64.getDecoder().decode(fetched.get("data").toString()));
 }
 @Test void uploadsAndReadsPngImagesThroughCanvasSocketMediaEndpoints()throws Exception{
  User user=mock(User.class);when(user.getUserId()).thenReturn(2L);when(user.isActive()).thenReturn(true);when(users.findById(2L)).thenReturn(Optional.of(user));
  var doc=new CanvasDocument("Test",1,1L,null,"team");doc.setPeople(List.of(1L,2L));doc.setInnerGroup(Map.of("admin-group",List.of(1L),"team",List.of(2L)));doc.setGroupPermissions(Map.of("team",Map.of("read",true,"write",true,"execute",false)));
  when(canvases.getCanvasItemDocument(eq(1),any(),eq("socket-service-access"))).thenReturn(doc);
  when(canvases.getCanvasItemDocument(eq(1),any(),eq("media-access"))).thenReturn(doc);
  when(resources.getCanvasDirectory(1)).thenReturn(directory);
  var mediaController=new CanvasMediaController(canvases,new CanvasMediaService(resources));
  var c=new CanvasSocketServiceController(canvases,resources,mediaController,mock(CanvasPdfController.class),mock(CanvasController.class),mock(CanvasBotService.class),mock(CanvasGithubService.class),mock(UserProfileController.class),mock(CanvasTerminalSocket.class),users,json,mock(com.endpoint.frelog.domain.link.LinkPreviewController.class),TOKEN);

  byte[] png=new byte[]{
   (byte)0x89,0x50,0x4E,0x47,0x0D,0x0A,0x1A,0x0A,0x00,0x00,0x00,0x0D,0x49,0x48,0x44,0x52,
   0x00,0x00,0x00,0x01,0x00,0x00,0x00,0x01,0x08,0x06,0x00,0x00,0x00,0x1F,0x15,(byte)0xC4,
   (byte)0x89,0x00,0x00,0x00,0x0A,0x49,0x44,0x41,0x54,0x78,(byte)0x9C,0x63,0x00,0x01,0x00,0x00,
   0x05,0x00,0x01,0x0D,0x0A,0x2D,(byte)0xB4,0x00,0x00,0x00,0x00,0x49,0x45,0x4E,0x44,(byte)0xAE,
   0x42,0x60,(byte)0x82
  };
  var beginReq=json.readTree("{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"upload_begin\",\"path\":\"/media\",\"files\":[{\"field\":\"file\",\"name\":\"shot.png\",\"type\":\"image/png\",\"size\":"+png.length+"}]}}");
  var started=(Map<?,?>)c.exchange(TOKEN,beginReq);
  String uploadId=started.get("uploadId").toString();

  var chunkReq=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree("{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"upload_chunk\",\"path\":\"/media\",\"uploadId\":\""+uploadId+"\",\"index\":0,\"offset\":0}}");
  ((com.fasterxml.jackson.databind.node.ObjectNode)chunkReq.path("request")).put("data",Base64.getEncoder().encodeToString(png));
  assertEquals((long)png.length,((Map<?,?>)c.exchange(TOKEN,chunkReq)).get("offset"));

  var finishReq=json.readTree("{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"upload_finish\",\"path\":\"/media\",\"uploadId\":\""+uploadId+"\"}}");
  var uploaded=(Map<?,?>)c.exchange(TOKEN,finishReq);
  assertEquals("image",uploaded.get("mediaType"));
  String url=uploaded.get("url").toString();
  assertTrue(url.endsWith(".png"));

  String resourcePath=url.substring("/api/canvases/1".length());
  var readReq=json.readTree("{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"resource\",\"path\":\""+resourcePath+"\",\"offset\":0}}");
  var fetched=(Map<?,?>)c.exchange(TOKEN,readReq);
  assertEquals("image/png",fetched.get("type"));
  assertArrayEquals(png,Base64.getDecoder().decode(fetched.get("data").toString()));

  var svgReq=json.readTree("{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"resource\",\"path\":\"/media/11111111-1111-4111-8111-111111111111.svg\",\"offset\":0}}");
  assertEquals(400,assertThrows(ResponseStatusException.class,()->c.exchange(TOKEN,svgReq)).getStatusCode().value());
 }
 @Test void terminalAccountOverSocketRequiresExecuteAndDerivesAdminFromDocument()throws Exception{
  User user=mock(User.class);when(user.getUserId()).thenReturn(2L);when(user.getNickname()).thenReturn("Member");when(user.isActive()).thenReturn(true);when(users.findById(2L)).thenReturn(Optional.of(user));
  var doc=new CanvasDocument("Test",1,1L,null,"team");doc.setPeople(List.of(1L,2L));doc.setInnerGroup(Map.of("admin-group",List.of(1L),"team",List.of(2L)));
  doc.setGroupPermissions(Map.of("team",Map.of("read",true,"write",false,"execute",false)));
  when(canvases.getCanvasItemDocument(eq(1),any(),eq("socket-service-access"))).thenReturn(doc);
  var rt=mock(CanvasRuntimeService.class);
  var c=new CanvasSocketServiceController(canvases,resources,mock(CanvasMediaController.class),mock(CanvasPdfController.class),mock(CanvasController.class),mock(CanvasBotService.class),mock(CanvasGithubService.class),mock(UserProfileController.class),mock(CanvasTerminalSocket.class),users,json,mock(com.endpoint.frelog.domain.link.LinkPreviewController.class),rt,TOKEN);
  var getReq=json.readTree("{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"api\",\"method\":\"GET\",\"path\":\"/runtime/terminal/account\"}}");
  assertEquals(403,assertThrows(ResponseStatusException.class,()->c.exchange(TOKEN,getReq)).getStatusCode().value());
  doc.setGroupPermissions(Map.of("team",Map.of("read",true,"write",false,"execute",true)));
  when(rt.terminalAccount(1,2L,false,"Member","get",null)).thenReturn(Map.of("exists",false,"isAdmin",false));
  assertEquals(false,((Map<?,?>)c.exchange(TOKEN,getReq)).get("isAdmin"));
  var putReq=json.readTree("{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"api\",\"method\":\"PUT\",\"path\":\"/runtime/terminal/account\",\"body\":{\"username\":\"member1\",\"password\":\"secret12\",\"isAdmin\":true}}}");
  when(rt.terminalAccount(eq(1),eq(2L),eq(false),eq("Member"),eq("upsert"),any())).thenReturn(Map.of("exists",true,"username","member1","isAdmin",false));
  assertEquals("member1",((Map<?,?>)c.exchange(TOKEN,putReq)).get("username"));
 }
 @Test void containerRequestsOverSocketNeedExecuteNotWriteAndReachTheRuntimeController()throws Exception{
  var c=controller(false);var doc=canvases.getCanvasItemDocument(1,null,"socket-service-access");
  var runtime=mock(CanvasRuntimeController.class);c.setRuntimeController(runtime);
  var request=json.readTree("{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"api\",\"method\":\"POST\",\"path\":\"/runtime/containers\",\"body\":{\"operation\":\"start\",\"objectId\":\"box\",\"image\":{\"source\":\"registry\",\"reference\":\"python:3.12\"},\"env\":[\"A=1\"]}}}");
  assertEquals(403,assertThrows(ResponseStatusException.class,()->c.exchange(TOKEN,request)).getStatusCode().value());verifyNoInteractions(runtime);
  doc.setGroupPermissions(Map.of("team",Map.of("read",true,"write",false,"execute",true)));
  when(runtime.containers(eq(1),any(),any())).thenReturn(org.springframework.http.ResponseEntity.ok(Map.of("container","box")));
  assertEquals("box",((Map<?,?>)c.exchange(TOKEN,request)).get("container"));
  var sent=org.mockito.ArgumentCaptor.forClass(CanvasRuntimeController.ContainerRequest.class);verify(runtime).containers(eq(1),sent.capture(),any());
  assertEquals("start",sent.getValue().operation());assertEquals("box",sent.getValue().objectId());assertEquals(List.of("A=1"),sent.getValue().env());assertEquals("python:3.12",sent.getValue().image().get("reference"));
 }

 @Test void vmMetricsOverSocketNeedExecute()throws Exception{
  var c=controller(false);var doc=canvases.getCanvasItemDocument(1,null,"socket-service-access");
  var runtime=mock(CanvasRuntimeController.class);c.setRuntimeController(runtime);
  var request=json.readTree("{\"canvasId\":1,\"userId\":2,\"request\":{\"operation\":\"api\",\"method\":\"POST\",\"path\":\"/runtime/metrics\",\"body\":{\"since\":1700000000000,\"detail\":false}}}");
  assertEquals(403,assertThrows(ResponseStatusException.class,()->c.exchange(TOKEN,request)).getStatusCode().value());verifyNoInteractions(runtime);
  doc.setGroupPermissions(Map.of("team",Map.of("read",true,"write",false,"execute",true)));
  when(runtime.metrics(eq(1),any(),any())).thenReturn(org.springframework.http.ResponseEntity.ok(Map.of("vm","running")));
  assertEquals("running",((Map<?,?>)c.exchange(TOKEN,request)).get("vm"));
  var sent=org.mockito.ArgumentCaptor.forClass(CanvasRuntimeController.MetricsRequest.class);verify(runtime).metrics(eq(1),sent.capture(),any());
  assertEquals(1700000000000L,sent.getValue().since());assertEquals(false,sent.getValue().detail());
 }

 @Test void kubernetesUsesObjectControllerAndPreservesVersion() throws Exception {
  var c=controller(false);
  var doc=canvases.getCanvasItemDocument(1,null,"socket-service-access");
  var runtime=mock(CanvasRuntimeController.class);
  c.setRuntimeController(runtime);
  var request=json.readTree("""
    {"canvasId":1,"userId":2,"request":{"operation":"api","method":"POST","path":"/runtime/kubernetes",
    "body":{"operation":"scale","objectId":"box","version":"9007199254740993","replicas":2}}}
    """);
  assertEquals(403,assertThrows(ResponseStatusException.class,()->c.exchange(TOKEN,request)).getStatusCode().value());
  verifyNoInteractions(runtime);
  doc.setGroupPermissions(Map.of("team",7));
  when(runtime.kubernetes(eq(1),any(),any())).thenReturn(org.springframework.http.ResponseEntity.ok(Map.of("desired",2)));
  assertEquals(2,((Map<?,?>)c.exchange(TOKEN,request)).get("desired"));
  verify(runtime).kubernetes(eq(1),argThat(input -> input.objectId().equals("box")
      && input.version().equals("9007199254740993") && input.replicas()==2),any());
 }
}
