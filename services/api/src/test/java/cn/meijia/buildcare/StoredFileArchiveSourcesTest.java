package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 固定派生路径/实读摘要与受控gateway选择，不访问真实微盘或NAS。 */
class StoredFileArchiveSourcesTest {
    @TempDir Path temporary;FileStore files;StoredFileArchiveSources sources;String file,project;
    static class NoDownload implements WeDriveGateway {public boolean configured(){return false;}public String upload(Path p,String n,long b,String h){throw new AssertionError();}public void verify(String r,long b,String h){throw new AssertionError();}}
    @BeforeEach void prepare(){files=new FileStore(FileStoreTest.settings(temporary.resolve("files")));file=UUID.randomUUID().toString();project=UUID.randomUUID().toString();sources=new StoredFileArchiveSources(files,new NoDownload());}
    FileArchiveCoordinator.ArchiveObject object(String variant,byte[] bytes){return new FileArchiveCoordinator.ArchiveObject(UUID.randomUUID().toString(),file,project,1,variant,bytes.length,NasArchiveStore.sha256(bytes),"opaque-fixture",false);}
    @Test void derivativeSpecsComeFromReadingEachFixedFileRatherThanOriginalMetadata()throws Exception{byte[] thumb={1,2},preview={3,4,5};Files.write(files.path(file,"thumbnail.jpg"),thumb);Files.write(files.path(file,"preview.jpg"),preview);var specs=sources.derivatives(file);assertEquals(2,specs.size());assertEquals(Set.of(new FileArchiveSources.Derivative("THUMBNAIL",2,NasArchiveStore.sha256(thumb)),new FileArchiveSources.Derivative("PREVIEW",3,NasArchiveStore.sha256(preview))),new HashSet<>(specs));}
    @Test void changedDerivativeFailsArchiveDigestAndDoesNotCreateFinalObject()throws Exception{byte[] before={1,2},changed={2,1};Path source=files.path(file,"thumbnail.jpg");Files.write(source,before);sources.derivatives(file);Files.write(source,changed);var object=object("THUMBNAIL",before);Path root=Files.createDirectory(temporary.resolve("nas-fixture"));Path shard=Files.createDirectory(root.resolve(object.objectId().substring(0,2)));String identity=UUID.randomUUID().toString();Files.writeString(root.resolve(".buildcare-nas-id"),"buildcare-nas-v1\n"+identity+"\n");var store=new NasArchiveStore(root,(p,w)->new NasArchiveStore.MountProof(NasArchiveStore.StorageKind.LOCAL_FIXTURE_UNVERIFIED,identity,"a".repeat(64)),Clock.systemUTC());var failure=assertThrows(NasArchiveStore.ArchiveFailure.class,()->new NasFileArchiveTarget(store).archive(object,sources));assertEquals("NAS_SHA256_MISMATCH",failure.code());assertFalse(Files.exists(shard.resolve(object.objectId()+"-v1.blob")));assertTrue(Files.exists(shard.resolve(object.objectId()+"-v1.part")));}
    @Test void derivativeSymlinksAndHardlinksCannotSupplyAuthoritativeSpec()throws Exception{Path outside=temporary.resolve("outside");Files.write(outside,new byte[]{1});Path thumbnail=files.path(file,"thumbnail.jpg");Files.createSymbolicLink(thumbnail,outside);assertThrows(IOException.class,()->sources.derivatives(file));Files.delete(thumbnail);Files.createLink(thumbnail,outside);assertThrows(IOException.class,()->sources.derivatives(file));}
    @Test void originalUsesOnlyControlledGatewayAndNeverLocalFallback()throws Exception{Files.write(files.path(file,"original"),new byte[]{1});var failure=assertThrows(ApiException.class,()->sources.read(object("ORIGINAL",new byte[]{1}),InputStream::readAllBytes));assertEquals("WEDRIVE_DOWNLOAD_UNAVAILABLE",failure.code());assertThrows(IllegalArgumentException.class,()->sources.read(object("../../original",new byte[]{1}),InputStream::readAllBytes));}
    @Test void sourcePreparationAndReadsCannotEnterCallerDatabaseTransaction(){TransactionSynchronizationManager.setActualTransactionActive(true);try{assertThrows(IllegalStateException.class,()->sources.derivatives(file));assertThrows(IllegalStateException.class,()->sources.read(object("ORIGINAL",new byte[]{1}),InputStream::readAllBytes));}finally{TransactionSynchronizationManager.setActualTransactionActive(false);}}
}
