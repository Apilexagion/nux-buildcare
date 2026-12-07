package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.JsonObject;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 真实HTTP/MySQL管理边界；不连真实平台，不把测试回执或账本当作NAS/配额证明。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(P0IntegrationIT.GatewayConfiguration.class)
class StorageIntegrationIT {
    @Autowired JdbcTemplate jdbc;@Autowired Environment env;
    final FileIntegrationIT client=new FileIntegrationIT();
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){P0IntegrationIT.database(r);r.add("FILES_WORKER_ENABLED",()->"false");r.add("ARCHIVE_ENQUEUE_ENABLED",()->"false");}
    @BeforeEach void setup(){assertEquals("nux_buildcare_test",jdbc.queryForObject("SELECT DATABASE()",String.class));client.jdbc=jdbc;client.base="http://localhost:"+env.getProperty("local.server.port")+"/api/v1";}
    String file(FileIntegrationIT.Actor actor){String id=UUID.randomUUID().toString(),project=client.project(actor.id());jdbc.update("INSERT INTO files(id,project_id,uploader_id,purpose,file_name,media_type,byte_size,sha256,storage_state,wedrive_file_id) VALUES (?,?,?,'HIDDEN','fixture.png','image/png',3,?,'ARCHIVING','fixture-sensitive-remote')",id,project,actor.id(),"a".repeat(64));return id;}
    String object(String file,String variant,String state){String id="ORIGINAL".equals(variant)?file:UUID.randomUUID().toString();String project=jdbc.queryForObject("SELECT project_id FROM files WHERE id=?",String.class,file);jdbc.update("INSERT INTO file_archive_objects(id,file_id,project_id,storage_version,variant,byte_size,sha256) VALUES (?,?,?,1,?,3,?)",id,file,project,variant,"a".repeat(64));jdbc.update("INSERT INTO file_archive_jobs(object_id,job_state,last_error,lease_owner,lease_until) VALUES (?,?,?, ?,IF(?='RUNNING',DATE_ADD(UTC_TIMESTAMP(6),INTERVAL 900 SECOND),NULL))",id,state,"RETRY_WAIT".equals(state)?"ARCHIVE_IO_FAILED":null,"RUNNING".equals(state)?UUID.randomUUID().toString():null,state);return id;}
    String state(String id){return jdbc.queryForObject("SELECT job_state FROM file_archive_jobs WHERE object_id=?",String.class,id);}
    @Test void onlySuperSeesMetadataAndCanSimulateOrRequestRetries()throws Exception{
        var admin=client.actor("SUPER_ADMIN");String file=file(admin);object(file,"ORIGINAL","RETRY_WAIT");
        for(String role:List.of("ADMIN","PROJECT_MANAGER","DESIGNER","WORKER","CUSTOMER","AFTERSALES_REVIEWER")){
            var actor=client.actor(role);for(String path:List.of("/admin/storage","/admin/storage/files","/admin/storage/files/"+file+"/objects"))assertEquals(403,client.send(actor,"GET",path,null).statusCode(),role+path);
            assertEquals(403,client.send(actor,"POST","/admin/storage/cleanup-simulation",Map.of("incomingBytes",0)).statusCode());
            assertEquals(403,client.send(actor,"POST","/admin/storage/files/"+file+"/retry",Map.of("expectedStorageVersion",1,"confirm",true,"reason","fixture","idempotencyKey",UUID.randomUUID().toString())).statusCode());
        }
        assertEquals(200,client.send(admin,"GET","/admin/storage",null).statusCode());
    }
    @Test void overviewExplicitlyDistinguishesLedgerUnknownPlatformAndDisabledCleanup()throws Exception{
        var actor=client.actor("SUPER_ADMIN");String file=file(actor);object(file,"ORIGINAL","RETRY_WAIT");var response=client.send(actor,"GET","/admin/storage",null);assertEquals(200,response.statusCode());JsonObject data=client.json(response);assertEquals(10_000_000_000L,data.get("logicalCapacityBytes").getAsLong());assertEquals("UNVERIFIED",data.get("platformQuotaStatus").getAsString());assertEquals("BLOCKED",data.get("p0Acceptance").getAsString());assertFalse(data.get("autoCleanupEnabled").getAsBoolean());assertFalse(data.has("platformUsedBytes")&&!data.get("platformUsedBytes").isJsonNull());assertFalse(response.body().contains("fixture-sensitive-remote"));assertFalse(response.body().contains("password"));
    }
    @Test void paginationLocationAndErrorsNeverExposeCredentialsOrAbsolutePaths()throws Exception{
        var actor=client.actor("SUPER_ADMIN");String file=file(actor),object=object(file,"ORIGINAL","RETRY_WAIT");jdbc.update("UPDATE file_archive_jobs SET last_error='C:/fixture/private-token' WHERE object_id=?",object);var response=client.send(actor,"GET","/admin/storage/files/"+file+"/objects",null);assertEquals(200,response.statusCode());assertTrue(response.body().contains("REDACTED_ERROR"));assertTrue(response.body().contains("NOT_VERIFIED"));assertFalse(response.body().contains("private-token"));assertFalse(response.body().contains("fixture-sensitive-remote"));assertEquals(200,client.send(actor,"GET","/admin/storage/files?page=1&pageSize=1&state=ARCHIVING",null).statusCode());assertEquals(400,client.send(actor,"GET","/admin/storage/files?page=0",null).statusCode());assertEquals(400,client.send(actor,"GET","/admin/storage/files?state=DROP",null).statusCode());
    }
    @Test void expiredReceivingSessionsUseOneDerivedStateForFilteringAndProjection()throws Exception{
        var actor=client.actor("SUPER_ADMIN");String expired=file(actor),active=file(actor);
        jdbc.update("UPDATE files SET storage_state='RECEIVING' WHERE id IN (?,?)",expired,active);
        jdbc.update("INSERT INTO file_uploads(id,file_id,expires_at,part_count) VALUES (?,?,?,1)",expired,expired,java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(60)));
        jdbc.update("INSERT INTO file_uploads(id,file_id,expires_at,part_count) VALUES (?,?,?,1)",active,active,java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(3600)));

        var all=client.send(actor,"GET","/admin/storage/files?pageSize=100",null);assertEquals(200,all.statusCode());JsonObject allData=client.json(all);
        assertEquals("EXPIRED",listedState(allData,expired));assertEquals("RECEIVING",listedState(allData,active));
        var expiredPage=client.send(actor,"GET","/admin/storage/files?pageSize=100&state=EXPIRED",null);assertEquals(200,expiredPage.statusCode());assertTrue(listedIds(client.json(expiredPage)).contains(expired));assertFalse(listedIds(client.json(expiredPage)).contains(active));
        var receivingPage=client.send(actor,"GET","/admin/storage/files?pageSize=100&state=RECEIVING",null);assertEquals(200,receivingPage.statusCode());assertTrue(listedIds(client.json(receivingPage)).contains(active));assertFalse(listedIds(client.json(receivingPage)).contains(expired));
        assertEquals("RECEIVING",jdbc.queryForObject("SELECT storage_state FROM files WHERE id=?",String.class,expired));
    }
    private static String listedState(JsonObject page,String file){for(var item:page.getAsJsonArray("items")){JsonObject value=item.getAsJsonObject();if(file.equals(value.get("id").getAsString()))return value.get("state").getAsString();}fail("文件未出现在管理列表");return null;}
    private static Set<String> listedIds(JsonObject page){Set<String> result=new HashSet<>();for(var item:page.getAsJsonArray("items"))result.add(item.getAsJsonObject().get("id").getAsString());return result;}
    @Test void retryIsIdempotentOnlyTouchesRetryWaitAndNeverReplaysRunningOrDone()throws Exception{
        var actor=client.actor("SUPER_ADMIN");String file=file(actor),retry=object(file,"ORIGINAL","RETRY_WAIT"),running=object(file,"THUMBNAIL","RUNNING"),done=object(file,"PREVIEW","DONE");Map<String,Object> body=new HashMap<>(Map.of("expectedStorageVersion",1,"confirm",true,"reason","核实后重试失败对象","idempotencyKey",UUID.randomUUID().toString()));
        var first=client.send(actor,"POST","/admin/storage/files/"+file+"/retry",body);assertEquals(200,first.statusCode());assertEquals(1,client.json(first).get("queuedObjects").getAsInt());assertEquals("PENDING",state(retry));assertEquals("RUNNING",state(running));assertEquals("DONE",state(done));assertEquals(200,client.send(actor,"POST","/admin/storage/files/"+file+"/retry",body).statusCode());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM file_events WHERE file_id=? AND action='ARCHIVE_RETRY_REQUESTED'",Integer.class,file));body.put("reason","different");assertEquals(409,client.send(actor,"POST","/admin/storage/files/"+file+"/retry",body).statusCode());assertEquals("ARCHIVING",jdbc.queryForObject("SELECT storage_state FROM files WHERE id=?",String.class,file));
    }
    @Test void cleanupSimulationCannotAcceptClientSelfAttestationOrChangeFileState()throws Exception{
        var actor=client.actor("SUPER_ADMIN");String file=file(actor);jdbc.update("UPDATE files SET storage_state='NAS_VERIFIED' WHERE id=?",file);var response=client.send(actor,"POST","/admin/storage/cleanup-simulation",Map.of("incomingBytes",52_428_800,"p0Accepted",true,"nasOnline",true,"independentBackupRecoverable",true,"platformUsedBytes",0));assertEquals(200,response.statusCode());JsonObject result=client.json(response);assertFalse(result.get("executionEnabled").getAsBoolean());assertEquals("BLOCKED",result.get("status").getAsString());assertTrue(result.getAsJsonArray("blockers").toString().contains("INDEPENDENT_RESTORE_REQUIRED"));assertTrue(result.getAsJsonArray("fileIds").isEmpty());assertEquals("NAS_VERIFIED",jdbc.queryForObject("SELECT storage_state FROM files WHERE id=?",String.class,file));assertEquals(400,client.send(actor,"POST","/admin/storage/cleanup-simulation",Map.of("incomingBytes",52_428_801)).statusCode());
    }
    @Test void readOnlyStorageHistorySurvivesProjectSoftDeleteButRetryStillRequiresCurrentSuper()throws Exception{
        var actor=client.actor("SUPER_ADMIN");String file=file(actor);object(file,"ORIGINAL","RETRY_WAIT");jdbc.update("UPDATE projects SET deleted_at=UTC_TIMESTAMP(6) WHERE id=(SELECT project_id FROM files WHERE id=?)",file);var result=client.send(actor,"GET","/admin/storage/files?pageSize=100",null);assertEquals(200,result.statusCode());assertTrue(result.body().contains("\"deletedProject\":true"));assertEquals(200,client.send(actor,"GET","/admin/storage/files/"+file+"/objects",null).statusCode());jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?",actor.id());assertEquals(401,client.send(actor,"GET","/admin/storage",null).statusCode());
    }
}
