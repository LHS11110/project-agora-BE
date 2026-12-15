package com.endpoint.frelog.domain.canvas.bot;

import com.endpoint.frelog.domain.canvas.service.CanvasService;
import com.endpoint.frelog.domain.canvas.service.CanvasGroupPermissions;
import com.endpoint.frelog.domain.user.entity.*;
import com.endpoint.frelog.domain.user.repository.UserRepository;
import com.endpoint.frelog.global.exception.*;
import com.endpoint.frelog.global.security.CustomUserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Canvas-scoped service accounts. Existing users supply the broker's authoritative identity. */
@Service
public class CanvasBotService {
    public static final String PROVIDER="agora-bot", PREFIX="agora_bot_";
    private final UserRepository users;
    private final CanvasService canvases;
    private final SecureRandom random=new SecureRandom();
    public CanvasBotService(UserRepository users,CanvasService canvases){this.users=users;this.canvases=canvases;}
    public record Bot(Long user_id,String nickname,Integer tag_number,Integer canvas_id,boolean active) {}
    public record Created(Bot bot,String token) {}
    public record Identity(CustomUserDetails user,int canvasId) {
        public boolean belongsTo(long owner) {
            return user.getUser().getOauthId().startsWith(canvasId + ":" + owner + ":");
        }
    }
    public static final String AGENT="agora-agent", AGENT_PREFIX="agora_agent_";
    public static boolean isBot(User user){return user!=null&&(PROVIDER.equals(user.getOauthProvider())||AGENT.equals(user.getOauthProvider()));}
    public static boolean serviceToken(String token){return token!=null&&(token.startsWith(PREFIX)||token.startsWith(AGENT_PREFIX));}

