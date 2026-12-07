package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

@Timeout(8)
class NasArchiveStoreTest {
    @TempDir Path temporary;
    private static final byte[] DATA="真实归档夹具".getBytes(StandardCharsets.UTF_8);
    private static final String FILE="11000000-0000-4000-8000-000000000001",PROJECT="22000000-0000-4000-8000-000000000001";
    private static final String ID="33000000-0000-4000-8000-000000000001";
    private static final Clock CLOCK=Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"),ZoneOffset.UTC);
    private Path root,shard;private FixtureProbe probe;
    static final class FixtureProbe implements NasArchiveStore.MountProbe {
        boolean online=true,readOnly;String fingerprint="a".repeat(64);final AtomicInteger calls=new AtomicInteger();
        public NasArchiveStore.MountProof online(Path root,boolean write)throws IOException{calls.incrementAndGet();if(!online)throw NasArchiveStore.failure("NAS_OFFLINE_FIXTURE");if(write&&readOnly)throw NasArchiveStore.failure("NAS_READ_ONLY_FIXTURE");return new NasArchiveStore.MountProof(NasArchiveStore.StorageKind.LOCAL_FIXTURE_UNVERIFIED,ID,fingerprint);}
    }
    @BeforeEach void prepare()throws Exception{root=Files.createDirectory(temporary.resolve("archive"));shard=Files.createDirectory(root.resolve("11"));Files.writeString(root.resolve(".buildcare-nas-id"),"buildcare-nas-v1\n"+ID+"\n");probe=new FixtureProbe();}
    private NasArchiveStore store(){return new NasArchiveStore(root,probe,CLOCK);}
    private NasArchiveStore.ArchiveSpec spec(){return new NasArchiveStore.ArchiveSpec(FILE,PROJECT,1,DATA.length,NasArchiveStore.sha256(DATA));}
    private NasArchiveStore.InputSource source(){return ()->new ByteArrayInputStream(DATA);}
    private String stem(){return FILE+"-v1";}
    private Path object(){return shard.resolve(stem()+".blob");}
    private Path part(){return shard.resolve(stem()+".part");}
    private List<Path> manifests()throws IOException{try(var files=Files.list(shard)){return files.filter(p->p.getFileName().toString().endsWith(".json")).toList();}}
    private NasArchiveStore.ArchiveFailure code(String expected,org.junit.jupiter.api.function.Executable work){var ex=assertThrows(NasArchiveStore.ArchiveFailure.class,work);assertEquals(expected,ex.code());assertEquals(expected,ex.getMessage());assertNull(ex.getCause());assertEquals(0,ex.getSuppressed().length);return ex;}
    private NasArchiveStore crash(NasArchiveStore.Checkpoint checkpoint){return new NasArchiveStore(root,probe,CLOCK,reached->{if(reached==checkpoint)throw new IOException("fixture interrupted private-path");});}
    @Test void localArchiveIsDurableButNeverClaimsNas()throws Exception{
        var result=store().archive(spec(),source());assertFalse(result.nasVerified());assertEquals(NasArchiveStore.StorageKind.LOCAL_FIXTURE_UNVERIFIED,result.storageKind());assertFalse(result.recovered());assertArrayEquals(DATA,Files.readAllBytes(object()));assertFalse(Files.exists(part()));assertEquals(3,manifests().size());
        byte[] manifest=Files.readAllBytes(root.resolve(result.manifestKey()));assertEquals(NasArchiveStore.sha256(manifest),result.manifestSha256());assertTrue(new String(manifest,StandardCharsets.UTF_8).contains("\"phase\":\"VERIFIED\""));
    }
    @Test void repeatedCommandRevalidatesWithoutReopeningSource()throws Exception{
        var first=store().archive(spec(),source());var second=store().archive(spec(),()->{fail("不得重复下载");return null;});assertEquals(first.manifestKey(),second.manifestKey());assertEquals(first.objectKey(),second.objectKey());assertTrue(second.recovered());assertEquals(3,manifests().size());
    }
    @Test void durablePartResumesAfterRestartWithoutSource()throws Exception{
        code("NAS_ARCHIVE_FAILED",()->crash(NasArchiveStore.Checkpoint.PART_DURABLE).archive(spec(),source()));assertTrue(Files.exists(part()));assertFalse(Files.exists(object()));
        var result=store().archive(spec(),()->{fail("完整part应恢复");return null;});assertTrue(result.recovered());assertArrayEquals(DATA,Files.readAllBytes(object()));assertFalse(Files.exists(part()));
    }
    @Test void renamedObjectRecoversMissingFinalManifest()throws Exception{
        code("NAS_ARCHIVE_FAILED",()->crash(NasArchiveStore.Checkpoint.OBJECT_RENAMED).archive(spec(),source()));assertTrue(Files.exists(object()));assertEquals(2,manifests().size());
        var receipt=store().archive(spec(),()->{fail("不能重复下载");return null;});assertTrue(receipt.recovered());assertEquals(3,manifests().size());
    }
    @Test void finalManifestSurvivesCrashBeforeAcknowledgement()throws Exception{
        code("NAS_ARCHIVE_FAILED",()->crash(NasArchiveStore.Checkpoint.VERIFIED).archive(spec(),source()));assertEquals(3,manifests().size());var receipt=store().archive(spec(),()->{fail("已完成需重验后重放");return null;});assertTrue(receipt.recovered());assertEquals(3,manifests().size());
    }
    @Test void partialDownloadIsRetainedAndExplicitlyRestartable()throws Exception{
        AtomicBoolean closed=new AtomicBoolean();NasArchiveStore.InputSource broken=()->new InputStream(){int index;public int read()throws IOException{if(index==4)throw new IOException("fixture-secret-url");return DATA[index++];}public void close(){closed.set(true);}};
        code("NAS_ARCHIVE_FAILED",()->store().archive(spec(),broken));assertTrue(closed.get());assertTrue(Files.exists(part()));assertFalse(Files.exists(object()));
        code("NAS_RESTART_REQUIRED_PART_RETAINED",()->store().archive(spec(),source()));assertFalse(Files.exists(part()));try(var paths=Files.list(shard)){assertTrue(paths.anyMatch(p->p.toString().contains(".retained-")));}
        assertFalse(store().archive(spec(),source()).nasVerified());assertArrayEquals(DATA,Files.readAllBytes(object()));
    }
    @Test void sizeAndDigestMismatchNeverProduceFinalObject()throws Exception{
        for(byte[] wrong:List.of(Arrays.copyOf(DATA,DATA.length-1),Arrays.copyOf(DATA,DATA.length+1),new byte[DATA.length])){
            NasArchiveStore.ArchiveSpec spec=new NasArchiveStore.ArchiveSpec(UUID.randomUUID().toString(),PROJECT,1,DATA.length,NasArchiveStore.sha256(DATA));Files.createDirectories(root.resolve(spec.fileId().substring(0,2)));
            var ex=assertThrows(NasArchiveStore.ArchiveFailure.class,()->store().archive(spec,()->new ByteArrayInputStream(wrong)));assertTrue(Set.of("NAS_SIZE_MISMATCH","NAS_SHA256_MISMATCH").contains(ex.code()));assertFalse(Files.exists(root.resolve(spec.fileId().substring(0,2)).resolve(spec.fileId()+"-v1.blob")));
        }
    }
    @Test void unclaimedObjectsAndPartsAreNeverAdoptedOrOverwritten()throws Exception{
        Files.write(object(),DATA);code("NAS_MANIFEST_MISSING",()->store().archive(spec(),source()));assertArrayEquals(DATA,Files.readAllBytes(object()));Files.move(object(),part());code("NAS_MANIFEST_MISSING",()->store().archive(spec(),source()));assertArrayEquals(DATA,Files.readAllBytes(part()));
    }
    @Test void corruptFinalObjectBlocksArchiveAndHistoricalRead()throws Exception{
        store().archive(spec(),source());byte[] corrupt=new byte[DATA.length];Files.write(object(),corrupt);code("NAS_SHA256_MISMATCH",()->store().archive(spec(),source()));code("NAS_SHA256_MISMATCH",()->store().openVerified(spec()));assertArrayEquals(corrupt,Files.readAllBytes(object()));
    }
    @Test void manifestTamperingAndUnboundedMetadataFailClosed()throws Exception{
        store().archive(spec(),source());Path manifest=manifests().get(0);byte[] original=Files.readAllBytes(manifest);Files.writeString(manifest,"not-json");code("NAS_MANIFEST_INVALID",()->store().archive(spec(),source()));
        Files.write(manifest,new byte[16385]);code("NAS_METADATA_TOO_LARGE",()->store().openVerified(spec()));Files.write(manifest,original);assertNotNull(store().archive(spec(),source()));
    }
    @Test void fileIdAndVersionCannotBeReassignedToDifferentProject()throws Exception{
        store().archive(spec(),source());var other=new NasArchiveStore.ArchiveSpec(FILE,"44000000-0000-4000-8000-000000000001",1,DATA.length,NasArchiveStore.sha256(DATA));code("NAS_MANIFEST_SPEC_CONFLICT",()->store().archive(other,source()));assertArrayEquals(DATA,Files.readAllBytes(object()));
    }
    @Test void newVersionHasSeparateImmutableObjectAndManifest()throws Exception{
        var original=store().archive(spec(),source());var next=new NasArchiveStore.ArchiveSpec(FILE,PROJECT,2,DATA.length,NasArchiveStore.sha256(DATA));var second=store().archive(next,source());assertNotEquals(original.objectKey(),second.objectKey());assertArrayEquals(DATA,Files.readAllBytes(root.resolve(original.objectKey())));assertArrayEquals(DATA,Files.readAllBytes(root.resolve(second.objectKey())));
    }
    @Test void rootSymlinkAndSymlinkAncestorAreRejected()throws Exception{
        Path alias=temporary.resolve("alias");Files.createSymbolicLink(alias,root);code("NAS_PATH_LINK_REJECTED",()->new NasArchiveStore(alias,probe,CLOCK).archive(spec(),source()));
        Path ancestor=temporary.resolve("parent-link");Files.createSymbolicLink(ancestor,temporary);code("NAS_PATH_LINK_REJECTED",()->new NasArchiveStore(ancestor.resolve("archive"),probe,CLOCK).archive(spec(),source()));assertEquals(0,manifests().size());
    }
    @Test void shardSymlinkCannotEscapeRoot()throws Exception{
        Path outside=Files.createDirectory(temporary.resolve("outside"));Files.move(shard,temporary.resolve("old-shard"));Files.createSymbolicLink(shard,outside);code("NAS_PATH_LINK_REJECTED",()->store().archive(spec(),source()));try(var paths=Files.list(outside)){assertEquals(0,paths.count());}
    }
    @Test void symlinkPartIsNeverFollowed()throws Exception{
        code("NAS_ARCHIVE_FAILED",()->crash(NasArchiveStore.Checkpoint.STARTED).archive(spec(),source()));Path outside=temporary.resolve("outside.bin");Files.write(outside,DATA);Files.createSymbolicLink(part(),outside);code("NAS_FILE_LINK_REJECTED",()->store().archive(spec(),source()));assertArrayEquals(DATA,Files.readAllBytes(outside));
    }
    @Test void hardLinkedObjectAndManifestAreRejected()throws Exception{
        store().archive(spec(),source());Path link=temporary.resolve("linked-object");Files.createLink(link,object());code("NAS_HARDLINK_REJECTED",()->store().openVerified(spec()));Files.move(link,temporary.resolve("retained-object-link"));
        Path manifest=manifests().get(0);Files.createLink(temporary.resolve("linked-manifest"),manifest);code("NAS_HARDLINK_REJECTED",()->store().archive(spec(),source()));
    }
    @Test void offlineMountDoesNotWriteOrPretendLocalSuccess()throws Exception{
        probe.online=false;code("NAS_OFFLINE_FIXTURE",()->store().archive(spec(),source()));assertEquals(0,manifests().size());assertFalse(Files.exists(part()));assertFalse(Files.exists(object()));
    }
    @Test void mountChangeAfterDurablePartStopsBeforePromotion()throws Exception{
        var store=new NasArchiveStore(root,probe,CLOCK,point->{if(point==NasArchiveStore.Checkpoint.PART_DURABLE)probe.fingerprint="b".repeat(64);});code("NAS_MOUNT_CHANGED",()->store.archive(spec(),source()));assertTrue(Files.exists(part()));assertFalse(Files.exists(object()));assertTrue(store().archive(spec(),()->{fail("仍是同NAS身份的完整part应恢复");return null;}).recovered());
    }
    @Test void groupOrWorldWritableDirectoriesFailClosed()throws Exception{
        Files.setPosixFilePermissions(root,java.nio.file.attribute.PosixFilePermissions.fromString("rwxrwx---"));code("NAS_DIRECTORY_PERMISSIONS_UNSAFE",()->store().archive(spec(),source()));
        Files.setPosixFilePermissions(root,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));Files.setPosixFilePermissions(shard,java.nio.file.attribute.PosixFilePermissions.fromString("rwxrwxrwx"));code("NAS_DIRECTORY_PERMISSIONS_UNSAFE",()->store().archive(spec(),source()));assertFalse(Files.exists(part()));assertEquals(0,manifests().size());
    }
    @Test void identityMarkerMismatchStopsBeforeWrite()throws Exception{
        Files.writeString(root.resolve(".buildcare-nas-id"),"different-share");code("NAS_IDENTITY_MISMATCH",()->store().archive(spec(),source()));assertEquals(0,manifests().size());
    }
    @Test void invalidSpecAndTraversalNeverReachStorage()throws Exception{
        for(var value:List.of(new NasArchiveStore.ArchiveSpec("../outside",PROJECT,1,DATA.length,NasArchiveStore.sha256(DATA)),new NasArchiveStore.ArchiveSpec(FILE,PROJECT,0,DATA.length,NasArchiveStore.sha256(DATA)),new NasArchiveStore.ArchiveSpec(FILE,PROJECT,1,52428801,NasArchiveStore.sha256(DATA)),new NasArchiveStore.ArchiveSpec(FILE,PROJECT,1,DATA.length,"A".repeat(64))))code("NAS_SPEC_INVALID",()->store().archive(value,source()));assertEquals(0,probe.calls.get());
    }
    @Test void concurrentArchiveIsBusyAndCannotDuplicateDownload()throws Exception{
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);ExecutorService executor=Executors.newSingleThreadExecutor();
        try{Future<NasArchiveStore.ArchiveReceipt> first=executor.submit(()->store().archive(spec(),()->{entered.countDown();try{if(!release.await(2,TimeUnit.SECONDS))throw new IOException("fixture timeout");}catch(InterruptedException ex){Thread.currentThread().interrupt();throw new IOException("fixture interrupted");}return new ByteArrayInputStream(DATA);}));assertTrue(entered.await(2,TimeUnit.SECONDS));code("NAS_ARCHIVE_BUSY",()->store().archive(spec(),()->{fail("并发任务不得重复开流");return null;}));release.countDown();assertFalse(first.get(2,TimeUnit.SECONDS).nasVerified());}
        finally{release.countDown();executor.shutdownNow();assertTrue(executor.awaitTermination(1,TimeUnit.SECONDS));}
    }
    @Test void historicalReadUsesVerifiedSameHandleAndHoldsReadLease()throws Exception{
        store().archive(spec(),source());try(var history=store().openVerified(spec())){assertFalse(history.receipt().nasVerified());assertArrayEquals(DATA,history.body().readAllBytes());code("NAS_ARCHIVE_BUSY",()->store().archive(spec(),source()));}assertTrue(store().archive(spec(),()->{fail("应重放");return null;}).recovered());
    }
    @Test void readOnlyShareCanServeExistingHistoryButCannotArchive()throws Exception{
        store().archive(spec(),source());probe.readOnly=true;try(var history=store().openVerified(spec())){assertArrayEquals(DATA,history.body().readAllBytes());}code("NAS_READ_ONLY_FIXTURE",()->store().archive(spec(),source()));
    }
    @Test void closeFailureIsSanitizedAndCannotAcknowledgeSuccess()throws Exception{
        code("NAS_ARCHIVE_FAILED",()->store().archive(spec(),()->new ByteArrayInputStream(DATA){@Override public void close()throws IOException{throw new IOException("secret-url-private-path");}}));assertTrue(Files.exists(part()));assertFalse(Files.exists(object()));
    }
}
