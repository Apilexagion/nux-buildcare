package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** 隔离MySQL + 实际登录HTTP；不访问企微、不发送真实通知。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({P0IntegrationIT.GatewayConfiguration.class,FileIntegrationIT.FixtureConfiguration.class,NotificationAdminIntegrationIT.GatewayFixtureConfiguration.class})
class NotificationAdminIntegrationIT {
    @Autowired JdbcTemplate jdbc;@Autowired org.springframework.core.env.Environment env;@Autowired TransactionTemplate tx;@Autowired NotificationSettings settings;@Autowired NotificationPolicy policy;@Autowired FixtureGateway gateway;@Autowired FileIntegrationIT.FixtureWeDrive drive;
    static final Gson JSON=new Gson();FileIntegrationIT h;final Clock clock=Clock.systemUTC();
    record Notice(String id,String event,String project,String resource,String recipient){}
    static final class FixtureGateway implements NotificationGateway {
        final List<Delivery> sent=Collections.synchronizedList(new ArrayList<>());volatile Outcome outcome=Outcome.failed("FIXTURE_PERMANENT_FAILURE");
        public Prepared prepare(){return delivery->{sent.add(delivery);return outcome;};}
    }
    @TestConfiguration(proxyBeanMethods=false) static class GatewayFixtureConfiguration {@Bean @Primary FixtureGateway notificationGatewayFixture(){return new FixtureGateway();}}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){P0IntegrationIT.database(r);r.add("NOTIFICATIONS_ENABLED",()->"false");r.add("NOTIFICATIONS_DAILY_ENABLED",()->"false");}
    @BeforeEach void setup()throws Exception{assertEquals("nux_buildcare_test",jdbc.queryForObject("SELECT DATABASE()",String.class));h=new FileIntegrationIT();h.jdbc=jdbc;h.env=env;h.drive=drive;h.setup();gateway.sent.clear();gateway.outcome=NotificationGateway.Outcome.failed("FIXTURE_PERMANENT_FAILURE");}

    @Test void superOnlyCsrfAndAttemptViewNeverExposeLeaseOrMessageIdentifier()throws Exception{
        Notice n=notice("FAILED",1);FileIntegrationIT.Actor superAdmin=h.actor("SUPER_ADMIN"),admin=h.actor("ADMIN");
        assertEquals(403,h.send(admin,"GET","/admin/notifications?status=FAILED",null).statusCode());
        assertEquals(403,h.send(admin,"GET","/admin/notifications/"+n.id()+"/attempts",null).statusCode());
        assertEquals(403,h.send(admin,"POST","/admin/notifications/"+n.id()+"/retry",retry(1,"admin-idempotent")).statusCode());
        assertEquals(200,h.send(superAdmin,"GET","/admin/notifications?status=FAILED&page=1&pageSize=20",null).statusCode());
        String list=h.send(superAdmin,"GET","/admin/notifications?status=FAILED",null).body();assertTrue(list.contains(n.id()));assertFalse(list.contains(n.recipient()));assertFalse(list.contains("external"));
        String history=h.send(superAdmin,"GET","/admin/notifications/"+n.id()+"/attempts",null).body();String leaseToken=jdbc.queryForObject("SELECT lease_token FROM notification_attempt_events WHERE outbox_id=?",String.class,n.id());assertTrue(history.contains("platformMessageIdPresent"));assertTrue(history.contains("true"));assertFalse(history.contains("fixture-platform-private-id"));assertFalse(history.contains(leaseToken));
        assertEquals(403,postWithoutCsrf(superAdmin,"/admin/notifications/"+n.id()+"/retry",retry(1,"no-csrf")).statusCode());
    }

    @Test void missingNoticeReturnsNotFoundInsteadOfDatabaseUnavailable()throws Exception{
        FileIntegrationIT.Actor superAdmin=h.actor("SUPER_ADMIN");String missing=UUID.randomUUID().toString();
        HttpResponse<String> attempts=h.send(superAdmin,"GET","/admin/notifications/"+missing+"/attempts",null);
        assertEquals(404,attempts.statusCode());assertEquals("NOTIFICATION_NOT_FOUND",json(attempts).get("code").getAsString());
        HttpResponse<String> retry=h.send(superAdmin,"POST","/admin/notifications/"+missing+"/retry",retry(0,"missing-"+UUID.randomUUID()));
        assertEquals(404,retry.statusCode());assertEquals("NOTIFICATION_NOT_FOUND",json(retry).get("code").getAsString());
    }

    @Test void explicitRetryIsIdempotentAppendsAuthorizationAndDoesNotRewriteAttemptHistory()throws Exception{
        Notice n=notice("FAILED",3);FileIntegrationIT.Actor s=h.actor("SUPER_ADMIN");String before=historyStages(n.id());String key="manual-retry-"+UUID.randomUUID();
        HttpResponse<String> first=h.send(s,"POST","/admin/notifications/"+n.id()+"/retry",retry(3,key));assertEquals(202,first.statusCode());JsonObject result=json(first);
        assertEquals("QUEUED",result.get("status").getAsString());assertEquals(3,result.get("attempts").getAsInt());assertEquals(4,result.get("nextAttemptNumber").getAsInt());assertFalse(result.get("deliveryEnabled").getAsBoolean());
        assertEquals(1,count("notification_manual_retries","outbox_id",n.id()));assertEquals(4,jdbc.queryForObject("SELECT next_attempt_number FROM notification_manual_retries WHERE outbox_id=?",Integer.class,n.id()));assertEquals("隔离测试：确认收件人仍获授权",jdbc.queryForObject("SELECT reason FROM notification_manual_retries WHERE outbox_id=?",String.class,n.id()));assertEquals("PENDING",status(n.id()));assertEquals(before,historyStages(n.id()));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE project_id=? AND resource_type='NOTIFICATION' AND resource_id=? AND action='MANUAL_RETRY'",Integer.class,n.project(),n.id()));
        assertEquals(202,h.send(s,"POST","/admin/notifications/"+n.id()+"/retry",retry(3,key)).statusCode());assertEquals(1,count("notification_manual_retries","outbox_id",n.id()));
        assertEquals(409,h.send(s,"POST","/admin/notifications/"+n.id()+"/retry",retry(3,"different-key-"+UUID.randomUUID())).statusCode());
        NotificationDispatcher off=new NotificationDispatcher(jdbc,tx,clock,settings,policy,gateway);assertFalse(settings.enabled());assertFalse(off.dispatchOne());assertEquals("PENDING",status(n.id()));assertTrue(gateway.sent.isEmpty());
    }

    @Test void onlyFailedAndStillAuthorizedSnapshotsCanBeRequeued()throws Exception{
        FileIntegrationIT.Actor s=h.actor("SUPER_ADMIN");
        for(String blocked:List.of("UNKNOWN","SENDING","SENT","BLOCKED","CANCELED")){Notice n=notice(blocked,3);assertEquals(409,h.send(s,"POST","/admin/notifications/"+n.id()+"/retry",retry(3,"blocked-"+UUID.randomUUID())).statusCode(),blocked);assertEquals(0,count("notification_manual_retries","outbox_id",n.id()));assertEquals(blocked,status(n.id()));}
        for(String drift:List.of("disabled","permission","identity","manager")){Notice n=notice("FAILED",3);switch(drift){case "disabled"->jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?",n.recipient());case "permission"->{jdbc.update("UPDATE p0_users SET role='CUSTOMER' WHERE id=?",n.recipient());jdbc.update("UPDATE p0_users SET role='PROJECT_MANAGER' WHERE id=?",n.recipient());}case "identity"->jdbc.update("UPDATE p0_user_identities SET external_id=? WHERE user_id=?","changed-"+UUID.randomUUID(),n.recipient());case "manager"->{String replacement=h.actor("PROJECT_MANAGER").id();jdbc.update("UPDATE projects SET manager_id=? WHERE id=?",replacement,n.project());jdbc.update("UPDATE rectifications SET responsible_id=? WHERE id=?",replacement,n.resource());}}
            assertEquals(409,h.send(s,"POST","/admin/notifications/"+n.id()+"/retry",retry(3,"drift-"+UUID.randomUUID())).statusCode(),drift);assertEquals("FAILED",status(n.id()));assertEquals(0,count("notification_manual_retries","outbox_id",n.id()));
        }
    }

    @Test void concurrentRequeueHasOneWinnerAndManualAuthorityAllowsOneOverLimitAttempt()throws Exception{
        Notice n=notice("FAILED",3);FileIntegrationIT.Actor s=h.actor("SUPER_ADMIN");ExecutorService pool=Executors.newFixedThreadPool(2);CountDownLatch start=new CountDownLatch(1);
        try{List<Future<Integer>> futures=new ArrayList<>();for(int i=0;i<2;i++){String key="parallel-"+UUID.randomUUID();futures.add(pool.submit(()->{start.await();return h.send(s,"POST","/admin/notifications/"+n.id()+"/retry",retry(3,key)).statusCode();}));}start.countDown();List<Integer> codes=List.of(futures.get(0).get(20,TimeUnit.SECONDS),futures.get(1).get(20,TimeUnit.SECONDS));assertEquals(1,codes.stream().filter(code->code==202).count());assertEquals(1,codes.stream().filter(code->code==409).count());}finally{pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
        assertEquals(1,count("notification_manual_retries","outbox_id",n.id()));
        // 隔离数据库在测试类间共享；将目标排到队首，避免其它夹具留下的PENDING消息被FIFO worker先领取。
        assertEquals(1,jdbc.update("UPDATE notification_outbox SET next_attempt_at='2000-01-01 00:00:00' WHERE id=? AND status='PENDING'",n.id()));
        NotificationSettings enabled=new NotificationSettings(new MockEnvironment().withProperty("NOTIFICATIONS_ENABLED","true"),TencentNotificationGatewayTest.p0());NotificationDispatcher worker=new NotificationDispatcher(jdbc,tx,clock,enabled,new NotificationPolicy(jdbc,enabled,clock),gateway);
        assertTrue(worker.dispatchOne(),"手动重排通知未被worker领取");assertEquals(1,gateway.sent.size(),"通知未抵达测试网关：status="+status(n.id())+", error="+jdbc.queryForObject("SELECT last_error_code FROM notification_outbox WHERE id=?",String.class,n.id()));assertEquals(4,jdbc.queryForObject("SELECT attempts FROM notification_outbox WHERE id=?",Integer.class,n.id()));assertEquals("FAILED",status(n.id()));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM notification_attempt_events WHERE outbox_id=? AND attempt_number=4 AND stage='FAILED'",Integer.class,n.id()));assertEquals(1,count("notification_manual_retries","outbox_id",n.id()));
        assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update("UPDATE notification_manual_retries SET reason='changed' WHERE outbox_id=?",n.id()));assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.update("DELETE FROM notification_manual_retries WHERE outbox_id=?",n.id()));
    }

    private Notice notice(String status,int attempts)throws Exception{
        FileIntegrationIT.Actor recipient=h.actor("PROJECT_MANAGER");String project=h.project(recipient.id()),resource=UUID.randomUUID().toString(),event=UUID.randomUUID().toString(),outbox=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO rectifications(id,project_id,title,area,requirement,status,responsible_id,initiator_id,before_file_ids) VALUES (?,?,'补发通知测试','一层','锁存器测试','PENDING',?,?,JSON_ARRAY())",resource,project,recipient.id(),recipient.id());
        jdbc.update("INSERT INTO business_events(id,project_id,resource_type,resource_id,event_type,actor_user_id,responsible_user_id,initiator_user_id) VALUES (?,?,'RECTIFICATION',?,'CREATED',?,?,?)",event,project,resource,recipient.id(),recipient.id(),recipient.id());
        jdbc.update("""
            INSERT INTO notification_outbox(id,event_id,recipient_user_id,status,attempts,recipient_permission_version,recipient_identity_id,recipient_identity_hash,resource_version)
            SELECT ?,?,?,?, ?,u.permission_version,i.id,SHA2(CONCAT(i.tenant_key,CHAR(31),i.external_id),256),r.version FROM p0_users u JOIN p0_user_identities i ON i.user_id=u.id JOIN rectifications r ON r.id=? WHERE u.id=? AND i.provider='wecom' AND i.tenant_key='test-corp'""",outbox,event,recipient.id(),status,attempts,resource,recipient.id());
        assertEquals(1,count("notification_outbox","id",outbox));
        if(attempts>0)jdbc.update("INSERT INTO notification_attempt_events(outbox_id,attempt_number,lease_token,stage,error_code,platform_message_id) VALUES (?,?,?,'FAILED','FIXTURE_FAILURE','fixture-platform-private-id')",outbox,attempts,UUID.randomUUID().toString());
        return new Notice(outbox,event,project,resource,recipient.id());
    }
    private static Map<String,Object> retry(int attempts,String key){return Map.of("expectedAttempts",attempts,"confirm",true,"reason","隔离测试：确认收件人仍获授权","idempotencyKey",key);}
    private String historyStages(String id){return jdbc.queryForList("SELECT CONCAT(attempt_number,':',stage) FROM notification_attempt_events WHERE outbox_id=? ORDER BY id",String.class,id).toString();}
    private String status(String id){return jdbc.queryForObject("SELECT status FROM notification_outbox WHERE id=?",String.class,id);}
    private long count(String table,String key,String value){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE "+key+"=?",Long.class,value);}
    private HttpResponse<String> postWithoutCsrf(FileIntegrationIT.Actor actor,String path,Object body)throws Exception{return actor.browser().send(HttpRequest.newBuilder(URI.create(h.base+path)).header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(JSON.toJson(body))).build(),HttpResponse.BodyHandlers.ofString());}
    private static JsonObject json(HttpResponse<String> response){return JsonParser.parseString(response.body()).getAsJsonObject();}
}