    public record Agents(List<Bot> accounts,List<String> groups) {}
    public Agents agents(int id,CustomUserDetails caller){
        if(caller==null||isBot(caller.getUser()))throw new CustomException(ErrorCode.ACCESS_DENIED);
        var doc=canvases.getCanvasDocument(id,caller);
        var uid=caller.getUserId();
        if(doc.getPeople()==null||!doc.getPeople().contains(uid))throw new CustomException(ErrorCode.ACCESS_DENIED);
        boolean admin=CanvasGroupPermissions.admin(doc,uid);
        var groups=doc.getInnerGroup().entrySet().stream()
            .filter(e->!"admin-group".equals(e.getKey())&&(admin||e.getValue().contains(uid)))
            .map(Map.Entry::getKey).filter(g->CanvasGroupPermissions.group(doc,g,"read")
                &&(admin||CanvasGroupPermissions.group(doc,g,"agent_create"))).toList();
        var accounts=users.findByOauthProviderAndOauthIdStartingWith(AGENT,admin?id+":":id+":"+uid+":")
            .stream().map(this::view).toList();
        return new Agents(accounts,groups);
    }
    @Transactional public Created createAgent(int id,String name,String group,CustomUserDetails caller){
        var available=agents(id,caller);
        if(group==null||!available.groups().contains(group))throw new CustomException(ErrorCode.ACCESS_DENIED);
        if(users.findByOauthProviderAndOauthIdStartingWith(AGENT,id+":"+caller.getUserId()+":").stream().filter(User::isActive).count()>=50)throw new CustomException(ErrorCode.BAD_REQUEST);
        return issue(id,name,caller,true);
    }
    private User agentTarget(int id,long uid,CustomUserDetails caller){
        if(agents(id,caller).accounts().stream().noneMatch(a->a.user_id()==uid))throw new CustomException(ErrorCode.ACCESS_DENIED);
        var account=target(id,uid);
        if(!AGENT.equals(account.getOauthProvider()))throw new CustomException(ErrorCode.ACCESS_DENIED);
        return account;
    }
    @Transactional public void revokeAgent(int id,long uid,CustomUserDetails caller){
        disable(agentTarget(id,uid,caller));
    }
    @Transactional public Created rotateAgent(int id,long uid,CustomUserDetails caller){
        return renew(agentTarget(id,uid,caller),AGENT_PREFIX,caller);
    }
    private static String hash(String secret){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
    private String secret(){byte[] bytes=new byte[32];random.nextBytes(bytes);return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);}
    private int canvasId(User user){try{return Integer.parseInt(user.getOauthId().split(":")[0]);}catch(RuntimeException e){throw new CustomException(ErrorCode.UNAUTHORIZED);}}
    private Bot view(User user){return new Bot(user.getUserId(),user.getNickname(),user.getTagNumber(),canvasId(user),user.isActive());}
    private void manager(int canvasId,CustomUserDetails caller){
        if(caller==null||isBot(caller.getUser()))throw new CustomException(ErrorCode.ACCESS_DENIED);
        var doc=canvases.getCanvasDocument(canvasId,caller);
        if(!CanvasGroupPermissions.admin(doc,caller.getUserId())&&caller.getUser().getRole()!=Role.ROLE_ADMIN)throw new CustomException(ErrorCode.ACCESS_DENIED);
    }
    @Transactional public Created create(int canvasId,String name,CustomUserDetails caller){
        manager(canvasId,caller);
        if(users.findByOauthProviderAndOauthIdStartingWith(PROVIDER,canvasId+":").size()>=50)throw new CustomException(ErrorCode.BAD_REQUEST,"캔버스당 봇은 50개까지 생성할 수 있습니다.");
        return issue(canvasId,name,caller,false);
    }
    private Created issue(int canvasId,String name,CustomUserDetails caller,boolean agent){
        if(name==null||name.isBlank()||name.trim().length()>80||name.trim().getBytes(StandardCharsets.UTF_8).length>(agent?192:194)||name.codePoints().anyMatch(Character::isISOControl))throw new CustomException(ErrorCode.INVALID_INPUT_VALUE,"계정 이름은 제어 문자 없이 1~80자, UTF-8 접두사 포함 200바이트 이하여야 합니다.");
        String raw=secret(),nickname=(agent?"[AGENT] ":"[BOT] ")+name.trim();
        int tag=users.findMaxTagNumberByNicknameForUpdate(nickname)+1;
        User bot=new User("bot-"+UUID.randomUUID()+"@bots.invalid","bot-sha256:"+hash(raw),nickname,tag,Role.ROLE_USER);
        bot.setOauthProvider(agent?AGENT:PROVIDER);bot.setOauthId(canvasId+":"+caller.getUserId()+":"+UUID.randomUUID());
        users.saveAndFlush(bot);
        return new Created(view(bot),(agent?AGENT_PREFIX:PREFIX)+bot.getUserId()+"."+raw);
    }
    @Transactional(readOnly=true) public List<Bot> list(int canvasId,CustomUserDetails caller){manager(canvasId,caller);return users.findByOauthProviderAndOauthIdStartingWith(PROVIDER,canvasId+":").stream().map(this::view).toList();}
    private User botTarget(int id,long uid){
        User account=target(id,uid);
        if(!PROVIDER.equals(account.getOauthProvider()))throw new CustomException(ErrorCode.ACCESS_DENIED);
        return account;
    }
    private User target(int canvasId,long botId){User user=users.findById(botId).orElseThrow(()->new CustomException(ErrorCode.USER_NOT_FOUND));if(!isBot(user)||canvasId(user)!=canvasId)throw new CustomException(ErrorCode.ACCESS_DENIED);return user;}
    private com.endpoint.frelog.domain.auth.session.BrokerRevocations revocations;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setRevocations(com.endpoint.frelog.domain.auth.session.BrokerRevocations revocations){this.revocations=revocations;}
    // A revoked or rotated bot secret must not keep sockets opened with the old one.
    private void closeSockets(long botId){if(revocations!=null)revocations.user(botId);}
    @Transactional public void revoke(int canvasId,long botId,CustomUserDetails caller){manager(canvasId,caller);disable(botTarget(canvasId,botId));}
    private void disable(User user){long botId=user.getUserId();user.setStatus(UserStatus.SUSPENDED);user.setPasswordHash(null);users.save(user);closeSockets(botId);}
    @Transactional public Created rotate(int canvasId,long botId,CustomUserDetails caller){manager(canvasId,caller);return renew(botTarget(canvasId,botId),PREFIX,caller);}
    private Created renew(User user,String prefix,CustomUserDetails caller){
        if(!new Identity(new CustomUserDetails(user),canvasId(user)).belongsTo(caller.getUserId()))
            throw new CustomException(ErrorCode.ACCESS_DENIED);
        long botId=user.getUserId();if(!user.isActive())throw new CustomException(ErrorCode.BAD_REQUEST,"폐기된 봇은 다시 활성화할 수 없습니다.");String raw=secret();user.setPasswordHash("bot-sha256:"+hash(raw));users.save(user);closeSockets(botId);return new Created(view(user),prefix+botId+"."+raw);}
    @Transactional(readOnly=true) public Identity authenticate(String token){
        try{
            if(token==null||!token.matches("agora_(bot|agent)_[0-9]{1,10}\\.[A-Za-z0-9_-]{43}"))return null;
            boolean agent=token.startsWith(AGENT_PREFIX);
            String[] parts=token.substring((agent?AGENT_PREFIX:PREFIX).length()).split("\\.");User user=users.findById(Long.parseLong(parts[0])).orElse(null);
            if(!isBot(user)||agent!=AGENT.equals(user.getOauthProvider())||!user.isActive()||user.getPasswordHash()==null||!MessageDigest.isEqual(user.getPasswordHash().getBytes(StandardCharsets.UTF_8),("bot-sha256:"+hash(parts[1])).getBytes(StandardCharsets.UTF_8)))return null;
            // Deleting/suspending a creator also disables its delegated account.
            long creator=Long.parseLong(user.getOauthId().split(":")[1]);
            if(!users.findById(creator).map(User::isActive).orElse(false))return null;
            return new Identity(new CustomUserDetails(user),canvasId(user));
        }catch(RuntimeException e){return null;}
    }
    public boolean allowed(Identity bot,String method,String path){
        if(method.equals("GET")&&path.equals("/api/auth/me"))return true;
        String root="/api/canvases/"+bot.canvasId();
        boolean route=(method.equals("GET")&&(path.equals(root)||path.equals(root+"/settings")||path.equals(root+"/preview")||path.equals(root+"/image")||path.equals(root+"/runtime/settings")||path.startsWith(root+"/resources/")))
            ||(method.equals("POST")&&(path.equals(root+"/access")||path.equals(root+"/runtime/terminal/ticket")||path.equals(root+"/runtime/terminal")||path.equals(root+"/runtime/notebook")||path.equals(root+"/runtime/execute")||path.equals(root+"/runtime/build")||path.equals(root+"/runtime/reset")));
        if(!route)return false;
        try{var doc=canvases.getCanvasDocument(bot.canvasId(),bot.user());{
                long creator=Long.parseLong(bot.user().getUser().getOauthId().split(":")[1]);
                if(doc.getPeople()==null||!doc.getPeople().contains(creator))return false;
                boolean assigned=false;
                for(var e:doc.getInnerGroup().entrySet())if(e.getValue().contains(bot.user().getUserId())){
                    if(!CanvasGroupPermissions.admin(doc,creator)&&(!e.getValue().contains(creator)||"admin-group".equals(e.getKey())))return false;
                    assigned|=CanvasGroupPermissions.group(doc,e.getKey(),"read");
                }
                if(!assigned)return false;
            }
            return doc.getPeople()!=null&&doc.getPeople().contains(bot.user().getUserId());}catch(CustomException e){return false;}
    }
}
