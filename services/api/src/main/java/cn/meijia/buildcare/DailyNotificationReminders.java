package cn.meijia.buildcare;

import java.sql.Date;
import java.time.Clock;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 09:00北京时间按责任人汇总；同一自然日DB唯一桶。暂停项目政策未确认，默认不催。 */
@Service
final class DailyNotificationReminders {
    private final JdbcTemplate jdbc;private final TransactionTemplate tx;private final Clock clock;private final NotificationSettings settings;
    DailyNotificationReminders(JdbcTemplate jdbc,TransactionTemplate tx,Clock clock,NotificationSettings settings){this.jdbc=jdbc;this.tx=tx;this.clock=clock;this.settings=settings;}
    @Scheduled(cron="0 0 9 * * *",zone="Asia/Shanghai",scheduler="notificationScheduler")
    void scheduled(){if(!settings.dailyEnabled())return;try{enqueueToday();}catch(RuntimeException failure){/* 不记录凭证/完整SQL；唯一日桶允许安全再次调用。 */}}
    int enqueueToday() {
        if(!settings.dailyEnabled())return 0;settings.validateEnabled();
        return tx.execute(transaction->{
            jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE",Integer.class);
            List<String> recipients=jdbc.queryForList("SELECT DISTINCT p.manager_id FROM projects p JOIN p0_users u ON u.id=p.manager_id JOIN p0_user_identities i ON i.user_id=u.id AND i.provider='wecom' AND i.tenant_key=? WHERE p.deleted_at IS NULL AND p.status<>'PAUSED' AND u.deleted_at IS NULL AND u.status='ACTIVE' AND u.role IN ('PROJECT_MANAGER','ENGINEERING_LEAD') AND (EXISTS(SELECT 1 FROM rectifications r WHERE r.project_id=p.id AND r.deleted_at IS NULL AND r.status IN ('PENDING','REWORK') AND r.responsible_id=p.manager_id) OR EXISTS(SELECT 1 FROM aftersales a WHERE a.project_id=p.id AND a.deleted_at IS NULL AND a.status IN ('PENDING','REWORK') AND a.responsible_id=p.manager_id)) ORDER BY p.manager_id",String.class,settings.corpId());
            int created=0;Date day=Date.valueOf(clock.instant().atZone(NotificationSettings.zone()).toLocalDate());
            for(String user:recipients){
                String bucket=UUID.randomUUID().toString();
                if(jdbc.update("INSERT IGNORE INTO notification_daily_buckets(id,recipient_user_id,day_bucket) VALUES (?,?,?)",bucket,user,day)!=1)continue;
                items(bucket,user,"RECTIFICATION","rectifications");items(bucket,user,"AFTERSALE","aftersales");
                jdbc.update("INSERT INTO notification_outbox(id,event_id,recipient_user_id,notification_kind,recipient_permission_version,recipient_identity_id,recipient_identity_hash) SELECT ?,?,u.id,'DAILY',u.permission_version,i.id,SHA2(CONCAT(i.tenant_key,CHAR(31),i.external_id),256) FROM p0_users u JOIN p0_user_identities i ON i.user_id=u.id AND i.provider='wecom' AND i.tenant_key=? WHERE u.id=?",UUID.randomUUID().toString(),bucket,settings.corpId(),user);
                created++;
            }
            return created;
        });
    }
    private void items(String bucket,String user,String type,String table){jdbc.update("INSERT INTO notification_daily_items(bucket_id,resource_type,resource_id,project_id) SELECT ?,?,r.id,r.project_id FROM "+table+" r JOIN projects p ON p.id=r.project_id WHERE p.manager_id=? AND p.deleted_at IS NULL AND p.status<>'PAUSED' AND r.responsible_id=p.manager_id AND r.deleted_at IS NULL AND r.status IN ('PENDING','REWORK')",bucket,type,user);}
}
