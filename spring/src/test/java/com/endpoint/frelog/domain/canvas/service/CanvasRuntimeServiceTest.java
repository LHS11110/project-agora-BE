package com.endpoint.frelog.domain.canvas.service;

import com.endpoint.frelog.global.exception.CustomException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;

class CanvasRuntimeServiceTest {
    @TempDir Path directory;

    @Test void exchangesBoundedJsonWithLocalManager() throws Exception {
        Path socket = directory.resolve("manager.sock");
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
            CompletableFuture<String> request = CompletableFuture.supplyAsync(() -> {
                try (SocketChannel connection = server.accept()) {
                    ByteBuffer data = ByteBuffer.allocate(8192);
                    connection.read(data);
                    data.flip();
                    String text = StandardCharsets.UTF_8.decode(data).toString();
                    connection.write(StandardCharsets.UTF_8.encode("{\"exitCode\":0,\"output\":\"ok\\n\",\"timedOut\":false,\"truncated\":false}\n"));
                    return text;
                } catch (Exception error) { throw new RuntimeException(error); }
            });
            var result = new CanvasRuntimeService(socket.toString()).execute(42, "python", "print(input())", "first\nsecond\n");
            assertEquals("ok\n", result.get("output"));
            assertTrue(request.get().contains("\"canvasId\":42"));
            assertTrue(request.get().contains("\"stdin\":\"first\\nsecond\\n\""));
        }
    }

    @Test void invalidLanguageAndOversizeInputNeverConnect() {
        var service = new CanvasRuntimeService(directory.resolve("missing").toString());
        assertThrows(CustomException.class, () -> service.execute(1, "ruby", ""));
        var oversize = assertThrows(CustomException.class, () -> service.execute(1, "python", "input()", "한".repeat(22000)));
        assertTrue(oversize.getMessage().contains("64KB"));
        assertThrows(CustomException.class, () -> service.execute(1, "python", "한".repeat(22000)));
        assertThrows(CustomException.class, () -> service.execute(1, "python", "print(1)"));
    }
    @Test void streamingOutputArrivesBeforeExecutionCompletes() throws Exception {
        Path socket = directory.resolve("stream.sock");
        var firstOutput = new java.util.concurrent.CountDownLatch(1);
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
            var request = CompletableFuture.supplyAsync(() -> {
                try (SocketChannel connection = server.accept()) {
                    ByteBuffer data = ByteBuffer.allocate(8192);connection.read(data);data.flip();
                    String body = StandardCharsets.UTF_8.decode(data).toString();
                    connection.write(StandardCharsets.UTF_8.encode("{\"type\":\"output\",\"output\":\"first\\n\"}\n"));
                    assertTrue(firstOutput.await(2, java.util.concurrent.TimeUnit.SECONDS));
                    connection.write(StandardCharsets.UTF_8.encode("{\"exitCode\":0,\"output\":\"first\\nlast\\n\"}\n"));
                    return body;
                } catch (Exception error) { throw new RuntimeException(error); }
            });
            var seen = new java.util.ArrayList<String>();
            var result = new CanvasRuntimeService(socket.toString()).executeStream(42,"python","print(1)",null, frame -> {
                seen.add((String) frame.get("output"));firstOutput.countDown();
            });
            assertEquals(java.util.List.of("first\n"), seen);
            assertEquals("first\nlast\n", result.get("output"));
            assertTrue(request.get().contains("\"stream\":true"));
        }
    }



    @Test void containerRequestsAreBoundedAndGuestErrorsKeepTheirMeaning() throws Exception {
        var offline=new CanvasRuntimeService(directory.resolve("absent").toString());
        var registry=Map.<String,Object>of("source","registry","reference","alpine");
        assertThrows(CustomException.class,()->offline.container(1,"start","../x",registry,"",null,null,null,null));
        assertThrows(CustomException.class,()->offline.container(1,"start","box",null,"",null,null,null,null));
        assertThrows(CustomException.class,()->offline.container(1,"start","box",Map.of("source","registry","reference","alpine","privileged",true),"",null,null,null,null));
        assertThrows(CustomException.class,()->offline.container(1,"exec","box",null," ",null,null,null,null));
        assertThrows(CustomException.class,()->offline.container(1,"logs","box",null,null,null,501,null,null));
        assertThrows(CustomException.class,()->offline.container(1,"start","box",Map.of("source","dockerfile","dockerfile","#".repeat(70000)),"",null,null,null,null));
        assertThrows(CustomException.class,()->offline.container(1,"network_apply",null,null,null,null,null,null,null,null,null,null));
        assertThrows(CustomException.class,()->offline.container(1,"network_apply",null,null,null,null,null,null,null,Map.of("hosts",java.util.List.of()),null,null));
        assertThrows(CustomException.class,()->offline.container(1,"network_apply",null,null,null,null,null,null,null,Map.of("switches",java.util.List.of(Map.of("id","../x"))),null,null));
        assertThrows(CustomException.class,()->offline.container(1,"network_apply",null,null,null,null,null,null,null,Map.of("switches",java.util.List.of(Map.of("id","a"),Map.of("id","a"))),null,null));
        assertThrows(CustomException.class,()->offline.container(1,"network_apply",null,null,null,null,null,null,null,Map.of("switches",java.util.List.of(Map.of("id","a","name","x".repeat(160000)))),null,null));
        assertThrows(CustomException.class,()->offline.container(1,"network_apply",null,null,null,null,null,null,null,Map.of(),-1L,null));
        assertThrows(CustomException.class,()->offline.container(1,"network_status","a b",null,null,null,null,null,null,null,null,null));
        assertThrows(CustomException.class,()->offline.metrics(1,-1L,true));
        assertEquals(Map.of("sw","network-switch","box","container"),CanvasRuntimeService.topologyObjects(Map.of("switches",java.util.List.of(Map.of("id","sw")),"containers",java.util.List.of(Map.of("id","box")))));
        Path socket=directory.resolve("container.sock");
        try (ServerSocketChannel server=ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(socket));
            var replies=new java.util.ArrayDeque<>(java.util.List.of(
                    "{\"container\":\"box\",\"vm\":\"running\"}\n",
                    "{\"error\":\"CONTAINER_REQUEST_INVALID\",\"message\":\"이미지 이름 형식이 올바르지 않습니다.\"}\n",
                    "{\"error\":\"CONTAINER_ENGINE_MISSING\"}\n",
                    "{\"error\":\"CONTAINER_NETWORK_MISSING\"}\n"));
            var requests=CompletableFuture.supplyAsync(()->{
                var seen=new java.util.ArrayList<String>();
                try { while(!replies.isEmpty()) try (SocketChannel connection=server.accept()) {
                    ByteBuffer data=ByteBuffer.allocate(16384);connection.read(data);data.flip();
                    seen.add(StandardCharsets.UTF_8.decode(data).toString());
                    connection.write(StandardCharsets.UTF_8.encode(replies.removeFirst()));
                } } catch (Exception error) { throw new RuntimeException(error); }
                return seen;
            });
            var service=new CanvasRuntimeService(socket.toString());
            assertEquals("box",service.container(9,"start","box",registry,"sleep 5",java.util.List.of("A=1"),null,null,null).get("container"));
            var invalid=assertThrows(CustomException.class,()->service.container(9,"image_prepare","img",registry,null,null,null,null,null));
            assertTrue(invalid.getMessage().contains("이미지 이름"));
            var missing=assertThrows(CustomException.class,()->service.container(9,"status",null,null,null,null,null,java.util.List.of("box"),java.util.List.of("alpine")));
            assertTrue(missing.getMessage().contains("컨테이너 엔진"));
            var network=assertThrows(CustomException.class,()->service.container(9,"network_apply",null,null,null,null,null,null,null,Map.of("switches",java.util.List.of(Map.of("id","sw"))),2L,null));
            assertTrue(network.getMessage().contains("네트워크 기능"));
            String first=requests.get().get(0);
            assertTrue(first.contains("\"action\":\"container\""));assertTrue(first.contains("\"operation\":\"start\""));
            assertTrue(first.contains("\"command\":\"sleep 5\""));assertTrue(first.contains("\"env\":[\"A=1\"]"));
        }
    }

    @Test void terminalRejectsInvalidInputBeforeOpeningSocket() {
        var service=new CanvasRuntimeService(directory.resolve("absent").toString());
        assertThrows(CustomException.class,()->service.terminal(1,7L,"../bad","open","",80,24,0L));
        assertThrows(CustomException.class,()->service.terminal(1,7L,"term","exec","",80,24,0L));
        assertThrows(CustomException.class,()->service.terminal(1,7L,"term","input","한".repeat(3000),80,24,0L));
        assertThrows(CustomException.class,()->service.terminal(1,7L,"term","resize","",0,24,0L));
        assertThrows(CustomException.class,()->service.terminalAccount(1,0L,false,"u","get",null));
        assertThrows(CustomException.class,()->service.terminalAccount(1,7L,false,"u","delete",null));
        assertThrows(CustomException.class,()->service.terminalAccount(1,7L,false,"u","upsert",null));
    }
}
