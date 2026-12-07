package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** Real local filesystem only; local receipts remain nasVerified=false. */
class NasHistoryExactReadTest {
    @TempDir Path temporary;
    final String file="11000000-0000-4000-8000-000000000001",project="22000000-0000-4000-8000-000000000001",identity="33000000-0000-4000-8000-000000000001";
    final byte[] data={7,8,9,10};Path root;NasArchiveStore store;NasArchiveStore.ArchiveSpec spec;NasArchiveStore.ArchiveReceipt receipt;
    @BeforeEach void setup()throws Exception{
        root=Files.createDirectory(temporary.resolve("nas-fixture"));Files.createDirectory(root.resolve("11"));Files.writeString(root.resolve(".buildcare-nas-id"),"buildcare-nas-v1\n"+identity+"\n");
        store=new NasArchiveStore(root,(path,write)->new NasArchiveStore.MountProof(NasArchiveStore.StorageKind.LOCAL_FIXTURE_UNVERIFIED,identity,"a".repeat(64)),Clock.systemUTC());
        spec=new NasArchiveStore.ArchiveSpec(file,project,1,data.length,NasArchiveStore.sha256(data));receipt=store.archive(spec,()->new ByteArrayInputStream(data));
    }
    @Test void exactReceiptRetainsVerifiedHandleAndReadLockUntilClose()throws Exception{
        var read=store.openVerified(spec,receipt.manifestKey(),receipt.manifestSha256());assertFalse(read.receipt().nasVerified());
        Path original=root.resolve(receipt.objectKey());Files.move(original,original.resolveSibling("retained-original.blob"));Files.write(original,new byte[]{0,0,0,0});
        assertArrayEquals(data,read.body().readAllBytes());assertEquals("NAS_ARCHIVE_BUSY",assertThrows(NasArchiveStore.ArchiveFailure.class,()->store.openVerified(spec)).code());read.close();read.close();
        assertEquals("NAS_SHA256_MISMATCH",assertThrows(NasArchiveStore.ArchiveFailure.class,()->store.openVerified(spec,receipt.manifestKey(),receipt.manifestSha256())).code());
    }
    @Test void wrongManifestKeyOrDigestFailsAndReleasesAllHandles()throws Exception{
        for(String[] pair:List.of(new String[]{receipt.manifestKey(),"0".repeat(64)},new String[]{"11/"+file+"-v1.manifest-"+UUID.randomUUID()+"-verified.json",receipt.manifestSha256()})){
            assertEquals("NAS_RECEIPT_MISMATCH",assertThrows(NasArchiveStore.ArchiveFailure.class,()->store.openVerified(spec,pair[0],pair[1])).code());
            try(var good=store.openVerified(spec,receipt.manifestKey(),receipt.manifestSha256())){assertArrayEquals(data,good.body().readAllBytes());}
        }
    }
    @Test void exactSelectionDoesNotDependOnDirectoryIterationOrder()throws Exception{
        String json=Files.readString(root.resolve(receipt.manifestKey()));String old=receipt.manifestKey().substring(receipt.manifestKey().indexOf(".manifest-")+10,receipt.manifestKey().length()-14),attempt=UUID.randomUUID().toString();
        String nextKey=receipt.manifestKey().replace(old,attempt);byte[] next=json.replace(old,attempt).getBytes(java.nio.charset.StandardCharsets.UTF_8);Files.write(root.resolve(nextKey),next);
        try(var read=store.openVerified(spec,nextKey,NasArchiveStore.sha256(next))){assertEquals(nextKey,read.receipt().manifestKey());assertArrayEquals(data,read.body().readAllBytes());}
    }
    @Test void partialOrMalformedExpectedReceiptNeverOpensHistory()throws Exception{
        for(String[] pair:List.of(new String[]{receipt.manifestKey(),null},new String[]{null,receipt.manifestSha256()},new String[]{receipt.manifestKey(),"A".repeat(64)}))assertEquals("NAS_RECEIPT_MISMATCH",assertThrows(NasArchiveStore.ArchiveFailure.class,()->store.openVerified(spec,pair[0],pair[1])).code());
        try(var read=store.openVerified(spec)){assertArrayEquals(data,read.body().readAllBytes());}
    }
}
