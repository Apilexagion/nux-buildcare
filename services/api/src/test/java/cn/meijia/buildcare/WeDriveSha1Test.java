package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WeDriveSha1Test {
    @TempDir Path directory;
    @Test void officialCumulativeBlockVectorIsNotIndependentChunkHashes()throws Exception{
        byte[] pattern="1234567890\r\n".getBytes(StandardCharsets.US_ASCII),data=new byte[5999998];for(int i=0;i<data.length;i++)data[i]=pattern[i%pattern.length];Path p=directory.resolve("vector");Files.write(p,data);
        var result=WeDriveSha1.manifest(p);assertEquals(data.length,result.bytes());assertEquals(FileStore.sha256(p),result.sha256());
        assertEquals(List.of("5186fee37e9f7e77a1f6bea8d4e32638d5186d44","cf540965f3190bc0c6367147ab0ac64dc9eff6a0","bda1e884e1cb23a5cbdea73d2e00e23baa72d2f5"),result.blocks());
    }
    @Test void smallAndExactBlockFinalDigestUsesStandardSha1()throws Exception{
        for(byte[] data:List.of("abc".getBytes(StandardCharsets.US_ASCII),new byte[2097152])){Path p=directory.resolve("single");Files.write(p,data);assertEquals(List.of(FileStore.hex(MessageDigest.getInstance("SHA-1").digest(data))),WeDriveSha1.manifest(p).blocks());}
    }
    @Test void maximumSizeHasTwentyFivePartsAndEmptyOrOversizedRejected()throws Exception{
        Path p=directory.resolve("boundary");try(var file=new java.io.RandomAccessFile(p.toFile(),"rw")){file.setLength(52428800);}assertEquals(25,WeDriveSha1.manifest(p).blocks().size());
        try(var file=new java.io.RandomAccessFile(p.toFile(),"rw")){file.setLength(52428801);}assertThrows(java.io.IOException.class,()->WeDriveSha1.manifest(p));Files.write(p,new byte[0]);assertThrows(java.io.IOException.class,()->WeDriveSha1.manifest(p));
    }
}
