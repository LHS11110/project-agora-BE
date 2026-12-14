package com.endpoint.frelog.domain.canvas.bot;
import com.endpoint.frelog.global.security.CustomUserDetails;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import jakarta.servlet.http.HttpServletResponse;

@RestController @RequestMapping("/api/canvases/{canvasId}/agents")
public class CanvasAgentController {
    private final CanvasBotService bots;
    public CanvasAgentController(CanvasBotService bots){this.bots=bots;}
    public record Create(String name,String group){}
    @ModelAttribute public void noCache(HttpServletResponse response){response.setHeader("Cache-Control","no-store");}
    @PostMapping public CanvasBotService.Created create(@PathVariable int canvasId,@RequestBody Create body,@AuthenticationPrincipal CustomUserDetails user){return bots.createAgent(canvasId,body.name(),body.group(),user);}
    @GetMapping public CanvasBotService.Agents list(@PathVariable int canvasId,@AuthenticationPrincipal CustomUserDetails user){return bots.agents(canvasId,user);}
    @DeleteMapping("/{botId}") public void revoke(@PathVariable int canvasId,@PathVariable long botId,@AuthenticationPrincipal CustomUserDetails user){bots.revokeAgent(canvasId,botId,user);}
    @PostMapping("/{botId}/rotate") public CanvasBotService.Created rotate(@PathVariable int canvasId,@PathVariable long botId,@AuthenticationPrincipal CustomUserDetails user){return bots.rotateAgent(canvasId,botId,user);}
}
