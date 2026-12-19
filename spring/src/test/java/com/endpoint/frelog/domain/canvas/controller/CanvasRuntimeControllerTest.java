package com.endpoint.frelog.domain.canvas.controller;

import com.endpoint.frelog.domain.canvas.dto.CanvasDocument;
import com.endpoint.frelog.domain.canvas.service.KubernetesDeployments.Request;
import com.endpoint.frelog.domain.canvas.service.CanvasRuntimeService;
import com.endpoint.frelog.domain.canvas.service.CanvasService;
import com.endpoint.frelog.global.exception.CustomException;
import com.endpoint.frelog.global.security.CustomUserDetails;
import com.endpoint.frelog.domain.canvas.dto.DocumentScope;
import com.endpoint.frelog.domain.canvas.password.PasswordGrantService;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CanvasRuntimeControllerTest {
    private final CanvasService canvases = mock(CanvasService.class);
    private final CanvasRuntimeService runtime = mock(CanvasRuntimeService.class);
    private final PasswordGrantService grants = mock(PasswordGrantService.class);
    private final com.endpoint.frelog.domain.canvas.service.KubernetesDeployments kube = mock(com.endpoint.frelog.domain.canvas.service.KubernetesDeployments.class);
    private final CanvasRuntimeController controller = new CanvasRuntimeController(canvases, runtime, grants, kube);
    private final CustomUserDetails user = mock(CustomUserDetails.class);

    @Test void protectedCanvasRequiresCurrentPasswordGrantBeforeExecution() {
        CanvasDocument doc = mock(CanvasDocument.class);
        when(doc.getVisibility()).thenReturn("public");
        when(doc.getCanvasPasswordHash()).thenReturn("hash");
        when(doc.getPasswordRevision()).thenReturn(4L);
        when(user.getUserId()).thenReturn(7L);
        when(canvases.getCanvasDocument(12, user)).thenReturn(doc);
        var request = new CanvasRuntimeController.ExecuteRequest("python", "print(1)", "grant");
        assertThrows(CustomException.class, () -> controller.execute(12, request, user));
        verifyNoInteractions(runtime);
        when(grants.accepts(DocumentScope.CANVAS, "grant", 7L, 12, 4L)).thenReturn(true);
        when(runtime.execute(12, "python", "print(1)", null, 7L, 0L, null)).thenReturn(Map.of("output", "1\n"));
        assertEquals("1\n", controller.execute(12, request, user).getBody().get("output"));
        when(runtime.execute(12, "python", "input()", "first\nsecond\n", 7L, 0L, null)).thenReturn(Map.of("output", "first\n"));
        var withInput = new CanvasRuntimeController.ExecuteRequest("python", "input()", "grant", "first\nsecond\n");
        assertEquals("first\n", controller.execute(12, withInput, user).getBody().get("output"));
        verify(runtime).execute(12, "python", "input()", "first\nsecond\n", 7L, 0L, null);
    }

    @Test void buildRequiresTheSameAccessAndCurrentPasswordGrant() {
        CanvasDocument doc=mock(CanvasDocument.class);
        when(doc.getVisibility()).thenReturn("public");
        when(doc.getCanvasPasswordHash()).thenReturn("hash");
        when(doc.getPasswordRevision()).thenReturn(4L);
        when(user.getUserId()).thenReturn(7L);
        when(canvases.getCanvasDocument(12,user)).thenReturn(doc);
        var request=new CanvasRuntimeController.ExecuteRequest("cpp","int main(){}","grant");
        assertThrows(CustomException.class,()->controller.build(12,request,user));
        verifyNoInteractions(runtime);
        when(grants.accepts(DocumentScope.CANVAS, "grant",7L,12,4L)).thenReturn(true);
        when(runtime.build(12,"cpp","int main(){}",7L,0L,null)).thenReturn(Map.of("exitCode",0));
        assertEquals(0,controller.build(12,request,user).getBody().get("exitCode"));
        verify(runtime).build(12,"cpp","int main(){}",7L,0L,null);
    }

    @Test void rejectedMembershipNeverReachesRuntime() {
        when(canvases.getCanvasDocument(12, user)).thenThrow(new CustomException(com.endpoint.frelog.global.exception.ErrorCode.CANVAS_NOT_FOUND));
        assertThrows(CustomException.class, () -> controller.execute(12,
                new CanvasRuntimeController.ExecuteRequest("python", "", null), user));
        verifyNoInteractions(runtime);
    }
    @Test void resetUsesTheSameMembershipAndPasswordChecks() {
        CanvasDocument doc = mock(CanvasDocument.class);
        when(doc.getVisibility()).thenReturn("public");
        when(doc.getCanvasPasswordHash()).thenReturn("hash");
        when(doc.getPasswordRevision()).thenReturn(4L);
        when(user.getUserId()).thenReturn(7L);
        when(canvases.getCanvasDocument(12, user)).thenReturn(doc);
        var request = new CanvasRuntimeController.ResetRequest("grant");
        assertThrows(CustomException.class, () -> controller.reset(12, request, user));
        verifyNoInteractions(runtime);
        when(grants.accepts(DocumentScope.CANVAS, "grant", 7L, 12, 4L)).thenReturn(true);
        when(runtime.reset(12)).thenReturn(Map.of("reset", true));
        assertEquals(true, controller.reset(12, request, user).getBody().get("reset"));
    }

    @Test void runtimeSettingsRequireCanvasAccessAndCurrentPasswordGrant() {
        CanvasDocument doc = mock(CanvasDocument.class);
        when(doc.getVisibility()).thenReturn("public");
        when(doc.getCanvasPasswordHash()).thenReturn("hash");
        when(doc.getPasswordRevision()).thenReturn(4L);
        when(user.getUserId()).thenReturn(7L);
        when(canvases.getCanvasDocument(12, user)).thenReturn(doc);
        assertThrows(CustomException.class, () -> controller.settings(12, "grant", user));
        var request = new CanvasRuntimeController.ConfigureRequest("cpp", Map.of("engine", "clang21"), 0L, "grant");
        assertThrows(CustomException.class, () -> controller.configure(12, request, user));
        verifyNoInteractions(runtime);
        when(grants.accepts(DocumentScope.CANVAS, "grant", 7L, 12, 4L)).thenReturn(true);
        when(runtime.settings(12)).thenReturn(Map.of("revision", 0));
        when(runtime.configure(12, "cpp", request.config(), 0L)).thenReturn(Map.of("revision", 1));
        assertEquals(0, controller.settings(12, "grant", user).getBody().get("revision"));
        assertEquals(1, controller.configure(12, request, user).getBody().get("revision"));
    }

    @Test void vmTemplatesUseMembershipAndPasswordChecks() {
        CanvasDocument doc = mock(CanvasDocument.class);
        when(doc.getVisibility()).thenReturn("public");
        when(doc.getCanvasPasswordHash()).thenReturn("hash");
        when(doc.getPasswordRevision()).thenReturn(4L);
        when(user.getUserId()).thenReturn(7L);
        when(canvases.getCanvasDocument(12, user)).thenReturn(doc);
        var request = new CanvasRuntimeController.ResourcesRequest("large", 2L, "grant");
        assertThrows(CustomException.class, () -> controller.resources(12, request, user));
        verifyNoInteractions(runtime);
        when(grants.accepts(DocumentScope.CANVAS, "grant", 7L, 12, 4L)).thenReturn(true);
        when(runtime.resources(12, "large", 2L)).thenReturn(Map.of("resourceTemplate", "large"));
        assertEquals("large", controller.resources(12, request, user).getBody().get("resourceTemplate"));
    }

    @Test void diskGrowthUsesMembershipAndPasswordChecks() {
        CanvasDocument doc = mock(CanvasDocument.class);
        when(doc.getVisibility()).thenReturn("public");
        when(doc.getCanvasPasswordHash()).thenReturn("hash");
        when(doc.getPasswordRevision()).thenReturn(4L);
        when(user.getUserId()).thenReturn(7L);
        when(canvases.getCanvasDocument(12, user)).thenReturn(doc);
        var request = new CanvasRuntimeController.DiskRequest(12, 2L, "grant");
        assertThrows(CustomException.class, () -> controller.disk(12, request, user));
        verifyNoInteractions(runtime);
        when(grants.accepts(DocumentScope.CANVAS, "grant", 7L, 12, 4L)).thenReturn(true);
        when(runtime.disk(12, 12, 2L)).thenReturn(Map.of("diskGiB", 12));
        assertEquals(12, controller.disk(12, request, user).getBody().get("diskGiB"));
    }

    @Test void installingJavaLibrariesRequiresCanvasAccessAndCurrentPasswordGrant() {
        CanvasDocument doc=mock(CanvasDocument.class);
        when(doc.getVisibility()).thenReturn("public");
        when(doc.getCanvasPasswordHash()).thenReturn("hash");when(doc.getPasswordRevision()).thenReturn(4L);
        when(user.getUserId()).thenReturn(7L);when(canvases.getCanvasDocument(12,user)).thenReturn(doc);
        var request=new CanvasRuntimeController.InstallJavaRequest("grant");
        assertThrows(CustomException.class,()->controller.installJavaDependencies(12,request,user));verifyNoInteractions(runtime);
        when(grants.accepts(DocumentScope.CANVAS, "grant",7L,12,4L)).thenReturn(true);
        when(runtime.installJavaDependencies(12)).thenReturn(Map.of("installed",true));
        assertEquals(true,controller.installJavaDependencies(12,request,user).getBody().get("installed"));
    }

    @Test void readOnlyAndExecutionRightsAreCheckedBeforeRuntimeCalls(){
        var doc=new CanvasDocument("Roles",12,1L,null,"default");doc.setPeople(java.util.List.of(1L,7L));doc.setInnerGroup(Map.of("admin-group",java.util.List.of(1L),"default",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("default",Map.of("read",true,"write",false,"execute",false)));
        when(user.getUserId()).thenReturn(7L);when(canvases.getCanvasDocument(12,user)).thenReturn(doc);
        assertThrows(CustomException.class,()->controller.execute(12,new CanvasRuntimeController.ExecuteRequest("python","print(1)",null),user));
        assertThrows(CustomException.class,()->controller.configure(12,new CanvasRuntimeController.ConfigureRequest("python",Map.of(),0L,null),user));verifyNoInteractions(runtime);
        doc.setGroupPermissions(Map.of("default",Map.of("read",true,"write",false,"execute",true)));
        when(runtime.execute(12,"python","print(1)",null,7L,0L,null)).thenReturn(Map.of("output","1"));assertEquals("1",controller.execute(12,new CanvasRuntimeController.ExecuteRequest("python","print(1)",null),user).getBody().get("output"));
        assertThrows(CustomException.class,()->controller.reset(12,new CanvasRuntimeController.ResetRequest(null),user));
    }
    @Test void privateCanvasLegacyPasswordDoesNotBlockInvitedUserRuntime() {
        var doc = new CanvasDocument("Private", 12, 7L, "legacy-hash", "default");
        when(user.getUserId()).thenReturn(7L);
        when(canvases.getCanvasDocument(12, user)).thenReturn(doc);
        when(runtime.execute(12, "python", "print(1)", null, 7L, 0L, null)).thenReturn(Map.of("output", "1"));
        assertEquals("1", controller.execute(12, new CanvasRuntimeController.ExecuteRequest("python", "print(1)", null), user).getBody().get("output"));
        verifyNoInteractions(grants);
    }

    @Test void passwordGrantSurvivesUnrelatedSettingsButNotPasswordChanges() {
        var doc = new CanvasDocument("Public", 12, 7L, "hash", "default");
        doc.setVisibility("public"); doc.setPasswordRevision(4L); doc.setSettingsRevision(99L);
        when(user.getUserId()).thenReturn(7L);
        when(canvases.getCanvasDocument(12, user)).thenReturn(doc);
        when(grants.accepts(DocumentScope.CANVAS, "grant", 7L, 12, 4L)).thenReturn(true);
        when(runtime.execute(12, "python", "print(1)", null, 7L, 99L, null)).thenReturn(Map.of("output", "1"));
        var request = new CanvasRuntimeController.ExecuteRequest("python", "print(1)", "grant");
        assertEquals("1", controller.execute(12, request, user).getBody().get("output"));
        doc.setSettingsRevision(100L);
        // The runtime receives the current settings revision; the grant still applies.
        when(runtime.execute(12, "python", "print(1)", null, 7L, 100L, null)).thenReturn(Map.of("output", "1"));
        assertEquals("1", controller.execute(12, request, user).getBody().get("output"));
        doc.setPasswordRevision(5L);
        assertThrows(CustomException.class, () -> controller.execute(12, request, user));
    }

    @Test void outputFramesAreFlushedInOrderAndPermissionCheckedBeforeStreaming() throws Exception {
        var doc = new CanvasDocument("Private",12,7L,null,"default");
        when(user.getUserId()).thenReturn(7L);when(canvases.getCanvasDocument(12,user)).thenReturn(doc);
        when(runtime.executeStream(eq(12),eq("python"),eq("print(1)"),isNull(),eq(7L),eq(0L),isNull(),any())).thenAnswer(invocation -> {
            java.util.function.Consumer<Map<String,Object>> consumer = invocation.getArgument(7);
            consumer.accept(Map.of("type","output","output","first\n"));
            consumer.accept(Map.of("type","output","output","last\n"));
            return Map.of("exitCode",0,"output","first\nlast\n");
        });
        var response = controller.executeStream(12,new CanvasRuntimeController.ExecuteRequest("python","print(1)",null),user,new org.springframework.mock.web.MockHttpServletResponse());
        assertEquals("no",response.getHeaders().getFirst("X-Accel-Buffering"));
        var bytes = new java.io.ByteArrayOutputStream();response.getBody().writeTo(bytes);
        var lines = bytes.toString(java.nio.charset.StandardCharsets.UTF_8).lines().toList();
        assertEquals(3,lines.size());assertTrue(lines.get(0).contains("first"));assertTrue(lines.get(1).contains("last"));assertTrue(lines.get(2).contains("result"));
        doc.setAdminUserId(1L);doc.setInnerGroup(Map.of("default",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("default",Map.of("read",true,"write",false,"execute",false)));
        assertThrows(CustomException.class,()->controller.executeStream(12,new CanvasRuntimeController.ExecuteRequest("python","print(1)",null),user,new org.springframework.mock.web.MockHttpServletResponse()));
    }


    @Test void terminalBindsOwnerAndRequiresObjectGroupExecution() {
        var doc=new CanvasDocument();doc.setCanvasId(12);doc.setAdminUserId(99L);
        doc.setInnerGroup(Map.of("readers",java.util.List.of(7L),"other",java.util.List.of(8L)));
        doc.setGroupPermissions(Map.of("readers",Map.of("read",true,"execute",true,"write",false),"other",Map.of("read",true,"execute",true,"write",true)));
        doc.setItems(Map.of("terminal-1",Map.of("kind","shape","runtimeRole","terminal","permission",java.util.List.of("readers"))));
        when(user.getUserId()).thenReturn(7L);when(user.getNickname()).thenReturn("Reader");when(canvases.getCanvasItemDocument(eq(12),eq(user),anyString())).thenReturn(doc);
        var request=new CanvasRuntimeController.TerminalRequest("terminal-1","open","",80,24,0L,null);
        when(runtime.terminal(12,7L,"terminal-1","open","",80,24,0L,false,"Reader",null)).thenReturn(Map.of("offset",0));
        assertEquals(0,controller.terminal(12,request,user).getBody().get("offset"));
        verify(runtime).terminal(12,7L,"terminal-1","open","",80,24,0L,false,"Reader",null);
        clearInvocations(runtime);
        doc.setItems(Map.of("terminal-1",Map.of("kind","shape","runtimeRole","terminal","permission",java.util.List.of("other"))));
        assertThrows(CustomException.class,()->controller.terminal(12,request,user));verifyNoInteractions(runtime);
        doc.setItems(Map.of());assertThrows(CustomException.class,()->controller.terminal(12,request,user));
    }

    @Test void managementTerminalAndAccountEndpointsDeriveAdminStrictlyFromDocument() {
        var doc=new CanvasDocument("Roles",12,1L,null,"default");
        doc.setPeople(java.util.List.of(1L,7L));
        doc.setInnerGroup(Map.of("admin-group",java.util.List.of(1L),"default",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("default",Map.of("read",true,"write",false,"execute",true)));
        when(user.getUserId()).thenReturn(7L);when(user.getNickname()).thenReturn("Member");
        when(canvases.getCanvasDocument(12,user)).thenReturn(doc);
        assertDoesNotThrow(() -> controller.authorizeTerminal(12,"mgmt-terminal-vm-1",null,user));
        when(runtime.terminalAccount(12,7L,false,"Member","get",null)).thenReturn(Map.of("exists",false,"isAdmin",false));
        assertEquals(false,controller.terminalAccount(12,null,user).getBody().get("isAdmin"));
        var req=new CanvasRuntimeController.TerminalAccountRequest("member1","secret123","Member","/bin/bash","workspace","username",null);
        when(runtime.terminalAccount(eq(12),eq(7L),eq(false),eq("Member"),eq("upsert"),any())).thenReturn(Map.of("exists",true,"isAdmin",false));
        assertEquals(true,controller.upsertTerminalAccount(12,req,user).getBody().get("exists"));
        doc.setGroupPermissions(Map.of("default",Map.of("read",true,"write",false,"execute",false)));
        assertThrows(CustomException.class,()->controller.authorizeTerminal(12,"mgmt-terminal-vm-1",null,user));
        assertThrows(CustomException.class,()->controller.terminalAccount(12,null,user));
    }
    @Test void managementTerminalNeedsOnlyCanvasExecutePermission() {
        var doc=new CanvasDocument("Roles",12,1L,null,"default");
        doc.setPeople(java.util.List.of(1L,7L));
        doc.setInnerGroup(Map.of("admin-group",java.util.List.of(1L),"default",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("default",Map.of("read",true,"write",false,"execute",true)));
        when(user.getUserId()).thenReturn(7L);when(canvases.getCanvasDocument(12,user)).thenReturn(doc);
        assertDoesNotThrow(()->controller.authorizeTerminal(12,"mgmt-terminal-vm-2",null,user));
        verify(canvases,never()).getCanvasItemDocument(any(),any(),anyString());
        // Any other missing object is still refused.
        var empty=new CanvasDocument("Roles",12,1L,null,"default");empty.setItems(Map.of());
        empty.setInnerGroup(doc.getInnerGroup());empty.setPeople(doc.getPeople());empty.setGroupPermissions(doc.getGroupPermissions());
        when(canvases.getCanvasItemDocument(eq(12),eq(user),anyString())).thenReturn(empty);
        assertThrows(CustomException.class,()->controller.authorizeTerminal(12,"terminal-vm-2",null,user));
        assertThrows(CustomException.class,()->controller.authorizeTerminal(12,"mgmt-terminal-",null,user));
        doc.setGroupPermissions(Map.of("default",Map.of("read",true,"write",false,"execute",false)));
        assertThrows(CustomException.class,()->controller.authorizeTerminal(12,"mgmt-terminal-vm-2",null,user));
    }
    @Test void terminalRejectsRevokedExecutionAndPasswordGrant() {
        var doc=new CanvasDocument();doc.setAdminUserId(99L);doc.setVisibility("public");doc.setCanvasPasswordHash("hash");
        doc.setInnerGroup(Map.of("default",java.util.List.of(7L)));doc.setInitGroup("default");
        doc.setGroupPermissions(Map.of("default",Map.of("read",true,"write",true,"execute",false)));
        when(user.getUserId()).thenReturn(7L);when(canvases.getCanvasItemDocument(eq(12),eq(user),anyString())).thenReturn(doc);
        var request=new CanvasRuntimeController.TerminalRequest("term","input","pwd\n",80,24,0L,null);
        assertThrows(CustomException.class,()->controller.terminal(12,request,user));
        doc.setGroupPermissions(Map.of("default",Map.of("read",true,"write",true,"execute",true)));
        assertThrows(CustomException.class,()->controller.terminal(12,request,user));verifyNoInteractions(runtime);
    }
    @Test void notebookRequiresObjectExecutionAndRechecksRevocationBeforeReturningOutput() {
        var doc=new CanvasDocument();doc.setCanvasId(12);doc.setAdminUserId(99L);
        doc.setInnerGroup(Map.of("readers",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("readers",Map.of("read",true,"execute",true,"write",false)));
        doc.setItems(Map.of("nb",Map.of("kind","shape","runtimeRole","notebook","permission",java.util.List.of("readers"))));
        when(user.getUserId()).thenReturn(7L);when(canvases.getCanvasItemDocument(12,user,"nb")).thenReturn(doc);
        var request=new CanvasRuntimeController.NotebookRequest("nb","execute","1+1",null);
        when(runtime.notebook(12,"nb","execute","1+1",7L,0L)).thenReturn(Map.of("exitCode",0));
        assertEquals(0,controller.notebook(12,request,user).getBody().get("exitCode"));
        when(runtime.notebook(12,"nb","execute","1+1",7L,0L)).thenAnswer(invocation->{doc.setGroupPermissions(Map.of("readers",Map.of("read",true,"execute",false,"write",false)));return Map.of("exitCode",0);});
        assertThrows(CustomException.class,()->controller.notebook(12,request,user));
        clearInvocations(runtime);assertThrows(CustomException.class,()->controller.notebook(12,request,user));verifyNoInteractions(runtime);
        doc.setGroupPermissions(Map.of("readers",Map.of("read",true,"execute",true,"write",false)));
        when(canvases.getCanvasDocument(12,user)).thenReturn(doc);
        assertThrows(CustomException.class,()->controller.notebook(12,new CanvasRuntimeController.NotebookRequest("nb","prepare","",null),user));verifyNoInteractions(runtime);
    }

    @Test void aFrameThatBuildsPreparesItsImage() {
        var doc=new CanvasDocument();doc.setCanvasId(12);doc.setAdminUserId(99L);
        doc.setInnerGroup(Map.of("readers",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("readers",Map.of("read",true,"execute",true,"write",false)));
        var group=java.util.List.of("readers");
        doc.setItems(Map.of("build",Map.of("kind","frame","frameRoles",java.util.List.of("objects","build"),"permission",group),
                "slide",Map.of("kind","frame","permission",group),
                "posing",Map.of("kind","shape","frameRoles",java.util.List.of("build"),"permission",group)));
        when(user.getUserId()).thenReturn(7L);when(canvases.getCanvasItemDocument(eq(12),eq(user),anyString())).thenReturn(doc);
        var image=Map.<String,Object>of("source","dockerfile","dockerfile","FROM debian\n","files",Map.of("app/a.py","1"),"owner","build");
        when(runtime.container(12,"image_prepare","build",image,null,null,null,null,null,null,null,null)).thenReturn(Map.of("job","queued"));
        assertEquals("queued",controller.containers(12,imageRequest("image_prepare","build",image),user).getBody().get("job"));
        for(String id:java.util.List.of("slide","posing","absent"))assertThrows(CustomException.class,()->controller.containers(12,imageRequest("image_prepare",id,image),user));
        assertThrows(CustomException.class,()->controller.containers(12,imageRequest("start","build",image),user));
        assertThrows(CustomException.class,()->controller.containers(12,imageRequest("image_remove","build",image),user));
        doc.setGroupPermissions(Map.of("readers",Map.of("read",true,"execute",false,"write",true)));
        assertThrows(CustomException.class,()->controller.containers(12,imageRequest("image_prepare","build",image),user));
        verify(runtime,times(1)).container(any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any());
    }

    private static CanvasRuntimeController.ContainerRequest imageRequest(String operation,String id,Map<String,Object> image) {
        return new CanvasRuntimeController.ContainerRequest(operation,id,image,null,null,null,null,null,null);
    }

    @Test void containerObjectsRequireObjectExecutionAndWriteToDiscard() {
        var doc=new CanvasDocument();doc.setCanvasId(12);doc.setAdminUserId(99L);
        doc.setInnerGroup(Map.of("readers",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("readers",Map.of("read",true,"execute",true,"write",false)));
        doc.setItems(Map.of("box",Map.of("kind","shape","runtimeRole","container","permission",java.util.List.of("readers")),
                "img",Map.of("kind","shape","runtimeRole","container-image","permission",java.util.List.of("readers"))));
        when(user.getUserId()).thenReturn(7L);when(canvases.getCanvasItemDocument(eq(12),eq(user),anyString())).thenReturn(doc);
        when(canvases.getCanvasDocument(12,user)).thenReturn(doc);
        var image=Map.<String,Object>of("source","registry","reference","python:3.12");
        var start=new CanvasRuntimeController.ContainerRequest("start","box",image,"",java.util.List.of(),null,null,null,null);
        when(runtime.container(12,"start","box",image,"",java.util.List.of(),null,null,null,null,null,null)).thenReturn(Map.of("container","box"));
        assertEquals("box",controller.containers(12,start,user).getBody().get("container"));
        // An image object is not a container, and the reverse.
        assertThrows(CustomException.class,()->controller.containers(12,new CanvasRuntimeController.ContainerRequest("start","img",image,"",null,null,null,null,null),user));
        assertThrows(CustomException.class,()->controller.containers(12,new CanvasRuntimeController.ContainerRequest("image_prepare","box",image,null,null,null,null,null,null),user));
        // Without write, members may run but not discard containers or images.
        assertThrows(CustomException.class,()->controller.containers(12,new CanvasRuntimeController.ContainerRequest("remove","box",null,null,null,null,null,null,null),user));
        assertThrows(CustomException.class,()->controller.containers(12,new CanvasRuntimeController.ContainerRequest("image_remove","img",image,null,null,null,null,null,null),user));
        assertThrows(CustomException.class,()->controller.containers(12,new CanvasRuntimeController.ContainerRequest("privileged","box",null,null,null,null,null,null,null),user));
        verify(runtime,times(1)).container(any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any());
        // Only containers the canvas no longer has are stopped, whatever the client says.
        var prune=new CanvasRuntimeController.ContainerRequest("prune",null,null,null,null,null,java.util.List.of("box","gone"),null,null);
        when(canvases.getCanvasItemsDocument(12,user,java.util.List.of("box","gone"))).thenReturn(doc);
        when(runtime.container(12,"prune",null,null,null,null,null,java.util.List.of("gone"),null,null,null,null)).thenReturn(Map.of("stopped",java.util.List.of("gone")));
        assertNotNull(controller.containers(12,prune,user).getBody().get("stopped"));
        doc.setGroupPermissions(Map.of("readers",Map.of("read",true,"execute",false,"write",true)));
        clearInvocations(runtime);
        assertThrows(CustomException.class,()->controller.containers(12,prune,user));
        assertThrows(CustomException.class,()->controller.containers(12,start,user));
        assertThrows(CustomException.class,()->controller.containers(12,new CanvasRuntimeController.ContainerRequest("status",null,null,null,null,null,java.util.List.of("box"),null,null),user));
        verifyNoInteractions(runtime);
    }


    @Test void networkTopologiesNameOnlyObjectsTheMemberCanExecuteWithTheirRoles() {
        var doc=new CanvasDocument();doc.setCanvasId(12);doc.setAdminUserId(99L);
        doc.setInnerGroup(Map.of("runners",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("runners",Map.of("read",true,"execute",true,"write",false),"others",Map.of("read",true,"execute",true)));
        var items=new java.util.HashMap<String,Object>();
        items.put("sw",Map.of("kind","shape","runtimeRole","network-switch","permission",java.util.List.of("runners")));
        items.put("lb",Map.of("kind","shape","runtimeRole","network-lb","permission",java.util.List.of("runners")));
        items.put("box",Map.of("kind","shape","runtimeRole","container","permission",java.util.List.of("runners")));
        items.put("theirs",Map.of("kind","shape","runtimeRole","network-router","permission",java.util.List.of("others")));
        doc.setItems(items);
        when(user.getUserId()).thenReturn(7L);when(canvases.getCanvasItemDocument(eq(12),eq(user),anyString())).thenReturn(doc);
        // An open canvas is read without its items unless they are named.
        var metadata=new CanvasDocument();metadata.setCanvasId(12);metadata.setAdminUserId(99L);metadata.setInnerGroup(doc.getInnerGroup());metadata.setGroupPermissions(doc.getGroupPermissions());
        lenient().when(canvases.getCanvasDocument(12,user)).thenReturn(metadata);when(canvases.getCanvasItemsDocument(eq(12),eq(user),any())).thenReturn(doc);
        Map<String,Object> topology=Map.of("switches",java.util.List.of(Map.of("id","sw")),"balancers",java.util.List.of(Map.of("id","lb")),
                "containers",java.util.List.of(Map.of("id","box")),"links",java.util.List.of(Map.of("node","box","switch","sw")));
        var apply=new CanvasRuntimeController.ContainerRequest("network_apply",null,null,null,null,null,null,null,null,topology,5L,null);
        when(runtime.container(eq(12),eq("network_apply"),any(),any(),any(),any(),any(),any(),any(),eq(topology),eq(5L),any())).thenReturn(Map.of("applied",true));
        assertEquals(true,controller.containers(12,apply,user).getBody().get("applied"));
        // A role that does not match the object, or an object of a group without execute for this member, is refused.
        Map<String,Object> wrongRole=Map.of("routers",java.util.List.of(Map.of("id","sw")));
        Map<String,Object> notMine=Map.of("routers",java.util.List.of(Map.of("id","theirs")));
        for (var refused : java.util.List.of(wrongRole,notMine))
            assertThrows(CustomException.class,()->controller.containers(12,new CanvasRuntimeController.ContainerRequest("network_apply",null,null,null,null,null,null,null,null,refused,null,null),user));
        var image=Map.<String,Object>of("source","registry","reference","alpine");
        assertThrows(CustomException.class,()->controller.containers(12,new CanvasRuntimeController.ContainerRequest("start","box",image,"",null,null,null,null,null,notMine,null,null),user));
        // Live details only for network objects and containers.
        when(runtime.container(eq(12),eq("network_status"),eq("lb"),any(),any(),any(),any(),any(),any(),any(),any(),any())).thenReturn(Map.of("present",true));
        assertEquals(true,controller.containers(12,new CanvasRuntimeController.ContainerRequest("network_status","lb",null,null,null,null,null,null,null),user).getBody().get("present"));
        items.put("note",Map.of("kind","note","permission",java.util.List.of("runners")));
        assertThrows(CustomException.class,()->controller.containers(12,new CanvasRuntimeController.ContainerRequest("network_status","note",null,null,null,null,null,null,null),user));
        verify(runtime,times(2)).container(any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any(),any());
    }

    @Test void vmMetricsNeedExecuteOnTheCanvas() {
        var doc=new CanvasDocument();doc.setCanvasId(12);doc.setAdminUserId(99L);
        doc.setInnerGroup(Map.of("runners",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("runners",Map.of("read",true,"execute",true,"write",false)));
        doc.setItems(Map.of());
        when(user.getUserId()).thenReturn(7L);when(canvases.getCanvasDocument(12,user)).thenReturn(doc);
        when(runtime.metrics(12,5L,false)).thenReturn(Map.of("vm","stopped"));
        assertEquals("stopped",controller.metrics(12,new CanvasRuntimeController.MetricsRequest(5L,false,null),user).getBody().get("vm"));
        doc.setGroupPermissions(Map.of("runners",Map.of("read",true,"execute",false,"write",true)));
        clearInvocations(runtime);
        assertThrows(CustomException.class,()->controller.metrics(12,new CanvasRuntimeController.MetricsRequest(null,true,null),user));
        verifyNoInteractions(runtime);
    }

    @Test void paasChecksWriteAndExecuteOnTheSameObjectGroup() {
        var doc=new CanvasDocument();
        doc.setVisibility("public"); doc.setInitGroup("public");
        doc.setInnerGroup(Map.of("public",java.util.List.of(),"run",java.util.List.of(7L),"edit",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("public",7,"run",5,"edit",3));
        when(user.getUserId()).thenReturn(7L);
        when(canvases.getCanvasItemDocument(12,user,"box")).thenReturn(doc);
        var read = new CanvasRuntimeController.ContainerRequest("paas_status","box",null,null,null,null,null,null,null);
        var change = new CanvasRuntimeController.ContainerRequest("paas_restart","box",null,null,null,null,null,null,null);
        doc.setItems(Map.of("box",Map.of("kind","shape","runtimeRole","paas-app","permission","public")));
        assertThrows(CustomException.class,()->controller.containers(12,read,user));
        doc.setItems(Map.of("box",Map.of("kind","shape","runtimeRole","paas-app","permission","run")));
        controller.containers(12,read,user);
        assertThrows(CustomException.class,()->controller.containers(12,change,user));
        doc.setGroupPermissions(Map.of("run",7));
        controller.containers(12,change,user);

        doc.setItems(Map.of("box",Map.of("kind","shape","runtimeRole","paas-app","permission","run","locked",true)));
        assertThrows(CustomException.class,()->controller.containers(12,change,user));
    }

    @Test void kubernetesChecksWriteAndExecuteOnTheSameObjectGroup() {
        var doc=new CanvasDocument();
        doc.setVisibility("public"); doc.setInitGroup("public");
        doc.setInnerGroup(Map.of("public",java.util.List.of(),"run",java.util.List.of(7L),"edit",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("public",7,"run",5,"edit",3));
        when(user.getUserId()).thenReturn(7L);
        when(canvases.getCanvasItemDocument(12,user,"box")).thenReturn(doc);
        var read = new Request("box","status",null,null,null,null,null,null);
        var change = new Request("box","scale","21",2,null,null,null,null);
        doc.setItems(Map.of("box",Map.of("kind","shape","runtimeRole","container","permission","public")));
        assertThrows(CustomException.class,()->controller.kubernetes(12,read,user));
        doc.setItems(Map.of("box",Map.of("kind","shape","runtimeRole","container","permission","run")));
        controller.kubernetes(12,read,user);
        assertThrows(CustomException.class,()->controller.kubernetes(12,change,user));
        doc.setGroupPermissions(Map.of("run",7));
        controller.kubernetes(12,change,user);
        verify(kube).execute(12,"container",change);
        doc.setItems(Map.of("box",Map.of("kind","shape","runtimeRole","container","permission","run","locked",true)));
        assertThrows(CustomException.class,()->controller.kubernetes(12,change,user));
    }

    @Test void kubernetesServiceNeedsAccessToItsTargetAndOverviewListsOnlyRunnableObjects() {
        var doc=new CanvasDocument();
        doc.setVisibility("public"); doc.setInitGroup("public");
        doc.setInnerGroup(Map.of("public",java.util.List.of(),"run",java.util.List.of(7L)));
        doc.setGroupPermissions(Map.of("public",1,"run",7));
        when(user.getUserId()).thenReturn(7L);
        when(canvases.getCanvasItemDocument(eq(12),eq(user),any())).thenReturn(doc);
        when(canvases.getCanvasItemsDocument(eq(12),eq(user),any())).thenReturn(doc);
        doc.setItems(Map.of(
            "svc",Map.of("kind","shape","runtimeRole","kube-service","permission","run"),
            "web",Map.of("kind","shape","runtimeRole","kube-deployment","permission","run"),
            "secret",Map.of("kind","shape","runtimeRole","kube-deployment","permission","public"),
            "lan",Map.of("kind","shape","runtimeRole","network-switch","permission","run")));
        java.util.function.Function<String,Request> apply=target->new Request("svc","apply","",null,null,null,null,null,"web",80,8080,target,null,null,null,null);
        for(String denied:java.util.Arrays.asList("secret","lan","svc","gone",null))
            assertThrows(CustomException.class,()->controller.kubernetes(12,apply.apply(denied),user));
        verifyNoInteractions(kube);
        controller.kubernetes(12,apply.apply("web"),user);
        verify(kube).execute(12,"kube-service",apply.apply("web"));
        var ids=java.util.List.of("svc","web","secret","lan","gone");
        controller.kubernetes(12,new Request(null,"overview",null,null,null,null,null,null,null,null,null,null,null,null,null,ids),user);
        verify(kube).overview(12,Map.of("svc","kube-service","web","kube-deployment"));
        // Only what the canvas itself no longer has is stopped.
        controller.kubernetes(12,new Request(null,"prune",null,null,null,null,null,null,null,null,null,null,null,null,null,ids),user);
        verify(kube).prune(12,java.util.List.of("gone"));
    }
}
