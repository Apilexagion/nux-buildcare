package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** 真实隔离MySQL/HTTP/持久卷；OAuth与微盘为明确替身，绝不代表外部接入验收。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({P0IntegrationIT.GatewayConfiguration.class,FileIntegrationIT.FixtureConfiguration.class})
class FileIntegrationIT {
    @Autowired JdbcTemplate jdbc;@Autowired Environment env;@Autowired FileService files;@Autowired FileStore store;@Autowired FileImages images;@Autowired TransactionTemplate tx;@Autowired FixtureWeDrive drive;
    static final Gson JSON=new Gson();static final Path STORAGE=storage();String base;byte[] png;
    record Actor(String id,String role,String external,HttpClient browser,String csrf){}
    static Path storage(){try{return Files.createTempDirectory("buildcare-files-it-");}catch(IOException ex){throw new IllegalStateException("文件测试暂存目录不可用");}}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){P0IntegrationIT.database(r);r.add("FILES_STORAGE_ROOT",()->STORAGE.toString());r.add("FILES_WORKER_ENABLED",()->"false");}
    @TestConfiguration(proxyBeanMethods=false)static class FixtureConfiguration{@Bean @Primary FixtureWeDrive fixtureWeDrive(){return new FixtureWeDrive();}}
    static class FixtureWeDrive implements WeDriveGateway{
        boolean enabled=true,unknown=false,mismatch=false;int uploads=0,verifies=0;
        public boolean configured(){return enabled;}public String upload(Path p,String name,long bytes,String sha){uploads++;if(unknown)throw new SafeWeDriveHttp.Failure("WEDRIVE_TRANSPORT_OR_RESPONSE_FAILED");try{assertEquals(bytes,Files.size(p));assertEquals(sha,FileStore.sha256(p));}catch(IOException ex){throw new IllegalStateException(ex);}return "fixture-remote-"+UUID.randomUUID();}
        public void verify(String id,long bytes,String sha){verifies++;if(mismatch)throw new SafeWeDriveHttp.Failure("WEDRIVE_READBACK_MISMATCH");}
        void reset(){enabled=true;unknown=false;mismatch=false;uploads=0;verifies=0;}
    }
    @BeforeEach void setup()throws Exception{assertEquals("nux_buildcare_test",jdbc.queryForObject("SELECT DATABASE()",String.class));drive.reset();jdbc.update("UPDATE file_capacity SET reserved_bytes=0,stored_bytes=0 WHERE id=1");base="http://localhost:"+env.getProperty("local.server.port")+"/api/v1";ByteArrayOutputStream out=new ByteArrayOutputStream();ImageIO.write(new BufferedImage(7,5,BufferedImage.TYPE_INT_RGB),"png",out);png=out.toByteArray();}
    @Test void httpUploadResumePartIdempotencyAndOnlyVerifiedReady()throws Exception{
        Actor manager=actor("PROJECT_MANAGER");String p=project(manager.id());JsonObject created=create(manager,p,"HIDDEN",png);String id=id(created);assertEquals(p,created.get("projectId").getAsString());assertEquals(2097152,created.get("partBytes").getAsInt());assertEquals(200,part(manager,id,1,png).statusCode());assertEquals(200,part(manager,id,1,png).statusCode());assertEquals(1,json(send(manager,"GET","/file-uploads/"+id,null)).getAsJsonArray("uploadedParts").size());assertEquals(202,send(manager,"POST","/file-uploads/"+id+"/complete",null).statusCode());assertEquals("TEMP_READY",state(id));assertArrayEquals(png,Files.readAllBytes(store.path(id,"original")));assertEquals(0,drive.uploads);files.transfer(id);assertEquals("WEDRIVE_READY",state(id));assertEquals(1,drive.uploads);assertEquals(1,drive.verifies);files.transfer(id);assertEquals(1,drive.uploads);
        HttpResponse<byte[]> content=manager.browser().send(HttpRequest.newBuilder(URI.create(base+"/files/"+id+"/content")).GET().build(),HttpResponse.BodyHandlers.ofByteArray());assertEquals(200,content.statusCode());assertArrayEquals(png,content.body());assertTrue(content.headers().firstValue("Cache-Control").orElse("").contains("no-store"));assertFalse(json(send(manager,"GET","/file-uploads/"+id,null)).toString().contains("fixture-remote"));
    }
    @Test void twoMiBPartsResumeOutOfOrderAndConflictingRetryPreservesOriginal()throws Exception{
        Actor manager=actor("PROJECT_MANAGER");String p=project(manager.id());BufferedImage noisy=new BufferedImage(1100,900,BufferedImage.TYPE_INT_RGB);Random random=new Random(19);for(int y=0;y<900;y++)for(int x=0;x<1100;x++)noisy.setRGB(x,y,random.nextInt());ByteArrayOutputStream out=new ByteArrayOutputStream();ImageIO.write(noisy,"png",out);byte[] data=out.toByteArray();assertTrue(data.length>2097152);String id=id(create(manager,p,"HIDDEN",data));assertEquals(409,send(manager,"POST","/file-uploads/"+id+"/complete",null).statusCode());assertEquals(200,part(manager,id,2,Arrays.copyOfRange(data,2097152,data.length)).statusCode());assertEquals(200,part(manager,id,1,Arrays.copyOf(data,2097152)).statusCode());byte[] altered=Arrays.copyOf(data,2097152);altered[0]^=1;assertEquals(409,part(manager,id,1,altered).statusCode());assertEquals(202,send(manager,"POST","/file-uploads/"+id+"/complete",null).statusCode());assertEquals(FileStoreTest.hash(data),FileStore.sha256(store.path(id,"original")));
    }
    @Test void concurrentSamePartRetryIsIdempotentAndHasOneAuditEvent()throws Exception{
        Actor a=actor("PROJECT_MANAGER");String id=id(create(a,project(a.id()),"HIDDEN",png));var pool=Executors.newFixedThreadPool(2);try{List<Callable<Integer>> jobs=List.of(()->part(a,id,1,png).statusCode(),()->part(a,id,1,png).statusCode());for(Future<Integer> future:pool.invokeAll(jobs))assertEquals(200,future.get());}finally{pool.shutdownNow();}assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM file_upload_parts WHERE upload_id=?",Integer.class,id));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM file_events WHERE file_id=? AND action='UPLOAD_PART_RECEIVED'",Integer.class,id));
    }
    @Test void missingRemoteConfigReturns503ButKeepsRecoverableOriginal()throws Exception{
        Actor a=actor("PROJECT_MANAGER");String id=id(create(a,project(a.id()),"HIDDEN",png));part(a,id,1,png);drive.enabled=false;assertEquals(503,send(a,"POST","/file-uploads/"+id+"/complete",null).statusCode());assertEquals("TEMP_READY",state(id));assertArrayEquals(png,Files.readAllBytes(store.path(id,"original")));assertEquals(200,send(a,"GET","/file-uploads/"+id,null).statusCode());assertEquals(503,send(a,"POST","/file-uploads/"+id+"/retry",null).statusCode());assertEquals(0,drive.uploads);
    }
    @Test void unknownRemoteWriteRequiresRecoveryAndNeverBlindlyReplays()throws Exception{
        Actor a=actor("PROJECT_MANAGER");String id=localReady(a,project(a.id()),"HIDDEN");drive.unknown=true;files.transfer(id);assertEquals("RECOVERY_REQUIRED",state(id));assertEquals(409,send(a,"POST","/file-uploads/"+id+"/retry",null).statusCode());assertEquals(409,send(a,"POST","/file-uploads/"+id+"/cancel",null).statusCode());files.transfer(id);assertEquals(1,drive.uploads);assertEquals(0,drive.verifies);assertArrayEquals(png,Files.readAllBytes(store.path(id,"original")));assertEquals(png.length,jdbc.queryForObject("SELECT reserved_bytes FROM file_capacity WHERE id=1",Long.class));
    }
    @Test void mismatchReadbackRetriesOnlyReadOfKnownRemoteId()throws Exception{
        Actor a=actor("PROJECT_MANAGER");String id=localReady(a,project(a.id()),"HIDDEN");drive.mismatch=true;files.transfer(id);assertEquals("VERIFYING",state(id));assertEquals(1,drive.uploads);assertEquals(png.length,jdbc.queryForObject("SELECT reserved_bytes FROM file_capacity WHERE id=1",Long.class));drive.mismatch=false;assertEquals(202,send(a,"POST","/file-uploads/"+id+"/retry",null).statusCode());files.transfer(id);assertEquals("WEDRIVE_READY",state(id));assertEquals(1,drive.uploads);assertEquals(2,drive.verifies);assertEquals(0,jdbc.queryForObject("SELECT reserved_bytes FROM file_capacity WHERE id=1",Long.class));assertEquals(png.length,jdbc.queryForObject("SELECT stored_bytes FROM file_capacity WHERE id=1",Long.class));
    }
    @Test void cancellationRetainsFilesAndHistoryAndReleasesReservationOnlyOnce()throws Exception{
        Actor a=actor("PROJECT_MANAGER");String id=localReady(a,project(a.id()),"HIDDEN");assertEquals(200,send(a,"POST","/file-uploads/"+id+"/cancel",null).statusCode());assertEquals(200,send(a,"POST","/file-uploads/"+id+"/cancel",null).statusCode());assertEquals("CANCELLED",state(id));assertTrue(Files.exists(store.path(id,"original")));assertTrue(Files.exists(store.path(id,"part-1")));assertEquals(0,jdbc.queryForObject("SELECT reserved_bytes FROM file_capacity WHERE id=1",Long.class));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM file_events WHERE file_id=? AND action='UPLOAD_CANCELLED_RETAINED'",Integer.class,id));files.transfer(id);assertEquals(0,drive.uploads);
    }
    @Test void identityProjectRoleCsrfAndImmediateRevocationAreRechecked()throws Exception{
        Actor pm=actor("PROJECT_MANAGER"),other=actor("PROJECT_MANAGER"),worker=actor("WORKER"),customer=actor("CUSTOMER"),reviewer=actor("AFTERSALES_REVIEWER");String p=project(pm.id());member(p,worker);member(p,customer);member(p,other);member(p,reviewer);String id=id(create(pm,p,"HIDDEN",png));assertEquals(403,send(other,"GET","/file-uploads/"+id,null).statusCode());assertEquals(403,createResponse(other,p,"RECTIFICATION_BEFORE",png).statusCode());assertEquals(403,createResponse(customer,p,"HIDDEN",png).statusCode());assertEquals(403,createResponse(reviewer,p,"RECTIFICATION_BEFORE",png).statusCode());assertEquals(201,createResponse(worker,p,"HIDDEN",png).statusCode());assertEquals(403,createResponse(worker,p,"RECTIFICATION_AFTER",png).statusCode());
        HttpRequest noCsrf=HttpRequest.newBuilder(URI.create(base+"/file-uploads/"+id+"/complete")).POST(HttpRequest.BodyPublishers.noBody()).build();assertEquals(403,pm.browser().send(noCsrf,HttpResponse.BodyHandlers.ofString()).statusCode());jdbc.update("UPDATE projects SET manager_id=? WHERE id=?",other.id(),p);assertEquals(403,send(pm,"GET","/file-uploads/"+id,null).statusCode());
        jdbc.update("UPDATE p0_users SET role='PROJECT_MANAGER' WHERE id=?",worker.id());Actor relogged=login(worker.id(),"PROJECT_MANAGER",worker.external());assertEquals(403,createResponse(relogged,p,"RECTIFICATION_BEFORE",png).statusCode());assertEquals(401,createResponse(worker,p,"RECTIFICATION_BEFORE",png).statusCode());
    }
    @Test void associationRequiresRealActiveResourceSameProjectOwnerPurposeAndReady()throws Exception{
        Actor pm=actor("PROJECT_MANAGER"),worker=actor("WORKER");String p=project(pm.id());member(p,worker);String id=localReady(pm,p,"HIDDEN"),resource=hidden(p,pm.id(),id);assertThrows(IllegalStateException.class,()->files.associate(context(pm),p,"HIDDEN",resource,"HIDDEN",List.of(id)));assertCode("FILE_NOT_ASSOCIABLE",()->associate(pm,p,resource,id));files.transfer(id);assertCode("FILE_NOT_ASSOCIABLE",()->associate(worker,p,resource,id));assertEquals(1,associate(pm,p,resource,id).size());assertEquals(1,associate(pm,p,resource,id).size());assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM file_links WHERE file_id=?",Integer.class,id));
        assertEquals(200,send(worker,"GET","/files/"+id+"/content",null).statusCode());String another=hidden(p,pm.id(),UUID.randomUUID().toString());assertCode("FILE_ALREADY_LINKED",()->associate(pm,p,another,id));jdbc.update("UPDATE hidden_records SET deleted_at=NOW() WHERE id=?",resource);assertEquals(403,send(pm,"GET","/files/"+id+"/content",null).statusCode());
    }
    @Test void crossProjectResourceAndUnlinkedOtherPersonsFileStayPrivate()throws Exception{
        Actor pm=actor("PROJECT_MANAGER"),worker=actor("WORKER"),other=actor("PROJECT_MANAGER");String p=project(pm.id()),q=project(other.id());member(p,worker);String id=localReady(pm,p,"HIDDEN");files.transfer(id);assertEquals(403,send(worker,"GET","/files/"+id+"/content",null).statusCode());String foreign=hidden(q,other.id(),UUID.randomUUID().toString());assertCode("FILE_RESOURCE_UNAVAILABLE",()->associate(pm,p,foreign,id));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM file_links WHERE file_id=?",Integer.class,id));
    }
    @Test void budgetAcceptsExactLimitButBlocksOverflowAndAuditCannotBeChanged()throws Exception{
        Actor a=actor("PROJECT_MANAGER");String p=project(a.id());jdbc.update("UPDATE file_capacity SET stored_bytes=? WHERE id=1",10000000000L-png.length);String id=id(create(a,p,"HIDDEN",png));assertEquals(507,createResponse(a,p,"HIDDEN",png).statusCode());long event=jdbc.queryForObject("SELECT MAX(id) FROM file_events WHERE file_id=?",Long.class,id);assertThrows(DataAccessException.class,()->jdbc.update("UPDATE file_events SET action='TAMPERED' WHERE id=?",event));assertThrows(DataAccessException.class,()->jdbc.update("DELETE FROM file_events WHERE id=?",event));
    }
    @Test void expiredSessionAndInvalidImageCannotBecomeReadyOrLoseEvidence()throws Exception{
        Actor a=actor("PROJECT_MANAGER");String p=project(a.id()),expired=id(create(a,p,"HIDDEN",png));jdbc.update("UPDATE file_uploads SET expires_at=? WHERE id=?",Timestamp.from(Instant.now().minusSeconds(1)),expired);assertEquals("EXPIRED",json(send(a,"GET","/file-uploads/"+expired,null)).get("state").getAsString());assertEquals(410,part(a,expired,1,png).statusCode());byte[] fake="not-an-image".getBytes();String id=id(create(a,p,"HIDDEN",fake));assertEquals(200,part(a,id,1,fake).statusCode());assertEquals(415,send(a,"POST","/file-uploads/"+id+"/complete",null).statusCode());assertEquals("RECEIVING",state(id));assertTrue(Files.exists(store.path(id,"part-1")));assertEquals(0,drive.uploads);
    }
    @Test void disabledUploaderCannotStartQueuedRemoteWork()throws Exception{
        Actor a=actor("PROJECT_MANAGER");String id=localReady(a,project(a.id()),"HIDDEN");jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?",a.id());files.transfer(id);assertEquals(0,drive.uploads);assertEquals("RECOVERY_REQUIRED",jdbc.queryForObject("SELECT job_state FROM file_transfer_jobs WHERE file_id=?",String.class,id));assertEquals(401,send(a,"GET","/file-uploads/"+id,null).statusCode());
    }
    @Test void expiredLeasesRequireRecoveryOrReadOnlyVerificationButNeverReupload()throws Exception{
        Actor a=actor("PROJECT_MANAGER");String p=project(a.id()),unknown=localReady(a,p,"HIDDEN"),known=localReady(a,p,"HIDDEN");for(String id:List.of(unknown,known)){jdbc.update("UPDATE files SET storage_state='UPLOADING' WHERE id=?",id);jdbc.update("UPDATE file_transfer_jobs SET job_state='RUNNING',lease_until=? WHERE file_id=?",Timestamp.from(Instant.now().minusSeconds(1)),id);}jdbc.update("UPDATE files SET wedrive_file_id='fixture-existing-id' WHERE id=?",known);files.recoverInterrupted();assertEquals("RECOVERY_REQUIRED",state(unknown));assertEquals("VERIFYING",state(known));files.transfer(unknown);files.transfer(known);assertEquals(0,drive.uploads);assertEquals(1,drive.verifies);assertEquals("WEDRIVE_READY",state(known));assertEquals("RECOVERY_REQUIRED",state(unknown));
    }
    @Test void actualAftersaleFilesReviewScopeAndTransactionalOutboxAreConnected()throws Exception{
        Actor pm=actor("PROJECT_MANAGER"),worker=actor("WORKER"),reviewer=actor("AFTERSALES_REVIEWER"),admin=actor("ADMIN");String p=project(pm.id());member(p,worker);
        String before=localReady(worker,p,"AFTERSALE_BEFORE");files.transfer(before);
        var created=send(worker,"POST","/projects/"+p+"/aftersales",Map.of("title","真实文件售后","area","一层","description","门锁损坏","beforeFileIds",List.of(before),"idempotencyKey",UUID.randomUUID().toString()));assertEquals(201,created.statusCode());JsonObject detail=json(created);String record=id(detail);
        assertEquals(403,send(reviewer,"GET","/files/"+before+"/content",null).statusCode());assertEquals(403,send(reviewer,"GET","/projects/"+p,null).statusCode());assertEquals(403,createResponse(reviewer,p,"AFTERSALE_BEFORE",png).statusCode());assertEquals(403,createResponse(worker,p,"AFTERSALE_AFTER",png).statusCode());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM work_todos WHERE resource_type='AFTERSALE' AND resource_id=? AND assignee_user_id=? AND kind='WORK' AND status='PENDING'",Integer.class,record,pm.id()));
        String after=localReady(pm,p,"AFTERSALE_AFTER");files.transfer(after);var submitted=send(pm,"POST","/aftersales/"+record+"/submissions",Map.of("cause","磨损","method","更换锁芯","result","开闭正常","afterFileIds",List.of(after),"expectedVersion",detail.get("version").getAsLong(),"idempotencyKey",UUID.randomUUID().toString()));assertEquals(200,submitted.statusCode());detail=json(submitted);
        assertEquals(200,send(reviewer,"GET","/files/"+before+"/content",null).statusCode());assertEquals(200,send(reviewer,"GET","/files/"+after+"/content",null).statusCode());assertEquals(200,send(reviewer,"GET","/aftersale-review-center/"+record,null).statusCode());assertEquals(403,send(reviewer,"GET","/aftersales/"+record,null).statusCode());assertEquals(403,send(reviewer,"GET","/file-uploads/"+before,null).statusCode());
        String unlinked=localReady(pm,p,"AFTERSALE_BEFORE");files.transfer(unlinked);assertEquals(403,send(reviewer,"GET","/files/"+unlinked+"/content",null).statusCode());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM work_todos WHERE resource_type='AFTERSALE' AND resource_id=? AND assignee_user_id=? AND kind='REVIEW' AND status='PENDING'",Integer.class,record,reviewer.id()));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM work_todos WHERE resource_type='AFTERSALE' AND resource_id=? AND assignee_user_id=? AND kind='REVIEW'",Integer.class,record,admin.id()));
        Map<String,Object> review=Map.of("submissionId",detail.get("latestSubmissionId").getAsString(),"decision","APPROVE","expectedVersion",detail.get("version").getAsLong(),"idempotencyKey",UUID.randomUUID().toString());assertEquals(403,send(admin,"POST","/aftersales/"+record+"/reviews",review).statusCode());assertEquals(200,send(reviewer,"POST","/aftersales/"+record+"/reviews",review).statusCode());assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM work_todos WHERE resource_type='AFTERSALE' AND resource_id=? AND status='PENDING'",Integer.class,record));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM notification_outbox o JOIN business_events e ON e.id=o.event_id WHERE e.resource_id=? AND o.status='SENT'",Integer.class,record));
        jdbc.update("UPDATE aftersales SET deleted_at=CURRENT_TIMESTAMP(6) WHERE id=?",record);assertEquals(403,send(reviewer,"GET","/files/"+before+"/content",null).statusCode());assertArrayEquals(png,Files.readAllBytes(store.path(before,"original")));
    }
    @Test void superRetainUsesExactExistingLinkAndNeverChangesOwnershipOrOriginal()throws Exception{
        Actor worker=actor("WORKER"),pm=actor("PROJECT_MANAGER"),superAdmin=actor("SUPER_ADMIN"),admin=actor("ADMIN");String p=project(pm.id());member(p,worker);String original=localReady(worker,p,"HIDDEN");files.transfer(original);String record=hidden(p,worker.id(),original);associate(worker,p,record,original);
        assertThrows(IllegalStateException.class,()->files.retain(context(superAdmin),p,"HIDDEN",record,"HIDDEN",List.of(original)));
        assertEquals(1,tx.execute(s->files.retain(context(superAdmin),p,"HIDDEN",record,"HIDDEN",List.of(original))).size());
        assertEquals(403,assertThrows(ApiException.class,()->tx.execute(s->files.retain(context(admin),p,"HIDDEN",record,"HIDDEN",List.of(original)))).status());
        String foreignFile=localReady(worker,p,"HIDDEN");files.transfer(foreignFile);String foreign=hidden(p,worker.id(),foreignFile);assertEquals(403,assertThrows(ApiException.class,()->tx.execute(s->files.retain(context(superAdmin),p,"HIDDEN",foreign,"HIDDEN",List.of(original)))).status());
        String other=project(pm.id());assertEquals(403,assertThrows(ApiException.class,()->tx.execute(s->files.retain(context(superAdmin),other,"HIDDEN",record,"HIDDEN",List.of(original)))).status());
        assertEquals(worker.id(),jdbc.queryForObject("SELECT uploader_id FROM files WHERE id=?",String.class,original));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM file_links WHERE file_id=?",Integer.class,original));assertArrayEquals(png,Files.readAllBytes(store.path(original,"original")));
        jdbc.update("UPDATE hidden_records SET deleted_at=CURRENT_TIMESTAMP(6) WHERE id=?",record);assertEquals(403,assertThrows(ApiException.class,()->tx.execute(s->files.retain(context(superAdmin),p,"HIDDEN",record,"HIDDEN",List.of(original)))).status());
    }
    @Test void deletedParentBlocksOriginalUploadRetainAndQueuedRemoteWorkWithoutDeletingBytes()throws Exception{
        Actor pm=actor("PROJECT_MANAGER"),superAdmin=actor("SUPER_ADMIN");String p=project(pm.id()),original=localReady(pm,p,"HIDDEN");files.transfer(original);String record=hidden(p,pm.id(),original);associate(pm,p,record,original);String queued=localReady(pm,p,"HIDDEN");int previous=drive.uploads;
        jdbc.update("UPDATE projects SET deleted_at=CURRENT_TIMESTAMP(6) WHERE id=?",p);
        assertEquals(403,send(pm,"GET","/files/"+original+"/content",null).statusCode());assertEquals(403,send(superAdmin,"GET","/files/"+original+"/content",null).statusCode());assertEquals(403,send(pm,"GET","/file-uploads/"+queued,null).statusCode());assertEquals(403,createResponse(pm,p,"HIDDEN",png).statusCode());
        assertEquals(403,assertThrows(ApiException.class,()->tx.execute(s->files.retain(context(superAdmin),p,"HIDDEN",record,"HIDDEN",List.of(original)))).status());
        files.transfer(queued);assertEquals(previous,drive.uploads);assertEquals("RECOVERY_REQUIRED",jdbc.queryForObject("SELECT job_state FROM file_transfer_jobs WHERE file_id=?",String.class,queued));assertArrayEquals(png,Files.readAllBytes(store.path(queued,"original")));assertArrayEquals(png,Files.readAllBytes(store.path(original,"original")));
    }
    String state(String id){return jdbc.queryForObject("SELECT storage_state FROM files WHERE id=?",String.class,id);}
    void member(String p,Actor a){jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)",p,a.id());}
    String project(String manager){String id=UUID.randomUUID().toString();jdbc.update("INSERT INTO projects(id,name,manager_id,status) VALUES (?,'文件隔离测试',?,'PREPARING')",id,manager);return id;}
    String hidden(String p,String uploader,String file){String id=UUID.randomUUID().toString();jdbc.update("INSERT INTO hidden_records(id,project_id,uploader_id,description,file_id) VALUES (?,?,?,'隔离证据',?)",id,p,uploader,file);return id;}
    List<BusinessFiles.FileView> associate(Actor a,String p,String resource,String file){return tx.execute(s->files.associate(context(a),p,"HIDDEN",resource,"HIDDEN",List.of(file)));}
    AuthService.AuthContext context(Actor a){long v=jdbc.queryForObject("SELECT permission_version FROM p0_users WHERE id=?",Long.class,a.id());return new AuthService.AuthContext(new AuthService.SessionIdentity(Provider.WECOM,"test-corp",a.external(),a.id(),v),new IdentityStore.User(a.id(),"文件测试",a.role(),"ACTIVE",v));}
    void assertCode(String expected,org.junit.jupiter.api.function.Executable work){assertEquals(expected,assertThrows(ApiException.class,work).code());}
    String localReady(Actor a,String p,String purpose)throws Exception{String id=id(create(a,p,purpose,png));assertEquals(200,part(a,id,1,png).statusCode());assertEquals(202,send(a,"POST","/file-uploads/"+id+"/complete",null).statusCode());return id;}
    JsonObject create(Actor a,String p,String purpose,byte[] data)throws Exception{var r=createResponse(a,p,purpose,data);assertEquals(201,r.statusCode(),"上传初始化失败，不打印会话或凭据");return json(r);}
    HttpResponse<String> createResponse(Actor a,String p,String purpose,byte[] data)throws Exception{return send(a,"POST","/projects/"+p+"/file-uploads",Map.of("purpose",purpose,"fileName","测试原图.png","mediaType","image/png","bytes",data.length,"sha256",FileStoreTest.hash(data)));}
    HttpResponse<String> part(Actor a,String id,int index,byte[] data)throws Exception{return a.browser().send(HttpRequest.newBuilder(URI.create(base+"/file-uploads/"+id+"/parts/"+index)).header("Content-Type","application/octet-stream").header("X-CSRF-Token",a.csrf()).header("X-Part-SHA256",FileStoreTest.hash(data)).PUT(HttpRequest.BodyPublishers.ofByteArray(data)).build(),HttpResponse.BodyHandlers.ofString());}
    Actor actor(String role)throws Exception{String id=UUID.randomUUID().toString(),external="file-fixture-"+UUID.randomUUID();jdbc.update("INSERT INTO p0_users(id,display_name,role,status,preferred_provider) VALUES (?,'文件测试',?,'ACTIVE','wecom')",id,role);jdbc.update("INSERT INTO p0_user_identities(id,user_id,provider,tenant_key,external_id) VALUES (?,?,'wecom','test-corp',?)",UUID.randomUUID().toString(),id,external);return login(id,role,external);}
    Actor login(String id,String role,String external)throws Exception{HttpClient browser=HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).followRedirects(HttpClient.Redirect.NEVER).build();Actor pending=new Actor(id,role,external,browser,null);JsonObject auth=json(send(pending,"GET","/auth/wecom/authorize",null));String state=null;for(String field:URI.create(auth.get("authorizationUrl").getAsString()).getRawQuery().split("&"))if(field.startsWith("state="))state=URLDecoder.decode(field.substring(6),StandardCharsets.UTF_8);assertNotNull(state);assertEquals(302,send(pending,"GET","/auth/wecom/callback?code="+external+"&state="+state,null).statusCode());String csrf=json(send(pending,"GET","/me",null)).get("csrfToken").getAsString();return new Actor(id,role,external,browser,csrf);}
    HttpResponse<String> send(Actor a,String method,String path,Object data)throws Exception{HttpRequest.Builder r=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(20));if(a.csrf()!=null)r.header("X-CSRF-Token",a.csrf());if(data!=null)r.header("Content-Type","application/json");return a.browser().send(r.method(method,data==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(JSON.toJson(data))).build(),HttpResponse.BodyHandlers.ofString());}
    String id(JsonObject o){return o.get("id").getAsString();}JsonObject json(HttpResponse<String> r){return JsonParser.parseString(r.body()).getAsJsonObject();}
}
