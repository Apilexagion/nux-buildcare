package cn.meijia.buildcare;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.ToNumberPolicy;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 整改及隐蔽共用授权/事务入口，锁顺序始终为人员安全锁→当前账号→项目→业务→文件。 */
@Component
public class RectificationAccess {
    static final Gson JSON = new GsonBuilder().serializeNulls().setObjectToNumberStrategy(ToNumberPolicy.LONG_OR_DOUBLE).create();
    record Project(String id, String managerId) {}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final Clock clock;
    public RectificationAccess(JdbcTemplate jdbc, TransactionTemplate transactions, Clock clock) { this.jdbc=jdbc; this.transactions=transactions; this.clock=clock; }
    <T> T write(AuthService.AuthContext context, Function<IdentityStore.User,T> action) {
        return write(context,action,false);
    }
    <T> T writeAftersaleReview(AuthService.AuthContext context,Function<IdentityStore.User,T> action){return write(context,action,true);}
    private <T> T write(AuthService.AuthContext context,Function<IdentityStore.User,T> action,boolean reviewerAllowed){
        try { return transactions.execute(status -> {
            jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE", Integer.class);
            return action.apply(actor(context, true,reviewerAllowed));
        }); } catch (DuplicateKeyException duplicate) { throw conflict("BUSINESS_RECORD_CONFLICT","照片或业务记录已被使用，请刷新后重试"); }
    }
    IdentityStore.User actor(AuthService.AuthContext context, boolean lock) {
        return actor(context,lock,false);
    }
    IdentityStore.User actorAftersaleReview(AuthService.AuthContext context,boolean lock){return actor(context,lock,true);}
    private IdentityStore.User actor(AuthService.AuthContext context,boolean lock,boolean reviewerAllowed){
        if (context==null || context.user()==null || context.identity()==null || !context.user().id().equals(context.identity().boundUserId())) throw forbidden();
        List<IdentityStore.User> rows=jdbc.query("SELECT id,display_name,role,status,permission_version FROM p0_users WHERE id=? AND deleted_at IS NULL"+(lock?" FOR UPDATE":""),
            (rs,n)->new IdentityStore.User(rs.getString("id"),rs.getString("display_name"),rs.getString("role"),rs.getString("status"),rs.getLong("permission_version")),context.user().id());
        if(rows.isEmpty() || !"ACTIVE".equals(rows.get(0).status())) throw new ApiException(401,"ACCOUNT_DISABLED","账号已停用，请重新登录");
        IdentityStore.User actor=rows.get(0);
        if(actor.permissionVersion()!=context.identity().permissionVersion()) throw new ApiException(401,"PERMISSIONS_CHANGED","权限已更新，请重新登录");
        if("AFTERSALES_REVIEWER".equals(actor.role())&&!reviewerAllowed) throw forbidden();
        if(jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=? AND provider=? AND tenant_key=? AND external_id=?",Integer.class,actor.id(),context.identity().provider().id(),context.identity().tenant(),context.identity().externalId())!=1) throw new ApiException(401,"IDENTITY_REVOKED","身份已变化，请重新登录");
        return actor;
    }
    Project project(String id, IdentityStore.User actor, boolean lock) {
        identifier(id);
        List<Project> rows=jdbc.query("SELECT id,manager_id FROM projects WHERE id=? AND deleted_at IS NULL"+(lock?" FOR UPDATE":""),(rs,n)->new Project(rs.getString("id"),rs.getString("manager_id")),id);
        if(rows.isEmpty()) throw new ApiException(404,"PROJECT_NOT_FOUND","项目不存在");
        Project project=rows.get(0);
        if(!management(actor) && !project.managerId().equals(actor.id()) && (!Set.of("DESIGNER","WORKER","CUSTOMER").contains(actor.role()) || jdbc.queryForObject("SELECT COUNT(*) FROM project_members WHERE project_id=? AND user_id=?",Integer.class,id,actor.id())==0)) throw forbidden();
        return project;
    }
    void audit(String project,String type,String id,String actor,String action,Object before,Object after,String request) {
        jdbc.update("INSERT INTO business_audit_events(project_id,resource_type,resource_id,actor_id,action,request_id,before_snapshot,after_snapshot) VALUES (?,?,?,?,?,?,?,?)",project,type,id,actor,action,request,before==null?null:JSON.toJson(before),after==null?null:JSON.toJson(after));
    }
    @SuppressWarnings("unchecked")
    Map<String,Object> command(String actor,String operation,String key,Object body,Supplier<Map<String,Object>> action) {
        if(key==null || !key.matches("[A-Za-z0-9_-]{8,100}")) throw invalid("请提供8至100位幂等键，仅允许字母、数字、下划线和短横线");
        String hash=Secrets.hash(JSON.toJson(body));
        List<Map<String,Object>> previous=jdbc.queryForList("SELECT request_hash,response_json FROM business_command_keys WHERE actor_id=? AND operation=? AND idempotency_key=?",actor,operation,key);
        if(!previous.isEmpty()) {
            if(!hash.equals(previous.get(0).get("request_hash"))) throw conflict("IDEMPOTENCY_KEY_REUSED","该幂等键已用于不同内容");
            return JSON.fromJson(previous.get(0).get("response_json").toString(),Map.class);
        }
        Map<String,Object> result=action.get();
        jdbc.update("INSERT INTO business_command_keys(id,actor_id,operation,idempotency_key,request_hash,response_json) VALUES (?,?,?,?,?,?)",UUID.randomUUID().toString(),actor,operation,key,hash,JSON.toJson(result));
        return result;
    }
    Timestamp now(){ return Timestamp.from(clock.instant()); }
    static boolean management(IdentityStore.User actor){ return Set.of("SUPER_ADMIN","ADMIN").contains(actor.role()); }
    static void version(long current, Long expected){ if(expected==null || expected<1) throw invalid("请提供当前记录版本"); if(expected!=current) throw conflict("VERSION_CONFLICT","记录已变化，请刷新后重试"); }
    static void identifier(String id){ if(id==null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) throw invalid("记录标识无效"); }
    static String field(String input,int max,boolean required){
        if(input==null || input.isBlank()){ if(required) throw invalid("必填内容不能为空"); return null; }
        String value=input.strip();
        if(value.codePointCount(0,value.length())>max || value.chars().anyMatch(c->Character.isISOControl(c)&&c!='\n'&&c!='\r'&&c!='\t')) throw invalid("内容过长或含无效字符");
        return value;
    }
    static List<String> files(List<String> ids){ if(ids==null || ids.isEmpty() || ids.size()>20) throw invalid("每次必须选择1至20张照片"); ids.forEach(RectificationAccess::identifier); if(new HashSet<>(ids).size()!=ids.size()) throw invalid("照片不可重复选择"); return List.copyOf(ids); }
    static List<String> fileIds(String json){ return Arrays.asList(JSON.fromJson(json,String[].class)); }
    static void pagination(int page,int size){ if(page<1||page>100000||size<1||size>100) throw invalid("分页范围无效"); }
    static String search(String input){ if(input.length()>100) throw invalid("搜索内容过长"); return "%"+input.strip().replace("!","!!").replace("%","!%").replace("_","!_")+"%"; }
    static ApiException invalid(String message){ return new ApiException(400,"INVALID_REQUEST",message); }
    static ApiException conflict(String code,String message){ return new ApiException(409,code,message); }
    static ApiException forbidden(){ return new ApiException(403,"BUSINESS_OPERATION_FORBIDDEN","当前账号没有该业务操作权限"); }
}
