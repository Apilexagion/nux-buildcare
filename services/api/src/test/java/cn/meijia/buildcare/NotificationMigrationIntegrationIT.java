package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.time.LocalDate;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/** 与发送IT分离的新空库：真实V9旧队列升级V12，不清理/修改任何运行库。 */
class NotificationMigrationIntegrationIT {
    @Test void forwardUpgradeBlocksUnverifiableLegacyAndPreservesTerminalEvidence() {
        String url=System.getenv("TEST_NOTIFICATION_UPGRADE_DB_URL");
        if(url==null||!url.matches("jdbc:mysql://[^/]+/nux_buildcare_notification_upgrade(?:[?].*)?"))throw new IllegalStateException("必须显式提供隔离升级夹具库");
        String username=System.getenv("TEST_DB_USERNAME"),password=System.getenv("TEST_DB_PASSWORD");
        JdbcTemplate jdbc=new JdbcTemplate(new DriverManagerDataSource(url,username,password));
        assertEquals("nux_buildcare_notification_upgrade",jdbc.queryForObject("SELECT DATABASE()",String.class));
        Flyway.configure().dataSource(url,username,password).target("9").load().migrate();
        Map<String,String> ids=new LinkedHashMap<>();
        for(String status:List.of("PENDING","FAILED","BLOCKED","SENDING","SENT","UNKNOWN","CANCELED")){
            String id=id();ids.put(status,id);jdbc.update("INSERT INTO notification_outbox(id,event_id,recipient_user_id,status,attempts) VALUES (?,?,?,?,1)",id,id(),id(),status);
        }
        Flyway.configure().dataSource(url,username,password).load().migrate();
        for(String previous:List.of("PENDING","FAILED","BLOCKED")){
            assertEquals("BLOCKED",jdbc.queryForObject("SELECT status FROM notification_outbox WHERE id=?",String.class,ids.get(previous)));
            assertEquals("LEGACY_REVALIDATION_REQUIRED",jdbc.queryForObject("SELECT last_error_code FROM notification_outbox WHERE id=?",String.class,ids.get(previous)));
        }
        assertEquals("UNKNOWN",jdbc.queryForObject("SELECT status FROM notification_outbox WHERE id=?",String.class,ids.get("SENDING")));
        for(String status:List.of("SENT","UNKNOWN","CANCELED"))assertEquals(status,jdbc.queryForObject("SELECT status FROM notification_outbox WHERE id=?",String.class,ids.get(status)));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM notification_outbox WHERE status='PENDING'",Integer.class));
        String bucket=id();jdbc.update("INSERT INTO notification_daily_buckets(id,recipient_user_id,day_bucket) VALUES (?,?,?)",bucket,id(),java.sql.Date.valueOf(LocalDate.of(2026,12,7)));
        jdbc.update("INSERT INTO notification_daily_items(bucket_id,resource_type,resource_id,project_id) VALUES (?,'RECTIFICATION',?,?)",bucket,id(),id());
        jdbc.update("INSERT INTO notification_attempt_events(outbox_id,attempt_number,lease_token,stage) VALUES (?,1,?,'CLAIMED')",ids.get("SENT"),id());
        jdbc.update("INSERT INTO notification_manual_retries(id,outbox_id,next_attempt_number,actor_id,reason) VALUES (?,?,?,?,?)",id(),ids.get("FAILED"),2,id(),"fixture retry");
        for(String table:List.of("notification_daily_buckets","notification_daily_items","notification_attempt_events","notification_manual_retries")){
            String assignment=switch(table){case "notification_daily_buckets"->"day_bucket='2026-12-08'";case "notification_daily_items"->"resource_type='AFTERSALE'";case "notification_manual_retries"->"reason='mutated'";default->"stage='UNKNOWN'";};
            assertThrows(DataAccessException.class,()->jdbc.update("UPDATE "+table+" SET "+assignment));
            assertThrows(DataAccessException.class,()->jdbc.update("DELETE FROM "+table));
        }
        assertEquals(8,jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA=DATABASE() AND TRIGGER_NAME LIKE 'notification_%'",Integer.class));
    }
    private static String id(){return UUID.randomUUID().toString();}
}
