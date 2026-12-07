package cn.meijia.buildcare;

import java.sql.Timestamp;
import java.time.Clock;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 超管人工补发：只授权明确 FAILED 的下一次尝试；不直接调用网关。 */
@Service
final class NotificationAdminService {
    record Summary(String id,String eventId,String status,int attempts,int maxAttempts,Timestamp nextAttemptAt,String lastErrorCode,Timestamp createdAt,Timestamp updatedAt) {}
    record Attempt(int attemptNumber,String stage,String errorCode,boolean platformMessageIdPresent,Timestamp createdAt) {}
    record Page<T>(List<T> items,long total,int page,int pageSize) {}
    private final JdbcTemplate jdbc; private final TransactionTemplate tx; private final RectificationAccess access; private final NotificationPolicy policy; private final NotificationSettings settings; private final Clock clock;
    NotificationAdminService(JdbcTemplate jdbc,TransactionTemplate tx,RectificationAccess access,NotificationPolicy policy,NotificationSettings settings,Clock clock){this.jdbc=jdbc;this.tx=tx;this.access=access;this.policy=policy;this.settings=settings;this.clock=clock;}

    Page<Summary> list(AuthService.AuthContext context,String status,int page,int pageSize){
        requireSuper(context); RectificationAccess.pagination(page,pageSize);
        if(status!=null&&!Set.of("PENDING","SENDING","SENT","FAILED","BLOCKED","UNKNOWN","CANCELED").contains(status))throw RectificationAccess.invalid("通知状态无效");
        String where=status==null?"":" WHERE status=?";List<Object> args=new ArrayList<>();if(status!=null)args.add(status);
        long total=jdbc.queryForObject("SELECT COUNT(*) FROM notification_outbox"+where,Long.class,args.toArray());List<Object> itemArgs=new ArrayList<>();itemArgs.add(settings.maxAttempts());itemArgs.addAll(args);itemArgs.add(pageSize);itemArgs.add((page-1)*pageSize);
        List<Summary> items=jdbc.query("SELECT id,event_id,status,attempts,? max_attempts,next_attempt_at,last_error_code,created_at,updated_at FROM notification_outbox"+where+" ORDER BY updated_at DESC,id LIMIT ? OFFSET ?",(rs,n)->new Summary(rs.getString("id"),rs.getString("event_id"),rs.getString("status"),rs.getInt("attempts"),rs.getInt("max_attempts"),rs.getTimestamp("next_attempt_at"),rs.getString("last_error_code"),rs.getTimestamp("created_at"),rs.getTimestamp("updated_at")),itemArgs.toArray());
        return new Page<>(items,total,page,pageSize);
    }
    List<Attempt> attempts(AuthService.AuthContext context,String id){
        requireSuper(context);RectificationAccess.identifier(id);
        if(jdbc.query("SELECT id FROM notification_outbox WHERE id=?",(rs,n)->rs.getString(1),id).isEmpty())throw new ApiException(404,"NOTIFICATION_NOT_FOUND","通知记录不存在");
        return jdbc.query("SELECT attempt_number,stage,error_code,platform_message_id,created_at FROM notification_attempt_events WHERE outbox_id=? ORDER BY id",(rs,n)->new Attempt(rs.getInt("attempt_number"),rs.getString("stage"),rs.getString("error_code"),rs.getString("platform_message_id")!=null,rs.getTimestamp("created_at")),id);
    }
    Map<String,Object> retry(AuthService.AuthContext context,String id,int expectedAttempts,boolean confirm,String reason,String key){
        requireSuper(context);RectificationAccess.identifier(id);String clean=RectificationAccess.field(reason,200,true);if(!Boolean.TRUE.equals(confirm))throw RectificationAccess.invalid("必须确认人工补发");
        if(expectedAttempts<0)throw RectificationAccess.invalid("attempts版本无效");
        return tx.execute(transaction->{jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE",Integer.class);IdentityStore.User actor=access.actor(context,true);if(!"SUPER_ADMIN".equals(actor.role()))throw RectificationAccess.forbidden();return access.command(actor.id(),"NOTIFICATION_MANUAL_RETRY:"+id,key,Map.of("id",id,"expectedAttempts",expectedAttempts,"confirm",confirm,"reason",clean),()->retryLocked(context,id,expectedAttempts,clean));});
    }
    private Map<String,Object> retryLocked(AuthService.AuthContext context,String id,int expected,String reason){
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT * FROM notification_outbox WHERE id=? FOR UPDATE",id);
        if(rows.isEmpty())throw new ApiException(404,"NOTIFICATION_NOT_FOUND","通知记录不存在");
        Map<String,Object> row=rows.get(0);String status=(String)row.get("status");int attempts=((Number)row.get("attempts")).intValue();
        if(!"FAILED".equals(status))throw RectificationAccess.conflict("NOTIFICATION_RETRY_NOT_FAILED","只有明确FAILED通知允许人工补发");
        if(expected!=attempts)throw RectificationAccess.conflict("NOTIFICATION_ATTEMPTS_CHANGED","通知尝试次数已变化，请刷新后重试");
        int next=attempts+1; if(next<1)throw RectificationAccess.invalid("尝试次数无效");
        NotificationDispatcher.Claim claim=claimFor(row,next);
        NotificationPolicy.Decision decision=policy.authorize(claim);
        if(!decision.allowed())throw RectificationAccess.conflict("NOTIFICATION_AUTHORIZATION_CHANGED","原收件人权限或业务快照已失效，拒绝补发");
        jdbc.update("INSERT INTO notification_manual_retries(id,outbox_id,next_attempt_number,actor_id,reason) VALUES (?,?,?,?,?)",UUID.randomUUID().toString(),id,next,context.user().id(),reason);
        if(jdbc.update("UPDATE notification_outbox SET status='PENDING',next_attempt_at=?,last_error_code=NULL,updated_at=? WHERE id=? AND status='FAILED' AND attempts=?",Timestamp.from(clock.instant()),Timestamp.from(clock.instant()),id,attempts)!=1)throw RectificationAccess.conflict("NOTIFICATION_ATTEMPTS_CHANGED","通知状态已变化，请刷新后重试");
        String projectId=jdbc.queryForObject("SELECT project_id FROM business_events WHERE id=?",String.class,row.get("event_id"));
        access.audit(projectId,"NOTIFICATION",id,context.user().id(),"MANUAL_RETRY",Map.of("status","FAILED","attempts",attempts),Map.of("status","PENDING","nextAttemptNumber",next),null);
        return Map.of("id",id,"status","QUEUED","attempts",attempts,"nextAttemptNumber",next,"deliveryEnabled",settings.enabled());
    }
    private static NotificationDispatcher.Claim claimFor(Map<String,Object> row,int attempt){return new NotificationDispatcher.Claim(text(row,"id"),text(row,"event_id"),text(row,"recipient_user_id"),text(row,"notification_kind"),attempt,"manual-validation",number(row,"recipient_permission_version"),text(row,"recipient_identity_id"),text(row,"recipient_identity_hash"),number(row,"resource_version"),text(row,"resource_submission_id"));}
    private static String text(Map<String,Object> row,String k){return row.get(k)==null?null:row.get(k).toString();}
    private static Long number(Map<String,Object> row,String k){return row.get(k)==null?null:((Number)row.get(k)).longValue();}
    private static void requireSuper(AuthService.AuthContext context){if(context==null||context.user()==null||!"SUPER_ADMIN".equals(context.user().role())||context.identity()==null||context.identity().boundUserId()==null||!context.user().id().equals(context.identity().boundUserId()))throw new ApiException(403,"SUPER_ADMIN_REQUIRED","该操作需要已绑定的超级管理员账号");}
}
