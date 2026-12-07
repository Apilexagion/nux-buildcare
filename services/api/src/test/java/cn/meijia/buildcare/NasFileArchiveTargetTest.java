package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** 仅真实本地目录/故障夹具，nasVerified始终false；只验证恢复次序及下载EOF组合。 */
class NasFileArchiveTargetTest {
    @TempDir Path temporary;Path root,shard;String identity;NasArchiveStore.MountProbe probe;FileArchiveCoordinator.ArchiveObject object;byte[] bytes={1,2,3,4};
    @BeforeEach void prepare()throws Exception{String id="11000000-0000-4000-8000-000000000001";root=Files.createDirectory(temporary.resolve("archive"));shard=Files.createDirectory(root.resolve("11"));identity=UUID.randomUUID().toString();Files.writeString(root.resolve(".buildcare-nas-id"),"buildcare-nas-v1\n"+identity+"\n");probe=(p,w)->new NasArchiveStore.MountProof(NasArchiveStore.StorageKind.LOCAL_FIXTURE_UNVERIFIED,identity,"a".repeat(64));object=new FileArchiveCoordinator.ArchiveObject(id,id,"22000000-0000-4000-8000-000000000001",1,"ORIGINAL",bytes.length,NasArchiveStore.sha256(bytes),"opaque-id",false);}
    NasArchiveStore store(){return new NasArchiveStore(root,probe,Clock.systemUTC());}
    @Test void verifiedExistingObjectIsRecheckedWithoutSourceOrDownload()throws Exception{var store=store();store.archive(object.archiveSpec(),()->new ByteArrayInputStream(bytes));var recovered=new NasFileArchiveTarget(store).recover(object).orElseThrow();assertFalse(recovered.nasVerified());assertTrue(recovered.recovered());}
    @Test void completePartRecoversBeforeDownloadCanDemandEof()throws Exception{var interrupted=new NasArchiveStore(root,probe,Clock.systemUTC(),at->{if(at==NasArchiveStore.Checkpoint.PART_DURABLE)throw new IOException("fixture");});assertThrows(NasArchiveStore.ArchiveFailure.class,()->interrupted.archive(object.archiveSpec(),()->new ByteArrayInputStream(bytes)));var recovered=new NasFileArchiveTarget(store()).recover(object).orElseThrow();assertTrue(recovered.recovered());assertFalse(recovered.nasVerified());assertArrayEquals(bytes,Files.readAllBytes(shard.resolve(object.objectId()+"-v1.blob")));}
    @Test void missingObjectRequiresSourceThenConsumesToEof()throws Exception{var target=new NasFileArchiveTarget(store());assertTrue(target.recover(object).isEmpty());AtomicInteger reads=new AtomicInteger();FileArchiveSources source=new FileArchiveSources(){public List<Derivative> derivatives(String f){return List.of();}public <T>T read(FileArchiveCoordinator.ArchiveObject o,WeDriveGateway.DownloadReader<T> reader)throws IOException{reads.incrementAndGet();try(var in=new ByteArrayInputStream(bytes)){T result=reader.read(in);assertEquals(0,in.available());return result;}}};assertFalse(target.archive(object,source).nasVerified());assertEquals(1,reads.get());}
    @Test void unknownObjectIsNeverAdoptedOverwrittenOrDownloaded()throws Exception{Path blob=shard.resolve(object.objectId()+"-v1.blob");byte[] unknown={7,8};Files.write(blob,unknown);var failure=assertThrows(NasArchiveStore.ArchiveFailure.class,()->new NasFileArchiveTarget(store()).recover(object));assertEquals("NAS_MANIFEST_MISSING",failure.code());assertArrayEquals(unknown,Files.readAllBytes(blob));}
}
