package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.*;
import org.springframework.transaction.support.TransactionTemplate;

/** 空库tmpfs MySQL + 消息网关内存替身；不访问企微，不读取真实配置。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(P0IntegrationIT.GatewayConfiguration.class)
class NotificationDispatcherIntegrationIT {
    @Autowired JdbcTemplate jdbc;@Autowired TransactionTemplate transactions;@Autowired BusinessEvents events;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry){P0IntegrationIT.database(registry);}
    final Clock clock=Clock.systemUTC();FixtureGateway gateway;NotificationSettings settings;NotificationDispatcher dispatcher;
    record Person(String id,String identity,String external) {}
    record Work(String project,String id,String type,Person manager,Person initiator) {}
    static final class FixtureGateway implements NotificationGateway {
        final List<Delivery> sent=Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger preparations=new AtomicInteger();volatile Outcome outcome=Outcome.sent("fixture-platform-ack");
        volatile Runnable onPrepare=()->{};volatile Runnable onSend=()->{};volatile boolean tokenFailure;
        public Prepared prepare(){preparations.incrementAndGet();onPrepare.run();if(tokenFailure)throw new PreparationFailure();return delivery->{sent.add(delivery);onSend.run();return outcome;};}
    }
    @BeforeEach void before() {
        assertEquals("nux_buildcare_test",jdbc.queryForObject("SELECT DATABASE()",String.class));
        jdbc.update("UPDATE notification_outbox SET status='CANCELED',lease_token=NULL,lease_until=NULL WHERE status IN ('PENDING','SENDING')");
        jdbc.update("UPDATE projects SET deleted_at=CURRENT_TIMESTAMP(6) WHERE deleted_at IS NULL");
        jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE status='ACTIVE'");
        gateway=new FixtureGateway();settings=notificationSettings(true,true);dispatcher=dispatcher(settings,gateway);
    }
    @Test void defaultsNeverClaimNorPrepareGateway() {
        Work work=work("RECTIFICATION","PENDING");String outbox=publish(work,"CREATED",work.manager());
        NotificationSettings off=notificationSettings(false,false);assertFalse(dispatcher(off,gateway).dispatchOne());assertEquals("PENDING",status(outbox));assertEquals(0,gateway.preparations.get());
        assertEquals(0,new DailyNotificationReminders(jdbc,transactions,clock,off).enqueueToday());
    }
    @Test void validWorkPersistsOnlyPlatformAcknowledgedSentAndImmutableAttemptHistory() {
        Work work=work("RECTIFICATION","PENDING");String outbox=publish(work,"CREATED",work.manager());
        assertTrue(dispatcher.dispatchOne());assertEquals("SENT",status(outbox));assertEquals(1,gateway.sent.size());
        assertEquals(List.of("CLAIMED","SEND_STARTED","SENT"),stages(outbox));
        assertEquals("fixture-platform-ack",jdbc.queryForObject("SELECT platform_message_id FROM notification_attempt_events WHERE outbox_id=? AND stage='SENT'",String.class,outbox));
        assertThrows(DataAccessException.class,()->jdbc.update("UPDATE notification_attempt_events SET error_code='tamper' WHERE outbox_id=?",outbox));
        assertThrows(DataAccessException.class,()->jdbc.update("DELETE FROM notification_attempt_events WHERE outbox_id=?",outbox));
        assertFalse(dispatcher.dispatchOne());assertEquals(1,gateway.sent.size());
    }
    @Test void externalWechatAndWrongCorpDoNotEnterQueue() {
        Work work=work("RECTIFICATION","CLOSED");Person external=person("CUSTOMER","wechat","test-app"),wrong=person("CUSTOMER","wecom","other-corp");member(work.project(),external);member(work.project(),wrong);
        Work externalWork=new Work(work.project(),work.id(),work.type(),work.manager(),external);publish(externalWork,"APPROVED",work.manager());
        assertEquals(0,count("notification_outbox","recipient_user_id",external.id()));
        jdbc.update("UPDATE rectifications SET initiator_id=? WHERE id=?",wrong.id(),work.id());publish(new Work(work.project(),work.id(),work.type(),work.manager(),wrong),"APPROVED",work.manager());
        assertEquals(0,count("notification_outbox","recipient_user_id",wrong.id()));
    }
    @Test void disableRolePermissionAndIdentityDriftCancelBeforeGateway() {
        for(String change:List.of("disable","role","permission","identity","corp")){
            Work work=work("RECTIFICATION","PENDING");String outbox=publish(work,"CREATED",work.manager());
            switch(change){
                case "disable"->jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?",work.manager().id());
                case "role"->jdbc.update("UPDATE p0_users SET role='ADMIN' WHERE id=?",work.manager().id());
                case "permission"->jdbc.update("UPDATE notification_outbox SET recipient_permission_version=recipient_permission_version+1 WHERE id=?",outbox);
                case "identity"->jdbc.update("UPDATE p0_user_identities SET external_id=? WHERE id=?","replacement-"+id(),work.manager().identity());
                case "corp"->jdbc.update("UPDATE p0_user_identities SET tenant_key='other-corp' WHERE id=?",work.manager().identity());
            }
            assertTrue(dispatcher.dispatchOne());assertEquals("CANCELED",status(outbox));
        }
        assertTrue(gateway.sent.isEmpty());assertEquals(0,gateway.preparations.get());
    }
    @Test void projectBusinessDeletionAndManagerTransferRejectOldMessages() {
        for(String change:List.of("project","business","transfer")){
            Work work=work("RECTIFICATION","PENDING");String outbox=publish(work,"CREATED",work.manager());
            if(change.equals("project"))jdbc.update("UPDATE projects SET deleted_at=CURRENT_TIMESTAMP(6) WHERE id=?",work.project());
            else if(change.equals("business"))jdbc.update("UPDATE rectifications SET deleted_at=CURRENT_TIMESTAMP(6) WHERE id=?",work.id());
            else {Person next=person("PROJECT_MANAGER");jdbc.update("UPDATE projects SET manager_id=? WHERE id=?",next.id(),work.project());jdbc.update("UPDATE rectifications SET responsible_id=? WHERE id=?",next.id(),work.id());}
            assertTrue(dispatcher.dispatchOne());assertEquals("CANCELED",status(outbox));
        }
        assertTrue(gateway.sent.isEmpty());
    }
    @Test void authorizationIsRecheckedAfterTokenPreparationBeforeSendStarted() {
        Work work=work("RECTIFICATION","PENDING");String outbox=publish(work,"CREATED",work.manager());
        gateway.onPrepare=()->jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?",work.manager().id());
        dispatcher.dispatchOne();assertEquals("CANCELED",status(outbox));assertEquals(List.of("CLAIMED","CANCELED"),stages(outbox));assertTrue(gateway.sent.isEmpty());
    }
    @Test void aftersaleReviewIsOnlyRealLatestSubmissionAndExactReviewRoles() {
        Person reviewer=person("AFTERSALES_REVIEWER"),admin=person("ADMIN"),superAdmin=person("SUPER_ADMIN");Work work=work("AFTERSALE","REVIEW");
        String latest=submit(work);String first=publish(work,"SUBMITTED",reviewer);String event=event(first);
        String forgedAdmin=cloneRecipient(first,admin);assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM notification_outbox WHERE event_id=? AND recipient_user_id=? AND id<>?",Integer.class,event,admin.id(),forgedAdmin));
        drain();assertEquals("CANCELED",status(forgedAdmin));
        assertEquals(Set.of(reviewer.external(),superAdmin.external()),new HashSet<>(gateway.sent.stream().map(NotificationGateway.Delivery::externalUserId).toList()));
        assertTrue(gateway.sent.stream().allMatch(d->d.path().equals("/aftersale-review-center/"+work.id())));
        // 假latest id和无真实维修提交，即便直接造队列也不得送审核员。
        jdbc.update("UPDATE aftersales SET latest_submission_id=? WHERE id=?",id(),work.id());String missing=publish(work,"SUBMITTED",reviewer);drain();assertEquals("CANCELED",status(missing));assertEquals(2,gateway.sent.size());
        assertNotNull(latest);
    }
    @Test void staleSubmissionAndReviewToClosedAreNotSent() {
        Person reviewer=person("ADMIN");Work work=work("RECTIFICATION","REVIEW");submit(work);String old=publish(work,"SUBMITTED",reviewer);
        submit(work);drain();assertEquals("CANCELED",status(old));assertTrue(gateway.sent.isEmpty());
        String closed=publish(work,"SUBMITTED",reviewer);jdbc.update("UPDATE rectifications SET status='CLOSED' WHERE id=?",work.id());drain();assertEquals("CANCELED",status(closed));assertTrue(gateway.sent.isEmpty());
    }
    @Test void createdWorkNotifiesAssignedProjectMemberInsteadOfManager() {
        Person manager=person("PROJECT_MANAGER"),worker=person("WORKER");String project=project(manager);
        Work work=business(project,manager,"RECTIFICATION","PENDING");member(project,worker);
        jdbc.update("UPDATE rectifications SET responsible_id=? WHERE id=?",worker.id(),work.id());
        transactions.executeWithoutResult(tx->{jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE",Integer.class);events.publish("CREATED",work.project(),work.type(),work.id(),manager.id(),worker.id(),manager.id());});
        String outbox=jdbc.queryForObject("SELECT o.id FROM notification_outbox o JOIN business_events e ON e.id=o.event_id WHERE e.resource_id=? AND e.event_type='CREATED' AND o.recipient_user_id=? ORDER BY e.id DESC LIMIT 1",String.class,work.id(),worker.id());
        drain();assertEquals("SENT",status(outbox));assertEquals(List.of(worker.external()),gateway.sent.stream().map(NotificationGateway.Delivery::externalUserId).toList());
        jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?",project,worker.id());
        transactions.executeWithoutResult(tx->{jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE",Integer.class);events.publish("REJECTED",work.project(),work.type(),work.id(),manager.id(),worker.id(),manager.id());});
        String revoked=jdbc.queryForObject("SELECT o.id FROM notification_outbox o JOIN business_events e ON e.id=o.event_id WHERE e.resource_id=? AND e.event_type='REJECTED' AND o.recipient_user_id=? ORDER BY e.id DESC LIMIT 1",String.class,work.id(),worker.id());
        drain();assertEquals("CANCELED",status(revoked));assertEquals("WORK_RELATION_CHANGED",error(revoked));
    }
    @Test void completionInitiatorMustRetainLiveProjectAccess() {
        Work work=work("RECTIFICATION","CLOSED");Person reporter=person("DESIGNER");member(work.project(),reporter);jdbc.update("UPDATE rectifications SET initiator_id=? WHERE id=?",reporter.id(),work.id());
        Work report=new Work(work.project(),work.id(),work.type(),work.manager(),reporter);String outbox=publish(report,"APPROVED",reporter);jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?",work.project(),reporter.id());drain();
        assertEquals("CANCELED",status(outbox));assertEquals(List.of(work.manager().external()),gateway.sent.stream().map(NotificationGateway.Delivery::externalUserId).toList());
    }
    @Test void onlyExplicitRateLimitRetriesWithBoundedBackoffAndFinalFailure() {
        Work work=work("RECTIFICATION","PENDING");String outbox=publish(work,"CREATED",work.manager());gateway.outcome=NotificationGateway.Outcome.limited();
        for(int i=1;i<=3;i++){
            assertTrue(dispatcher.dispatchOne());assertEquals(i,gateway.sent.size());
            if(i<3){assertEquals("PENDING",status(outbox));assertFalse(dispatcher.dispatchOne());jdbc.update("UPDATE notification_outbox SET next_attempt_at=DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 1 SECOND) WHERE id=?",outbox);}else assertEquals("FAILED",status(outbox));
        }
        assertEquals("RATE_LIMIT_RETRY_EXHAUSTED",error(outbox));assertFalse(dispatcher.dispatchOne());assertEquals(3,gateway.sent.size());
    }
    @Test void uncertainWriteNeverRetriesAndExpiredLeaseBecomesUnknown() {
        Work work=work("RECTIFICATION","PENDING");String outbox=publish(work,"CREATED",work.manager());gateway.outcome=NotificationGateway.Outcome.unknown("SEND_OUTCOME_UNKNOWN");
        dispatcher.dispatchOne();assertEquals("UNKNOWN",status(outbox));assertFalse(dispatcher.dispatchOne());assertEquals(1,gateway.sent.size());
        Work abandoned=work("RECTIFICATION","PENDING");String lease=publish(abandoned,"CREATED",abandoned.manager());String token=id();jdbc.update("UPDATE notification_outbox SET status='SENDING',attempts=1,lease_token=?,lease_until=DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 1 SECOND) WHERE id=?",token,lease);
        dispatcher.recoverExpired();assertEquals("UNKNOWN",status(lease));assertEquals("LEASE_EXPIRED_OUTCOME_UNKNOWN",error(lease));assertFalse(dispatcher.dispatchOne());assertEquals(1,gateway.sent.size());
    }
    @Test void platformSuccessThenDatabaseFailureIsUnknownWithoutAnotherPost() {
        Work work=work("RECTIFICATION","PENDING");String outbox=publish(work,"CREATED",work.manager());
        jdbc.execute("CREATE TRIGGER p5_fixture_reject_sent BEFORE UPDATE ON notification_outbox FOR EACH ROW BEGIN IF NEW.status='SENT' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture commit failure'; END IF; END");
        try{dispatcher.dispatchOne();}finally{jdbc.execute("DROP TRIGGER p5_fixture_reject_sent");}
        assertEquals(1,gateway.sent.size());assertEquals("UNKNOWN",status(outbox));assertEquals("DATABASE_COMMIT_OR_SEND_UNKNOWN",error(outbox));assertEquals(List.of("CLAIMED","SEND_STARTED","UNKNOWN"),stages(outbox));
        assertFalse(dispatcher.dispatchOne());assertEquals(1,gateway.sent.size());
    }
    @Test void unavailableUnknownPersistenceRecoversDurableStartedLeaseAsUnknown() {
        Work work=work("RECTIFICATION","PENDING");String outbox=publish(work,"CREATED",work.manager());
        jdbc.execute("CREATE TRIGGER p5_fixture_reject_finish BEFORE UPDATE ON notification_outbox FOR EACH ROW BEGIN IF NEW.status IN ('SENT','UNKNOWN') THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture disconnected outcome persistence'; END IF; END");
        try{dispatcher.dispatchOne();assertEquals("SENDING",status(outbox));}finally{jdbc.execute("DROP TRIGGER p5_fixture_reject_finish");}
        jdbc.update("UPDATE notification_outbox SET lease_until=DATE_SUB(CURRENT_TIMESTAMP(6),INTERVAL 1 SECOND) WHERE id=?",outbox);dispatcher.recoverExpired();assertEquals("UNKNOWN",status(outbox));assertEquals(1,gateway.sent.size());assertFalse(dispatcher.dispatchOne());
    }
    @Test void concurrentWorkersCannotSendTheSameClaimTwice()throws Exception {
        Work work=work("RECTIFICATION","PENDING");String outbox=publish(work,"CREATED",work.manager());CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
        gateway.onSend=()->{started.countDown();try{if(!release.await(5,TimeUnit.SECONDS))throw new IllegalStateException("fixture timeout");}catch(InterruptedException failure){Thread.currentThread().interrupt();throw new IllegalStateException("fixture interrupted");}};
        ExecutorService executor=Executors.newFixedThreadPool(2);
        try{Future<Boolean> first=executor.submit(dispatcher::dispatchOne);assertTrue(started.await(5,TimeUnit.SECONDS));Future<Boolean> second=executor.submit(dispatcher(settings,gateway)::dispatchOne);assertFalse(second.get(5,TimeUnit.SECONDS));release.countDown();assertTrue(first.get(5,TimeUnit.SECONDS));}finally{release.countDown();executor.shutdownNow();}
        assertEquals("SENT",status(outbox));assertEquals(1,gateway.sent.size());
    }
    @Test void tokenFailureIsNotSentAndDoesNotCreateSendStarted() {
        Work work=work("RECTIFICATION","PENDING");String outbox=publish(work,"CREATED",work.manager());gateway.tokenFailure=true;
        dispatcher.dispatchOne();assertEquals("FAILED",status(outbox));assertEquals("TOKEN_UNAVAILABLE",error(outbox));assertEquals(List.of("CLAIMED","FAILED"),stages(outbox));assertTrue(gateway.sent.isEmpty());assertFalse(dispatcher.dispatchOne());
    }
    @Test void dailyBucketsAggregateOnlyPendingReworkAcrossBothModulesOnceAndAreImmutable() {
        Person manager=person("PROJECT_MANAGER");String project=project(manager);
        for(String type:List.of("RECTIFICATION","AFTERSALE"))for(String status:List.of("PENDING","REWORK","REVIEW","CLOSED"))business(project,manager,type,status);
        String paused=project(manager);jdbc.update("UPDATE projects SET status='PAUSED' WHERE id=?",paused);business(paused,manager,"RECTIFICATION","PENDING");
        DailyNotificationReminders daily=new DailyNotificationReminders(jdbc,transactions,clock,settings);assertEquals(1,daily.enqueueToday());assertEquals(0,daily.enqueueToday());
        String bucket=jdbc.queryForObject("SELECT id FROM notification_daily_buckets WHERE recipient_user_id=?",String.class,manager.id());assertEquals(4,count("notification_daily_items","bucket_id",bucket));
        assertThrows(DataAccessException.class,()->jdbc.update("UPDATE notification_daily_buckets SET day_bucket=DATE_ADD(day_bucket,INTERVAL 1 DAY) WHERE id=?",bucket));assertThrows(DataAccessException.class,()->jdbc.update("DELETE FROM notification_daily_items WHERE bucket_id=?",bucket));
        drain();assertEquals(1,gateway.sent.size());assertEquals("/todos",gateway.sent.get(0).path());assertTrue(gateway.sent.get(0).summary().contains("待整改 2 项，待维修 2 项"));
    }
    @Test void dailyRechecksTransferStateAndNoLongerHasWorkInsteadOfSendingOldSummary() {
        Person manager=person("PROJECT_MANAGER");String project=project(manager);Work work=business(project,manager,"RECTIFICATION","PENDING");
        DailyNotificationReminders daily=new DailyNotificationReminders(jdbc,transactions,clock,settings);daily.enqueueToday();
        String outbox=jdbc.queryForObject("SELECT id FROM notification_outbox WHERE notification_kind='DAILY' AND recipient_user_id=?",String.class,manager.id());
        Person next=person("PROJECT_MANAGER");jdbc.update("UPDATE projects SET manager_id=? WHERE id=?",next.id(),project);jdbc.update("UPDATE rectifications SET responsible_id=? WHERE id=?",next.id(),work.id());drain();
        assertEquals("CANCELED",status(outbox));assertTrue(gateway.sent.isEmpty());assertEquals("NO_CURRENT_CONSTRUCTION_WORK",error(outbox));
    }
    @Test void dailyOldDateDoesNotSendAfterRestartNextDay() {
        Work work=work("RECTIFICATION","PENDING");Clock yesterday=Clock.offset(clock,Duration.ofDays(-1));NotificationSettings on=notificationSettings(true,true);
        new DailyNotificationReminders(jdbc,transactions,yesterday,on).enqueueToday();String outbox=jdbc.queryForObject("SELECT id FROM notification_outbox WHERE notification_kind='DAILY' AND recipient_user_id=?",String.class,work.manager().id());drain();assertEquals("CANCELED",status(outbox));assertEquals("DAILY_BUCKET_EXPIRED",error(outbox));assertTrue(gateway.sent.isEmpty());
    }
    private NotificationSettings notificationSettings(boolean enabled,boolean daily){return new NotificationSettings(new MockEnvironment().withProperty("NOTIFICATIONS_ENABLED",Boolean.toString(enabled)).withProperty("NOTIFICATIONS_DAILY_ENABLED",Boolean.toString(daily)),TencentNotificationGatewayTest.p0());}
    private NotificationDispatcher dispatcher(NotificationSettings value,FixtureGateway fixture){return new NotificationDispatcher(jdbc,transactions,clock,value,new NotificationPolicy(jdbc,value,clock),fixture);}
    private void drain(){for(int i=0;i<20&&dispatcher.dispatchOne();i++){} }
    private Person person(String role){return person(role,"wecom","test-corp");}
    private Person person(String role,String provider,String corp){String id=id(),identity=id(),external="fixture-"+id();jdbc.update("INSERT INTO p0_users(id,display_name,role,status,preferred_provider) VALUES (?,'通知测试人员',?,'ACTIVE',?)",id,role,provider);jdbc.update("INSERT INTO p0_user_identities(id,user_id,provider,tenant_key,external_id) VALUES (?,?,?,?,?)",identity,id,provider,corp,external);return new Person(id,identity,external);}
    private String project(Person manager){String id=id();jdbc.update("INSERT INTO projects(id,name,manager_id) VALUES (?,'通知隔离夹具',?)",id,manager.id());return id;}
    private void member(String project,Person person){jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)",project,person.id());}
    private Work work(String type,String status){Person manager=person("PROJECT_MANAGER");return business(project(manager),manager,type,status);}
    private Work business(String project,Person manager,String type,String status){String id=id(),table=type.equals("AFTERSALE")?"aftersales":"rectifications",description=type.equals("AFTERSALE")?"description":"requirement";jdbc.update("INSERT INTO "+table+"(id,project_id,title,area,"+description+",status,responsible_id,initiator_id,before_file_ids) VALUES (?,?,'隔离事项','位置','说明',?,?,?,'[]')",id,project,status,manager.id(),manager.id());return new Work(project,id,type,manager,manager);}
    private String submit(Work work){String id=id(),table=work.type().equals("AFTERSALE")?"aftersale_submissions":"rectification_submissions",column=work.type().equals("AFTERSALE")?"aftersale_id":"rectification_id";int attempt=jdbc.queryForObject("SELECT COALESCE(MAX(attempt_number),0)+1 FROM "+table+" WHERE "+column+"=?",Integer.class,work.id());if(work.type().equals("AFTERSALE"))jdbc.update("INSERT INTO aftersale_submissions(id,aftersale_id,project_id,submitted_by,attempt_number,repair_cause,repair_method,repair_result,after_file_ids) VALUES (?,?,?,?,?,'原因','方法','结果','[]')",id,work.id(),work.project(),work.manager().id(),attempt);else jdbc.update("INSERT INTO rectification_submissions(id,rectification_id,project_id,submitted_by,attempt_number,after_file_ids) VALUES (?,?,?,?,?,'[]')",id,work.id(),work.project(),work.manager().id(),attempt);jdbc.update("UPDATE "+(work.type().equals("AFTERSALE")?"aftersales":"rectifications")+" SET latest_submission_id=?,status='REVIEW' WHERE id=?",id,work.id());return id;}
    private String publish(Work work,String event,Person recipient){transactions.executeWithoutResult(tx->{jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE",Integer.class);events.publish(event,work.project(),work.type(),work.id(),work.manager().id(),work.manager().id(),work.initiator().id());});return jdbc.queryForObject("SELECT o.id FROM notification_outbox o JOIN business_events e ON e.id=o.event_id WHERE e.resource_id=? AND e.event_type=? AND o.recipient_user_id=? ORDER BY e.created_at DESC,e.id DESC LIMIT 1",String.class,work.id(),event,recipient.id());}
    private String cloneRecipient(String outbox,Person user){String id=id();jdbc.update("INSERT INTO notification_outbox(id,event_id,recipient_user_id,recipient_permission_version,recipient_identity_id,recipient_identity_hash,resource_version,resource_submission_id) SELECT ?,o.event_id,u.id,u.permission_version,i.id,SHA2(CONCAT(i.tenant_key,CHAR(31),i.external_id),256),o.resource_version,o.resource_submission_id FROM notification_outbox o JOIN p0_users u ON u.id=? JOIN p0_user_identities i ON i.id=? WHERE o.id=?",id,user.id(),user.identity(),outbox);return id;}
    private String event(String outbox){return jdbc.queryForObject("SELECT event_id FROM notification_outbox WHERE id=?",String.class,outbox);}
    private String status(String outbox){return jdbc.queryForObject("SELECT status FROM notification_outbox WHERE id=?",String.class,outbox);}
    private String error(String outbox){return jdbc.queryForObject("SELECT last_error_code FROM notification_outbox WHERE id=?",String.class,outbox);}
    private List<String> stages(String outbox){return jdbc.queryForList("SELECT stage FROM notification_attempt_events WHERE outbox_id=? ORDER BY id",String.class,outbox);}
    private long count(String table,String key,String value){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE "+key+"=?",Long.class,value);}
    private static String id(){return UUID.randomUUID().toString();}
}
