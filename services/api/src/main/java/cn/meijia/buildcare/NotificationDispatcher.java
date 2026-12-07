package cn.meijia.buildcare;

import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 与业务提交分离。持久SEND_STARTED先于POST；失联租约/提交失败一律UNKNOWN，不自动补发。 */
@Service
final class NotificationDispatcher {
    record Claim(String id,String eventId,String userId,String kind,int attempt,String token,Long permissionVersion,String identityId,String identityHash,Long resourceVersion,String submissionId) {}
    private final JdbcTemplate jdbc;private final TransactionTemplate tx;private final Clock clock;
    private final NotificationSettings settings;private final NotificationPolicy policy;private final NotificationGateway gateway;
    NotificationDispatcher(JdbcTemplate jdbc,TransactionTemplate tx,Clock clock,NotificationSettings settings,NotificationPolicy policy,NotificationGateway gateway){this.jdbc=jdbc;this.tx=new TransactionTemplate(tx.getTransactionManager(),tx);this.tx.setTimeout(20);this.clock=clock;this.settings=settings;this.policy=policy;this.gateway=gateway;}
    @Scheduled(fixedDelay=10000,scheduler="notificationScheduler")
    void scheduled() {
        if(!settings.enabled())return;
        try { settings.validateEnabled();recoverExpired();for(int i=0;i<settings.batchSize()&&dispatchOne();i++){} }
        catch(RuntimeException failure) { /* 不传播数据库/HTTP异常链；原租约到期后保守UNKNOWN。 */ }
    }
    boolean dispatchOne() {
        if(!settings.enabled())return false;settings.validateEnabled();
        Claim claim=claim();if(claim==null)return false;
        try {
            // token读取不发送业务消息，也不持有全局业务锁。
            if(!eligible(claim,false))return true;
            NotificationGateway.Prepared prepared;
            try {prepared=gateway.prepare();}catch(RuntimeException failure){finishSeparate(claim,"FAILED","TOKEN_UNAVAILABLE",null);return true;}
            if(!eligible(claim,true))return true;
            tx.executeWithoutResult(transaction->{
                securityLock();if(!owned(claim))return;
                NotificationPolicy.Decision decision=policy.authorize(claim);
                if(!decision.allowed()){finish(claim,"CANCELED",decision.code(),null);return;}
                // 有界10秒网络POST期间持有统一安全锁，避免授权检查后交接/停用先于发送。
                NotificationGateway.Outcome result;
                try{result=prepared.send(decision.delivery());}catch(RuntimeException failure){result=NotificationGateway.Outcome.unknown("SEND_OUTCOME_UNKNOWN");}
                apply(claim,result);
            });
        }catch(RuntimeException failure){
            // 即使平台已成功，数据库提交失败也绝不再次POST。当前连接坏掉则由失联租约恢复。
            try{finishSeparate(claim,"UNKNOWN","DATABASE_COMMIT_OR_SEND_UNKNOWN",null);}catch(RuntimeException unavailable){}
        }
        return true;
    }
    private boolean eligible(Claim claim,boolean start) {
        return Boolean.TRUE.equals(tx.execute(transaction->{
            securityLock();if(!owned(claim))return false;
            NotificationPolicy.Decision decision=policy.authorize(claim);
            if(!decision.allowed()){finish(claim,"CANCELED",decision.code(),null);return false;}
            if(start){append(claim,"SEND_STARTED",null,null);jdbc.update("UPDATE notification_outbox SET lease_until=?,updated_at=? WHERE id=? AND lease_token=?",time(clock.instant().plusSeconds(settings.leaseSeconds())),now(),claim.id(),claim.token());}
            return true;
        }));
    }
    private Claim claim() {
        return tx.execute(transaction->{
            List<Map<String,Object>> rows=jdbc.queryForList("SELECT o.* FROM notification_outbox o WHERE o.status='PENDING' AND o.next_attempt_at<=? AND (o.attempts<? OR EXISTS (SELECT 1 FROM notification_manual_retries mr WHERE mr.outbox_id=o.id AND mr.next_attempt_number=o.attempts+1)) ORDER BY o.next_attempt_at,o.id LIMIT 1 FOR UPDATE SKIP LOCKED",now(),settings.maxAttempts());
            if(rows.isEmpty())return null;Map<String,Object> row=rows.get(0);String token=UUID.randomUUID().toString();
            Claim claim=from(row,token,((Number)row.get("attempts")).intValue()+1);
            int manualAuthorization=jdbc.queryForObject("SELECT COUNT(*) FROM notification_manual_retries WHERE outbox_id=? AND next_attempt_number=?",Integer.class,claim.id(),claim.attempt());
            if(claim.attempt()>settings.maxAttempts()&&manualAuthorization!=1)throw new IllegalStateException("MANUAL_RETRY_AUTHORIZATION_MISSING");
            jdbc.update("UPDATE notification_outbox SET status='SENDING',attempts=?,lease_token=?,lease_until=?,updated_at=? WHERE id=?",claim.attempt(),token,time(clock.instant().plusSeconds(settings.leaseSeconds())),now(),claim.id());
            append(claim,"CLAIMED",null,null);return claim;
        });
    }
    void recoverExpired() {
        if(!settings.enabled())return;
        tx.executeWithoutResult(transaction->{
            for(Map<String,Object> row:jdbc.queryForList("SELECT * FROM notification_outbox WHERE status='SENDING' AND (lease_until IS NULL OR lease_until<?) ORDER BY id LIMIT 100 FOR UPDATE SKIP LOCKED",now())) {
                if(row.get("lease_token")==null)continue;
                Claim claim=from(row,row.get("lease_token").toString(),((Number)row.get("attempts")).intValue());
                finish(claim,"UNKNOWN","LEASE_EXPIRED_OUTCOME_UNKNOWN",null);
            }
        });
    }
    private void apply(Claim claim,NotificationGateway.Outcome result) {
        if(result==null){finish(claim,"UNKNOWN","PLATFORM_RESPONSE_INVALID",null);return;}
        switch(result.kind()) {
            case SENT -> {String message=result.messageId();if(message==null||message.isBlank()||message.length()>256||message.chars().anyMatch(c->c<32||c==127))finish(claim,"UNKNOWN","PLATFORM_ACK_MISSING",null);else finish(claim,"SENT",null,message);}
            case UNKNOWN -> finish(claim,"UNKNOWN",safeCode(result.code()),null);
            case FAILED -> finish(claim,"FAILED",safeCode(result.code()),null);
            case RATE_LIMITED -> {
                if(claim.attempt()>=settings.maxAttempts())finish(claim,"FAILED","RATE_LIMIT_RETRY_EXHAUSTED",null);
                else {
                    append(claim,"RATE_LIMITED","PLATFORM_RATE_LIMITED",null);
                    long backoff=Math.min(300,30L<<(claim.attempt()-1));
                    jdbc.update("UPDATE notification_outbox SET status='PENDING',lease_token=NULL,lease_until=NULL,next_attempt_at=?,last_error_code='PLATFORM_RATE_LIMITED',updated_at=? WHERE id=? AND lease_token=?",time(clock.instant().plusSeconds(backoff)),now(),claim.id(),claim.token());
                }
            }
        }
    }
    private void finishSeparate(Claim claim,String status,String code,String message){tx.executeWithoutResult(transaction->{if(owned(claim))finish(claim,status,code,message);});}
    private boolean owned(Claim claim){return jdbc.queryForList("SELECT id FROM notification_outbox WHERE id=? AND status='SENDING' AND lease_token=? FOR UPDATE",String.class,claim.id(),claim.token()).size()==1;}
    private void finish(Claim claim,String status,String code,String message){jdbc.update("UPDATE notification_outbox SET status=?,lease_token=NULL,lease_until=NULL,last_error_code=?,updated_at=? WHERE id=? AND status='SENDING' AND lease_token=?",status,code,now(),claim.id(),claim.token());append(claim,status,code,message);}
    private void append(Claim claim,String stage,String code,String message){jdbc.update("INSERT INTO notification_attempt_events(outbox_id,attempt_number,lease_token,stage,error_code,platform_message_id) VALUES (?,?,?,?,?,?)",claim.id(),claim.attempt(),claim.token(),stage,code,message);}
    private void securityLock(){jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE",Integer.class);}
    private static Claim from(Map<String,Object> row,String token,int attempt){return new Claim(text(row,"id"),text(row,"event_id"),text(row,"recipient_user_id"),text(row,"notification_kind"),attempt,token,number(row,"recipient_permission_version"),text(row,"recipient_identity_id"),text(row,"recipient_identity_hash"),number(row,"resource_version"),text(row,"resource_submission_id"));}
    private static String text(Map<String,Object> row,String key){return row.get(key)==null?null:row.get(key).toString();}
    private static Long number(Map<String,Object> row,String key){return row.get(key)==null?null:((Number)row.get(key)).longValue();}
    private static String safeCode(String code){return code!=null&&code.matches("[A-Z0-9_]{1,64}")?code:"UNCLASSIFIED_NOTIFICATION_FAILURE";}
    private Timestamp now(){return time(clock.instant());}private static Timestamp time(Instant instant){return Timestamp.from(instant);}
}
