package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.file.*;
import java.time.Clock;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** 仅本地目录组合夹具；禁止据此宣称真实NAS已接通。 */
@Timeout(8)
class WeDriveNasDownloadTest {
    @TempDir Path temporary;
    static final String FILE="11000000-0000-4000-8000-000000000001",PROJECT="22000000-0000-4000-8000-000000000001",IDENTITY="33000000-0000-4000-8000-000000000001";
    private Path root,object;private NasArchiveStore store;private NasArchiveStore.ArchiveSpec spec;
    @BeforeEach void fixture()throws Exception {
        root=Files.createDirectory(temporary.resolve("archive"));Files.createDirectory(root.resolve("11"));Files.writeString(root.resolve(".buildcare-nas-id"),"buildcare-nas-v1\n"+IDENTITY+"\n");object=root.resolve("11/"+FILE+"-v1.blob");
        store=new NasArchiveStore(root,(p,write)->new NasArchiveStore.MountProof(NasArchiveStore.StorageKind.LOCAL_FIXTURE_UNVERIFIED,IDENTITY,"a".repeat(64)),Clock.systemUTC());
        spec=new NasArchiveStore.ArchiveSpec(FILE,PROJECT,1,4,WeDriveDownloadTest.hash());
    }
    private NasArchiveStore.ArchiveReceipt transfer(byte[] data)throws Exception {
        SafeWeDriveHttp http=new SafeWeDriveHttp(WeDriveDownloadTest.returning(200,new WeDriveDownloadTest.Tracked(data)));
        return http.download(WeDriveDownloadTest.credentials(),WeDriveDownloadTest.HOSTS,4,WeDriveDownloadTest.hash(),body->store.archive(spec,()->body));
    }
    @Test void checkedCallbackFeedsAtomicArchiveWithoutClaimingRealNas()throws Exception {
        var receipt=transfer(WeDriveDownloadTest.DATA);assertFalse(receipt.nasVerified());assertArrayEquals(WeDriveDownloadTest.DATA,Files.readAllBytes(object));
        try(var verified=store.openVerified(spec)){assertArrayEquals(WeDriveDownloadTest.DATA,verified.body().readAllBytes());assertFalse(verified.receipt().nasVerified());}
    }
    @Test void wrongRemoteDigestNeverPromotesArchiveOrManifestVerified()throws Exception {
        assertThrows(SafeWeDriveHttp.Failure.class,()->transfer(new byte[]{9,9,9,9}));assertFalse(Files.exists(object));
        try(var paths=Files.list(root.resolve("11"))){assertTrue(paths.filter(p->p.toString().endsWith(".json")).noneMatch(p->{try{return Files.readString(p).contains("\"phase\":\"VERIFIED\"");}catch(IOException e){throw new UncheckedIOException(e);}}));}
    }
    @Test void partialRemoteResponseNeverPromotesOrReturnsReceipt()throws Exception {
        assertThrows(SafeWeDriveHttp.Failure.class,()->transfer(new byte[]{1,2}));assertFalse(Files.exists(object));assertTrue(Files.exists(root.resolve("11/"+FILE+"-v1.part")));
    }
    @Test void existingArchiveMustBeRevalidatedBeforeOpeningAnotherRemoteDownload()throws Exception {
        transfer(WeDriveDownloadTest.DATA);
        var ex=assertThrows(SafeWeDriveHttp.Failure.class,()->transfer(WeDriveDownloadTest.DATA));assertEquals("WEDRIVE_DOWNLOAD_NOT_CONSUMED",ex.code);
        try(var verified=store.openVerified(spec)){assertArrayEquals(WeDriveDownloadTest.DATA,verified.body().readAllBytes());}
    }
}
