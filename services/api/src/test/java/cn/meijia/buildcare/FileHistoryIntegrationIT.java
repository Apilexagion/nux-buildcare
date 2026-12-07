package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** Dedicated real MySQL/HTTP; trusted NAS provider is an explicit state-machine fixture, never real NAS acceptance. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({P0IntegrationIT.GatewayConfiguration.class,FileIntegrationIT.FixtureConfiguration.class,FileHistoryIntegrationIT.HistoryFixtureConfiguration.class})
class FileHistoryIntegrationIT {
    @Autowired JdbcTemplate jdbc;@Autowired Environment env;@Autowired FileService files;@Autowired FileStore store;@Autowired FileImages images;@Autowired TransactionTemplate tx;
    @Autowired FileIntegrationIT.FixtureWeDrive drive;@Autowired HistoryFixture history;
    FileIntegrationIT h;
    static final Path STORAGE=FileIntegrationIT.storage();
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){P0IntegrationIT.database(r);r.add("FILES_STORAGE_ROOT",()->STORAGE.toString());r.add("FILES_WORKER_ENABLED",()->"false");}
    @TestConfiguration(proxyBeanMethods=false)static class HistoryFixtureConfiguration{@Bean @Primary HistoryFixture historyFixture(){return new HistoryFixture();}}
    static class HistoryFixture implements NasHistoryProvider{
        final Map<String,byte[]> contents=new HashMap<>();final AtomicInteger opens=new AtomicInteger(),closes=new AtomicInteger();String mode="GOOD";
        public NasArchiveStore.VerifiedRead open(NasArchiveStore.ArchiveSpec spec,String manifest,String manifestSha)throws IOException{
            opens.incrementAndGet();if("OFFLINE".equals(mode))throw new IOException("private NAS path or mount detail");
            var returned="SPEC".equals(mode)?new NasArchiveStore.ArchiveSpec(UUID.randomUUID().toString(),spec.projectId(),1,spec.bytes(),spec.sha256()):spec;
            var receipt=new NasArchiveStore.ArchiveReceipt(returned,spec.fileId().substring(0,2)+"/"+spec.fileId()+"-v1.blob","MANIFEST".equals(mode)?"private/path":manifest,"HASH".equals(mode)?"c".repeat(64):manifestSha,"FALSE".equals(mode)?NasArchiveStore.StorageKind.LOCAL_FIXTURE_UNVERIFIED:NasArchiveStore.StorageKind.NAS_NETWORK_MOUNT,!"FALSE".equals(mode),"FINGERPRINT".equals(mode)?"c".repeat(64):"a".repeat(64),Instant.now().toString(),true);
            byte[] bytes=contents.get(spec.fileId());String activeMode=mode;
            InputStream body=new ByteArrayInputStream(bytes){boolean closed;@Override public synchronized int read(byte[] b,int o,int n){if("READ_FAILURE".equals(activeMode))throw new java.io.UncheckedIOException(new IOException("private-path"));return super.read(b,o,n);}@Override public void close(){if(!closed){closed=true;closes.incrementAndGet();}}};
            if("IO_FAILURE".equals(mode))body=new InputStream(){boolean closed;public int read()throws IOException{throw new IOException("private-path");}public int read(byte[] b,int o,int n)throws IOException{throw new IOException("private-path");}public void close(){if(!closed){closed=true;closes.incrementAndGet();}}};
            return new NasArchiveStore.VerifiedRead(receipt,body);
        }
        void reset(){contents.clear();opens.set(0);closes.set(0);mode="GOOD";}
    }
    @BeforeEach void setup()throws Exception{
        h=new FileIntegrationIT();h.jdbc=jdbc;h.env=env;h.files=files;h.store=store;h.images=images;h.tx=tx;h.drive=drive;h.setup();history.reset();
    }
    @Test void ordinaryOriginalAndLocalDerivativeRemainReadableWithoutNas()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");
        assertArrayEquals(h.png,content(pm,id,"original").body());byte[] thumbnail={9,7,5};Files.write(store.path(id,"thumbnail.jpg"),thumbnail);jdbc.update("UPDATE files SET thumbnail_ready=TRUE WHERE id=?",id);
        assertArrayEquals(thumbnail,content(pm,id,"thumbnail").body());assertEquals(0,history.opens.get());
    }
    @Test void localOriginalResponseUsesAlreadyVerifiedHandleAcrossPathReplacement()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");
        try(var opened=files.content(h.context(pm),id,"original")){Path path=store.path(id,"original");Files.move(path,path.resolveSibling("retained-original"));Files.write(path,new byte[h.png.length]);assertArrayEquals(h.png,opened.body().readAllBytes());}
    }
    @Test void corruptedLocalOriginalFailsClosedWithoutOpeningNas()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");Files.write(store.path(id,"original"),new byte[h.png.length]);assertEquals(503,content(pm,id,"original").statusCode());assertEquals(0,history.opens.get());
    }
    @Test void exactThreeVariantReceiptsUseIndependentAuthoritativeObjectsAndCloseOnHttpCompletion()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED");byte[] thumbnail={1,2,3},preview={4,5,6,7};archive(id,p,"THUMBNAIL",thumbnail,"NAS_VERIFIED");archive(id,p,"PREVIEW",preview,"NAS_VERIFIED");jdbc.update("UPDATE files SET thumbnail_ready=TRUE,preview_ready=TRUE WHERE id=?",id);
        for(var entry:Map.of("original",h.png,"thumbnail",thumbnail,"preview",preview).entrySet()){var response=content(pm,id,entry.getKey());assertEquals(200,response.statusCode());assertArrayEquals(entry.getValue(),response.body());assertEquals(entry.getValue().length,Long.parseLong(response.headers().firstValue("Content-Length").orElseThrow()));assertTrue(response.headers().firstValue("Cache-Control").orElse("").contains("no-store"));}
        assertEquals(3,history.opens.get());assertEquals(3,history.closes.get());
    }
    @Test void wedriveRemovedAlwaysRequiresVerifiedNasEvenWhenLocalOriginalExists()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");jdbc.update("UPDATE files SET storage_state='WEDRIVE_REMOVED' WHERE id=?",id);assertEquals(503,content(pm,id,"original").statusCode());assertTrue(Files.exists(store.path(id,"original")));
        archive(id,p,"ORIGINAL",h.png,"WEDRIVE_REMOVED");FileContentResolver absent=new FileContentResolver(jdbc,store,(NasHistoryProvider)null);assertEquals("NAS_HISTORY_NOT_CONFIGURED",assertThrows(ApiException.class,()->absent.open(id,p,"original")).code());
        history.mode="OFFLINE";var response=content(pm,id,"original");assertEquals(503,response.statusCode());assertFalse(new String(response.body()).contains("private"));
    }
    @Test void aLocalFixtureFalseReceiptIsRejectedAndClosed()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED");history.mode="FALSE";assertEquals(503,content(pm,id,"original").statusCode());assertEquals(1,history.closes.get());
    }
    @Test void providerSpecManifestHashAndMountFingerprintMustAllMatchCurrentReceipt()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED");
        for(String mode:List.of("SPEC","MANIFEST","HASH","FINGERPRINT")){history.mode=mode;assertEquals(503,content(pm,id,"original").statusCode(),mode);}assertEquals(4,history.opens.get());assertEquals(4,history.closes.get());
    }
    @Test void databaseCrossFileReceiptAndProjectMismatchAreRejectedBeforeProviderIo()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN"),other=h.localReady(pm,p,"HIDDEN");String object=archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED"),second=archive(other,p,"ORIGINAL",h.png,"NAS_VERIFIED");
        jdbc.update("UPDATE file_archive_objects a JOIN file_archive_objects b ON b.id=? SET a.receipt_id=b.receipt_id WHERE a.id=?",second,object);assertEquals(503,content(pm,id,"original").statusCode());
        jdbc.update("UPDATE file_archive_objects SET project_id=? WHERE id=?",UUID.randomUUID().toString(),second);assertEquals(503,content(pm,other,"original").statusCode());assertEquals(0,history.opens.get());
    }
    @Test void wrongVariantReceiptCannotServeOriginalAndAbsentVariantCannotFallback()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");String original=archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED"),thumbnail=archive(id,p,"THUMBNAIL",new byte[]{2},"NAS_VERIFIED");
        jdbc.update("UPDATE file_archive_objects a JOIN file_archive_objects b ON b.id=? SET a.receipt_id=b.receipt_id WHERE a.id=?",thumbnail,original);assertEquals(503,content(pm,id,"original").statusCode());jdbc.update("UPDATE files SET preview_ready=TRUE WHERE id=?",id);Files.write(store.path(id,"preview.jpg"),new byte[]{3});assertEquals(503,content(pm,id,"preview").statusCode());assertEquals(0,history.opens.get());
    }
    @Test void archiveObjectOriginalSizeAndHashCannotDisagreeWithFilesAuthority()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");String object=archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED");jdbc.update("UPDATE file_archive_objects SET sha256=? WHERE id=?","0".repeat(64),object);assertEquals(503,content(pm,id,"original").statusCode());assertEquals(0,history.opens.get());
    }
    @Test void ownerIsStillDeniedAfterMembershipRemovalManagerTransferOrRoleChange()throws Exception{
        FileIntegrationIT.Actor pm=h.actor("PROJECT_MANAGER"),worker=h.actor("WORKER"),next=h.actor("PROJECT_MANAGER");String p=h.project(pm.id());h.member(p,worker);String id=h.localReady(worker,p,"HIDDEN"),record=h.hidden(p,worker.id(),id);files.transfer(id);h.associate(worker,p,record,id);archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED");
        jdbc.update("DELETE FROM project_members WHERE project_id=? AND user_id=?",p,worker.id());assertEquals(403,content(worker,id,"original").statusCode());
        jdbc.update("UPDATE projects SET manager_id=? WHERE id=?",next.id(),p);h.member(p,pm);assertEquals(403,content(pm,id,"original").statusCode());
        jdbc.update("UPDATE p0_users SET role='PROJECT_MANAGER' WHERE id=?",worker.id());h.member(p,worker);var relogged=h.login(worker.id(),"PROJECT_MANAGER",worker.external());assertEquals(403,content(relogged,id,"original").statusCode());assertEquals(0,history.opens.get());
    }
    @Test void unlinkedOtherUploaderAndCrossProjectFilesRemainPrivateBeforeNasIo()throws Exception{
        FileIntegrationIT.Actor pm=h.actor("PROJECT_MANAGER"),worker=h.actor("WORKER"),other=h.actor("PROJECT_MANAGER");String p=h.project(pm.id());h.member(p,worker);String id=h.localReady(pm,p,"HIDDEN");archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED");assertEquals(403,content(worker,id,"original").statusCode());assertEquals(403,content(other,id,"original").statusCode());assertEquals(0,history.opens.get());
    }
    @Test void deletedAggregateOrParentRemainsDeniedEvenForSuperBeforeNasIo()throws Exception{
        FileIntegrationIT.Actor pm=h.actor("PROJECT_MANAGER"),superAdmin=h.actor("SUPER_ADMIN");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");files.transfer(id);String resource=h.hidden(p,pm.id(),id);h.associate(pm,p,resource,id);archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED");jdbc.update("UPDATE hidden_records SET deleted_at=NOW() WHERE id=?",resource);assertEquals(403,content(superAdmin,id,"original").statusCode());
        String second=h.localReady(pm,p,"HIDDEN");archive(second,p,"ORIGINAL",h.png,"NAS_VERIFIED");jdbc.update("UPDATE projects SET deleted_at=NOW() WHERE id=?",p);assertEquals(403,content(superAdmin,second,"original").statusCode());assertEquals(0,history.opens.get());
    }
    @Test void reviewerKeepsExactSubmittedAftersaleOnlyProjectionBeforeNasIo()throws Exception{
        FileIntegrationIT.Actor pm=h.actor("PROJECT_MANAGER"),reviewer=h.actor("AFTERSALES_REVIEWER");String p=h.project(pm.id()),before=h.localReady(pm,p,"AFTERSALE_BEFORE");files.transfer(before);
        var created=h.send(pm,"POST","/projects/"+p+"/aftersales",Map.of("title","历史读取","area","一层","description","维修","beforeFileIds",List.of(before),"idempotencyKey",UUID.randomUUID().toString()));assertEquals(201,created.statusCode());var detail=h.json(created);String resource=h.id(detail);archive(before,p,"ORIGINAL",h.png,"NAS_VERIFIED");assertEquals(403,content(reviewer,before,"original").statusCode());assertEquals(0,history.opens.get());
        String after=h.localReady(pm,p,"AFTERSALE_AFTER");files.transfer(after);assertEquals(200,h.send(pm,"POST","/aftersales/"+resource+"/submissions",Map.of("cause","磨损","method","修理","result","恢复","afterFileIds",List.of(after),"expectedVersion",detail.get("version").getAsLong(),"idempotencyKey",UUID.randomUUID().toString())).statusCode());
        assertEquals(200,content(reviewer,before,"original").statusCode());assertEquals(1,history.opens.get());assertEquals(1,history.closes.get());assertEquals(403,h.send(reviewer,"GET","/projects/"+p,null).statusCode());
        jdbc.update("UPDATE aftersales SET deleted_at=NOW() WHERE id=?",resource);assertEquals(403,content(reviewer,before,"original").statusCode());assertEquals(1,history.opens.get());
    }
    @Test void currentIdentityRevocationInvalidatesHistoryBeforeOpeningProvider()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED");jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?",pm.id());assertEquals(401,content(pm,id,"original").statusCode());assertEquals(0,history.opens.get());
    }
    @Test void streamCloseIsIdempotentAndReadFailureClosesWithoutExposingNasDetail()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED");var opened=files.content(h.context(pm),id,"original");assertArrayEquals(Arrays.copyOf(h.png,3),opened.body().readNBytes(3));opened.close();opened.close();assertEquals(1,history.closes.get());
        history.mode="IO_FAILURE";var broken=files.content(h.context(pm),id,"original");var error=assertThrows(IOException.class,()->broken.body().read());assertEquals("FILE_HISTORY_READ_FAILED",error.getMessage());assertNull(error.getCause());broken.close();assertEquals(2,history.closes.get());
    }
    @Test void databaseReceiptKeysCannotEscapeCanonicalObjectOrManifestNamespace()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");String object=archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED"),originalReceipt=jdbc.queryForObject("SELECT receipt_id FROM file_archive_objects WHERE id=?",String.class,object);
        String prefix=object.substring(0,2)+"/"+object+"-v1";
        for(String[] keys:List.of(new String[]{"../private",prefix+".manifest-"+UUID.randomUUID()+"-verified.json"},new String[]{prefix+".blob","../private"})){
            String receipt=UUID.randomUUID().toString();jdbc.update("INSERT INTO file_archive_receipts(id,object_id,file_id,project_id,storage_version,variant,byte_size,sha256,object_key,lease_owner,manifest_key,manifest_sha256,storage_kind,nas_verified,mount_fingerprint,verified_at,recovered) SELECT ?,object_id,file_id,project_id,storage_version,variant,byte_size,sha256,?,?,?,manifest_sha256,storage_kind,nas_verified,mount_fingerprint,verified_at,recovered FROM file_archive_receipts WHERE id=?",receipt,keys[0],UUID.randomUUID().toString(),keys[1],originalReceipt);jdbc.update("UPDATE file_archive_objects SET receipt_id=? WHERE id=?",receipt,object);assertEquals(503,content(pm,id,"original").statusCode());
        }assertEquals(0,history.opens.get());
    }
    @Test void headResponseClosesPreopenedHistoryHandleWithoutBody()throws Exception{
        var pm=h.actor("PROJECT_MANAGER");String p=h.project(pm.id()),id=h.localReady(pm,p,"HIDDEN");archive(id,p,"ORIGINAL",h.png,"NAS_VERIFIED");
        var response=pm.browser().send(HttpRequest.newBuilder(URI.create(h.base+"/files/"+id+"/content")).method("HEAD",HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofByteArray());assertEquals(200,response.statusCode());assertEquals(0,response.body().length);
        for(int n=0;n<50&&history.closes.get()!=1;n++)Thread.sleep(10);assertEquals(1,history.opens.get());assertEquals(1,history.closes.get());
    }
    String archive(String file,String project,String variant,byte[] data,String fileState){
        String object="ORIGINAL".equals(variant)?file:UUID.randomUUID().toString(),receipt=UUID.randomUUID().toString(),owner=UUID.randomUUID().toString(),prefix=object.substring(0,2)+"/"+object+"-v1",sha=FileStoreTest.hash(data);
        jdbc.update("INSERT INTO file_archive_objects(id,file_id,project_id,storage_version,variant,byte_size,sha256,archive_state) VALUES (?,?,?,1,?,?,?,'NAS_VERIFIED')",object,file,project,variant,data.length,sha);
        jdbc.update("INSERT INTO file_archive_receipts(id,object_id,file_id,project_id,storage_version,variant,byte_size,sha256,object_key,lease_owner,manifest_key,manifest_sha256,storage_kind,nas_verified,mount_fingerprint,verified_at,recovered) VALUES (?,?,?,?,1,?,?,?,?,?,?,?,'NAS_NETWORK_MOUNT',TRUE,?,NOW(),FALSE)",receipt,object,file,project,variant,data.length,sha,prefix+".blob",owner,prefix+".manifest-"+UUID.randomUUID()+"-verified.json","b".repeat(64),"a".repeat(64));
        jdbc.update("UPDATE file_archive_objects SET receipt_id=? WHERE id=?",receipt,object);jdbc.update("UPDATE files SET storage_state=? WHERE id=?",fileState,file);history.contents.put(object,data);return object;
    }
    HttpResponse<byte[]> content(FileIntegrationIT.Actor actor,String file,String variant)throws Exception{return actor.browser().send(HttpRequest.newBuilder(URI.create(h.base+"/files/"+file+"/content?variant="+variant)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());}
}
