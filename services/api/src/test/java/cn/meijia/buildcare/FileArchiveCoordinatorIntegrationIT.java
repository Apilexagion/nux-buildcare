package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.*;

/** 真实隔离MySQL的归档状态机；NAS_NETWORK_MOUNT只在明确的回执替身中模拟，不代表真实NAS验收。 */
@Timeout(20)
class FileArchiveCoordinatorIntegrationIT {
    static JdbcTemplate jdbc;static TransactionTemplate tx;static final AtomicLong IDS=new AtomicLong();
    FixtureSources sources;FixtureTarget target;FileArchiveCoordinator coordinator;
    @TempDir Path temporary;
    static String uuid(){return UUID.randomUUID().toString();}
    static String hash(byte[] bytes){return FileStore.hex(FileStore.digest().digest(bytes));}
    static byte[] data(String value){return value.getBytes(StandardCharsets.UTF_8);}
    @BeforeAll static void migrateOnlyExplicitDedicatedDatabase(){
        String url=System.getenv("TEST_DB_URL");assertNotNull(url);assertTrue(url.matches("jdbc:mysql://[^/]+/nux_buildcare_test(?:[?].*)?"));
        DriverManagerDataSource ds=new DriverManagerDataSource(url,System.getenv("TEST_DB_USERNAME"),System.getenv("TEST_DB_PASSWORD"));jdbc=new JdbcTemplate(ds);assertEquals("nux_buildcare_test",jdbc.queryForObject("SELECT DATABASE()",String.class));
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
    }
    @BeforeEach void isolateTestCasesWithoutDeletingImmutableHistory(){
        jdbc.update("UPDATE file_archive_jobs SET job_state='DONE',lease_owner=NULL,lease_until=NULL,next_attempt_at=NULL");jdbc.update("UPDATE files SET storage_state='TEMP_READY'");
        sources=new FixtureSources();target=new FixtureTarget();coordinator=new FileArchiveCoordinator(jdbc,tx,sources,target,60);
    }
    static final class FixtureSources implements FileArchiveSources {
        final Map<String,Map<String,byte[]>> contents=new ConcurrentHashMap<>();final AtomicInteger reads=new AtomicInteger(),preparations=new AtomicInteger();
        public List<Derivative> derivatives(String file){assertFalse(TransactionSynchronizationManager.isActualTransactionActive());preparations.incrementAndGet();List<Derivative> result=new ArrayList<>();for(var entry:contents.get(file).entrySet())if(!"ORIGINAL".equals(entry.getKey()))result.add(new Derivative(entry.getKey(),entry.getValue().length,hash(entry.getValue())));return result;}
        public <T>T read(FileArchiveCoordinator.ArchiveObject object,WeDriveGateway.DownloadReader<T> reader)throws IOException{assertFalse(TransactionSynchronizationManager.isActualTransactionActive());reads.incrementAndGet();try(var input=new ByteArrayInputStream(contents.get(object.fileId()).get(object.variant()))){return reader.read(input);}}
    }
    static final class FixtureTarget implements FileArchiveTarget {
        final Map<String,NasArchiveStore.ArchiveReceipt> retained=new ConcurrentHashMap<>();final AtomicInteger writes=new AtomicInteger(),recoveries=new AtomicInteger();boolean unverified,unknown;Runnable afterStore=()->{};
        public Optional<NasArchiveStore.ArchiveReceipt> recover(FileArchiveCoordinator.ArchiveObject object)throws IOException{assertFalse(TransactionSynchronizationManager.isActualTransactionActive());recoveries.incrementAndGet();if(unknown)throw NasArchiveStore.failure("NAS_MANIFEST_MISSING");return Optional.ofNullable(retained.get(object.objectId()));}
        public NasArchiveStore.ArchiveReceipt archive(FileArchiveCoordinator.ArchiveObject object,FileArchiveSources source)throws IOException{
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());writes.incrementAndGet();source.read(object,input->{byte[] bytes=input.readAllBytes();assertEquals(object.bytes(),bytes.length);assertEquals(object.sha256(),hash(bytes));return null;});
            var receipt=fixtureReceipt(object,!unverified);retained.put(object.objectId(),receipt);afterStore.run();return receipt;
        }
    }
    static NasArchiveStore.ArchiveReceipt fixtureReceipt(FileArchiveCoordinator.ArchiveObject o,boolean verified){String stem=o.objectId()+"-v1",prefix=o.objectId().substring(0,2)+"/";return new NasArchiveStore.ArchiveReceipt(o.archiveSpec(),prefix+stem+".blob",prefix+stem+".manifest-"+uuid()+"-verified.json","b".repeat(64),verified?NasArchiveStore.StorageKind.NAS_NETWORK_MOUNT:NasArchiveStore.StorageKind.LOCAL_FIXTURE_UNVERIFIED,verified,"a".repeat(64),Instant.now().toString(),false);}
    String file(boolean derivatives){return file(derivatives,uuid(),uuid());}
    String file(boolean derivatives,String project,String uploader){String id=String.format(Locale.ROOT,"f0000000-0000-4000-8000-%012d",IDS.incrementAndGet());Map<String,byte[]> bytes=new ConcurrentHashMap<>();bytes.put("ORIGINAL",data("不可变原图"));if(derivatives){bytes.put("THUMBNAIL",data("缩略"));bytes.put("PREVIEW",data("完整预览图"));}sources.contents.put(id,bytes);jdbc.update("INSERT INTO files(id,project_id,uploader_id,purpose,file_name,media_type,byte_size,sha256,storage_state,wedrive_file_id,thumbnail_ready,preview_ready) VALUES (?,?,?,'HIDDEN','fixture.jpg','image/jpeg',?,?,'WEDRIVE_READY','opaque-fixture',?,?)",id,project,uploader,bytes.get("ORIGINAL").length,hash(bytes.get("ORIGINAL")),derivatives,derivatives);return id;}
    String state(String file){return jdbc.queryForObject("SELECT storage_state FROM files WHERE id=?",String.class,file);}
    long count(String table,String column,String id){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE "+column+"=?",Long.class,id);}
    void due(String object){jdbc.update("UPDATE file_archive_jobs SET next_attempt_at=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 1 SECOND) WHERE object_id=?",object);}
    void expire(String object){jdbc.update("UPDATE file_archive_jobs SET lease_until=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 1 SECOND) WHERE object_id=?",object);}
    void code(String expected,org.junit.jupiter.api.function.Executable work){assertEquals(expected,assertThrows(ApiException.class,work).code());}

    @Test void enqueueUsesThreeIndependentAuthoritativeSpecsStableIdsAndStorageVersionOne(){
        String file=file(true);var first=coordinator.enqueue(file);var next=coordinator.enqueue(file);assertEquals(3,first.size());assertEquals(first.stream().map(FileArchiveCoordinator.ArchiveObject::objectId).sorted().toList(),next.stream().map(FileArchiveCoordinator.ArchiveObject::objectId).sorted().toList());assertEquals(3,count("file_archive_jobs","object_id",first.get(0).objectId())+count("file_archive_jobs","object_id",first.get(1).objectId())+count("file_archive_jobs","object_id",first.get(2).objectId()));
        Set<String> hashes=new HashSet<>();for(var o:first){assertEquals(1,o.storageVersion());assertEquals(file,"ORIGINAL".equals(o.variant())?o.objectId():o.fileId());if(!"ORIGINAL".equals(o.variant()))assertNotEquals(file,o.objectId());assertEquals(sources.contents.get(file).get(o.variant()).length,o.bytes());hashes.add(o.sha256());}assertEquals(3,hashes.size());assertEquals("ARCHIVING",state(file));
    }
    @Test void onlyThreeVerifiedVariantsAdvanceWholeFileAndCompletionIsIdempotent(){
        String file=file(true);coordinator.enqueue(file);for(int i=0;i<3;i++){var lease=coordinator.claimNext().orElseThrow();var receipt=fixtureReceipt(lease.object(),true);String id=coordinator.complete(lease,receipt);assertEquals(id,coordinator.complete(lease,receipt));assertEquals(i==2?"NAS_VERIFIED":"ARCHIVING",state(file));}assertEquals(3,count("file_archive_receipts","file_id",file));assertTrue(coordinator.claimNext().isEmpty());
    }
    @Test void missingDerivativeRemainsArchivingThenCompensationAddsOnlyReadyVariants(){
        String file=file(false);coordinator.enqueue(file);assertEquals("NAS_VERIFIED",coordinator.runOne().state());assertEquals("ARCHIVING",state(file));assertEquals(1,count("file_archive_objects","file_id",file));
        sources.contents.get(file).put("THUMBNAIL",data("新增缩略"));jdbc.update("UPDATE files SET thumbnail_ready=TRUE WHERE id=?",file);assertEquals(1,coordinator.compensate(10).queued());coordinator.runBatch(10);assertEquals("ARCHIVING",state(file));
        sources.contents.get(file).put("PREVIEW",data("新增预览"));jdbc.update("UPDATE files SET preview_ready=TRUE WHERE id=?",file);coordinator.compensate(10);coordinator.runBatch(10);assertEquals("NAS_VERIFIED",state(file));assertEquals(3,count("file_archive_objects","file_id",file));
    }
    @Test void realLocalDirectoryReceiptNeverAdvancesDatabaseNasState()throws Exception{
        String file=file(false);var object=coordinator.enqueue(file).get(0);Path root=Files.createDirectory(temporary.resolve("local-fixture"));Files.createDirectory(root.resolve(object.objectId().substring(0,2)));String identity=uuid();Files.writeString(root.resolve(".buildcare-nas-id"),"buildcare-nas-v1\n"+identity+"\n");
        var store=new NasArchiveStore(root,(path,write)->new NasArchiveStore.MountProof(NasArchiveStore.StorageKind.LOCAL_FIXTURE_UNVERIFIED,identity,"a".repeat(64)),Clock.systemUTC());var realTarget=new NasFileArchiveTarget(store);var local=new FileArchiveCoordinator(jdbc,tx,sources,realTarget,60);var result=local.runOne();assertEquals("RETRY_WAIT",result.state());assertEquals("ARCHIVE_NAS_UNVERIFIED",result.errorCode());assertEquals(0,count("file_archive_receipts","file_id",file));assertEquals("ARCHIVING",state(file));assertTrue(Files.exists(root.resolve(object.objectId().substring(0,2)).resolve(object.objectId()+"-v1.blob")));
    }
    @Test void simultaneousClaimForSameObjectHasOneOwnerAndOneAttempt()throws Exception{
        String object=coordinator.enqueue(file(false)).get(0).objectId();var pool=Executors.newFixedThreadPool(2);try{CountDownLatch start=new CountDownLatch(1);Callable<Optional<FileArchiveCoordinator.Lease>> work=()->{start.await();return coordinator.claim(object);};var a=pool.submit(work);var b=pool.submit(work);start.countDown();assertEquals(1,(a.get().isPresent()?1:0)+(b.get().isPresent()?1:0));assertEquals(1,jdbc.queryForObject("SELECT attempt_count FROM file_archive_jobs WHERE object_id=?",Integer.class,object));}finally{pool.shutdownNow();}
    }
    @Test void expiredOwnerCannotRenewCompleteFailOrOverwriteNewOwner(){
        String file=file(false);String object=coordinator.enqueue(file).get(0).objectId();var old=coordinator.claim(object).orElseThrow();expire(object);code("ARCHIVE_LEASE_LOST",()->coordinator.renew(old));code("ARCHIVE_LEASE_LOST",()->coordinator.complete(old,fixtureReceipt(old.object(),true)));assertFalse(coordinator.fail(old,"NAS_MANIFEST_MISSING"));var fresh=coordinator.claim(object).orElseThrow();assertNotEquals(old.owner(),fresh.owner());assertEquals(2,fresh.attempt());coordinator.complete(fresh,fixtureReceipt(fresh.object(),true));code("ARCHIVE_LEASE_LOST",()->coordinator.complete(old,fixtureReceipt(old.object(),true)));assertEquals(1,count("file_archive_receipts","file_id",file));
    }
    @Test void renewalKeepsOwnerWhileExpiredIoResultReturnsStaleWithoutMutation(){
        String file=file(false);String object=coordinator.enqueue(file).get(0).objectId();var lease=coordinator.claim(object).orElseThrow();assertEquals(lease.owner(),coordinator.renew(lease).owner());expire(object);var fresh=coordinator.claim(object).orElseThrow();assertFalse(coordinator.fail(lease,"NAS_MANIFEST_MISSING"));assertEquals(fresh.owner(),jdbc.queryForObject("SELECT lease_owner FROM file_archive_jobs WHERE object_id=?",String.class,object));
    }
    @Test void ioSuccessThenDatabaseFailureRecoversStoredObjectWithoutNewSourceRead(){
        String file=file(false);String object=coordinator.enqueue(file).get(0).objectId();jdbc.execute("CREATE TRIGGER archive_fixture_receipt_failure BEFORE INSERT ON file_archive_receipts FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture persistence failure'");
        try{assertEquals("ARCHIVE_DATABASE_UNAVAILABLE",coordinator.runOne().errorCode());}finally{jdbc.execute("DROP TRIGGER archive_fixture_receipt_failure");}
        assertEquals(0,count("file_archive_receipts","file_id",file));assertTrue(target.retained.containsKey(object));assertEquals(1,sources.reads.get());due(object);assertEquals("NAS_VERIFIED",coordinator.runOne().state());assertEquals(1,sources.reads.get());assertEquals(1,target.writes.get());assertEquals(1,count("file_archive_receipts","file_id",file));
    }
    @Test void uncertainUnknownObjectIsRetainedAndNeverFallsThroughToDownload(){
        String file=file(false);String object=coordinator.enqueue(file).get(0).objectId();target.unknown=true;var result=coordinator.runOne();assertEquals("NAS_MANIFEST_MISSING",result.errorCode());assertEquals(0,target.writes.get());assertEquals(0,sources.reads.get());assertEquals("RETRY_WAIT",jdbc.queryForObject("SELECT job_state FROM file_archive_jobs WHERE object_id=?",String.class,object));assertEquals(0,count("file_archive_receipts","file_id",file));
    }
    @Test void nightlyRecheckVerifiesExistingReceiptBeforeAnyDownloadAndAppendsNewReceipt(){
        String file=file(false);coordinator.enqueue(file);coordinator.runOne();assertEquals(1,sources.reads.get());assertEquals(1,coordinator.reconcilePage(null,100).queued());assertEquals("NAS_VERIFIED",coordinator.runOne().state());assertEquals(1,sources.reads.get());assertEquals(2,count("file_archive_receipts","file_id",file));
    }
    @Test void missingPreviouslyReceiptedObjectFailsClosedInsteadOfDownloadingAgain(){
        String file=file(false);var object=coordinator.enqueue(file).get(0);coordinator.runOne();target.retained.clear();coordinator.reconcilePage(null,100);var result=coordinator.runOne();assertEquals("ARCHIVE_EXISTING_RECEIPT_UNVERIFIED",result.errorCode());assertEquals(1,target.writes.get());assertEquals(1,sources.reads.get());assertEquals(1,count("file_archive_receipts","file_id",file));assertEquals("ARCHIVING",state(file));assertEquals("RETRY_WAIT",jdbc.queryForObject("SELECT job_state FROM file_archive_jobs WHERE object_id=?",String.class,object.objectId()));
    }
    @Test void changedDerivativeCannotRewriteExistingSpecOrReceipt(){
        String file=file(true);var before=coordinator.enqueue(file);coordinator.runBatch(10);sources.contents.get(file).put("THUMBNAIL",data("已变化的缓存"));code("ARCHIVE_SOURCE_SPEC_CHANGED",()->coordinator.enqueue(file));assertEquals(before.stream().map(FileArchiveCoordinator.ArchiveObject::sha256).sorted().toList(),jdbc.queryForList("SELECT sha256 FROM file_archive_objects WHERE file_id=? ORDER BY sha256",String.class,file));assertEquals(3,count("file_archive_receipts","file_id",file));
    }
    @Test void receiptRequiresExactObjectSpecVerifiedNasAndCanonicalInternalKeys(){
        String file=file(false);var object=coordinator.enqueue(file).get(0);var lease=coordinator.claim(object.objectId()).orElseThrow();var good=fixtureReceipt(object,true);code("ARCHIVE_NAS_UNVERIFIED",()->coordinator.complete(lease,fixtureReceipt(object,false)));
        var wrong=new NasArchiveStore.ArchiveReceipt(new NasArchiveStore.ArchiveSpec(uuid(),object.projectId(),1,object.bytes(),object.sha256()),good.objectKey(),good.manifestKey(),good.manifestSha256(),good.storageKind(),true,good.mountFingerprint(),good.verifiedAt(),false);code("ARCHIVE_RECEIPT_INVALID",()->coordinator.complete(lease,wrong));
        var path=new NasArchiveStore.ArchiveReceipt(good.spec(),"../../secret",good.manifestKey(),good.manifestSha256(),good.storageKind(),true,good.mountFingerprint(),good.verifiedAt(),false);code("ARCHIVE_RECEIPT_INVALID",()->coordinator.complete(lease,path));assertEquals(0,count("file_archive_receipts","file_id",file));
    }
    @Test void receiptsAndEventsRemainAppendOnlyIncludingAfterFileStateChanges(){
        String file=file(false);coordinator.enqueue(file);coordinator.runOne();for(String table:List.of("file_archive_receipts","file_archive_events")){assertThrows(DataAccessException.class,()->jdbc.update("UPDATE "+table+" SET file_id=? WHERE file_id=?",uuid(),file));assertThrows(DataAccessException.class,()->jdbc.update("DELETE FROM "+table+" WHERE file_id=?",file));}assertEquals(1,count("file_archive_receipts","file_id",file));
    }
    @Test void boundedCompensationAndCursorReconciliationDoNotDuplicateOrResetBackoff(){
        List<String> files=List.of(file(false),file(false),file(false));assertEquals(2,coordinator.compensate(2).queued());assertEquals(1,coordinator.compensate(2).queued());assertEquals(0,coordinator.compensate(2).queued());var first=coordinator.reconcilePage(null,2);assertEquals(2,first.selected());var second=coordinator.reconcilePage(first.nextCursor(),2);assertEquals(1,second.selected());assertNotEquals(first.nextCursor(),second.nextCursor());
        var lease=coordinator.claimNext().orElseThrow();assertTrue(coordinator.fail(lease,"unexpected-private-path"));Timestamp due=jdbc.queryForObject("SELECT next_attempt_at FROM file_archive_jobs WHERE object_id=?",Timestamp.class,lease.object().objectId());coordinator.enqueue(lease.object().fileId());assertEquals(due,jdbc.queryForObject("SELECT next_attempt_at FROM file_archive_jobs WHERE object_id=?",Timestamp.class,lease.object().objectId()));assertEquals("ARCHIVE_IO_FAILED",jdbc.queryForObject("SELECT last_error FROM file_archive_jobs WHERE object_id=?",String.class,lease.object().objectId()));for(String id:files)assertEquals(1,count("file_archive_objects","file_id",id));assertThrows(IllegalArgumentException.class,()->coordinator.runBatch(101));
    }
    @Test void softDeletedProjectAndDepartedUploaderDoNotEraseArchiveEligibility(){
        String project=uuid(),uploader=uuid(),manager=uuid();jdbc.update("INSERT INTO p0_users(id,display_name,role,status) VALUES (?,'历史经理夹具','PROJECT_MANAGER','ACTIVE')",manager);jdbc.update("INSERT INTO p0_users(id,display_name,role,status,deleted_at) VALUES (?,'离职夹具','WORKER','DISABLED',UTC_TIMESTAMP(6))",uploader);jdbc.update("INSERT INTO projects(id,name,manager_id,deleted_at) VALUES (?,'已删历史项目',?,UTC_TIMESTAMP(6))",project,manager);String file=file(false,project,uploader);assertEquals(1,coordinator.compensate(10).queued());assertEquals("NAS_VERIFIED",coordinator.runOne().state());assertEquals(1,count("file_archive_receipts","file_id",file));
    }
    @Test void restartKeepsStableObjectsAndRecoversExistingNasBeforeOpeningSource(){
        String file=file(false);var first=coordinator.enqueue(file).get(0);coordinator.runOne();var restart=new FileArchiveCoordinator(jdbc,tx,sources,target,60);assertEquals(first.objectId(),restart.enqueue(file).get(0).objectId());restart.reconcilePage(null,100);restart.runOne();assertEquals(1,target.writes.get());assertEquals(1,sources.reads.get());assertEquals(1,count("file_archive_objects","file_id",file));
    }
    @Test void sourceIoAndWorkerEntrypointsRejectCallerTransactions(){
        String file=file(false);assertThrows(IllegalStateException.class,()->tx.execute(status->coordinator.enqueue(file)));assertEquals(0,sources.preparations.get());assertThrows(IllegalStateException.class,()->tx.execute(status->coordinator.claimNext()));
    }
    @Test void finalCompletionCasRejectsLeaseThatExpiresAfterInitialCheckAndRollsBackReceipt(){
        String file=file(false);var object=coordinator.enqueue(file).get(0);var lease=coordinator.claim(object.objectId()).orElseThrow();
        jdbc.execute("CREATE TRIGGER archive_fixture_expire_lease BEFORE INSERT ON file_archive_receipts FOR EACH ROW UPDATE file_archive_jobs SET lease_until=DATE_SUB(UTC_TIMESTAMP(6),INTERVAL 1 SECOND) WHERE object_id=NEW.object_id");
        try{code("ARCHIVE_LEASE_LOST",()->coordinator.complete(lease,fixtureReceipt(object,true)));}finally{jdbc.execute("DROP TRIGGER archive_fixture_expire_lease");}
        assertEquals(0,count("file_archive_receipts","file_id",file));assertEquals("ARCHIVING",state(file));assertEquals("RUNNING",jdbc.queryForObject("SELECT job_state FROM file_archive_jobs WHERE object_id=?",String.class,object.objectId()));
    }
    @Test void changedOriginalAuthorityAfterClaimAndNonOneStorageVersionAreRejected(){
        String file=file(false);var object=coordinator.enqueue(file).get(0);var lease=coordinator.claim(object.objectId()).orElseThrow();assertThrows(DataAccessException.class,()->jdbc.update("UPDATE files SET storage_version=2 WHERE id=?",file));jdbc.update("UPDATE files SET byte_size=byte_size+1 WHERE id=?",file);code("ARCHIVE_SPEC_CHANGED",()->coordinator.complete(lease,fixtureReceipt(object,true)));assertEquals(0,count("file_archive_receipts","file_id",file));
    }
}
