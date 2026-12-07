package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.file.*;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class FileStoreTest {
    @TempDir Path directory;FileStore store;String id;
    static FileSettings settings(Path root){return new FileSettings(new MockEnvironment().withProperty("FILES_STORAGE_ROOT",root.toString()),OAuthStateStoreTest.settings());}
    @BeforeEach void setup(){store=new FileStore(settings(directory.resolve("storage")));id=UUID.randomUUID().toString();}
    static String hash(byte[] b){return FileStore.hex(FileStore.digest().digest(b));}
    @Test void durablePartsResumeAndAssembleIdempotently()throws Exception{
        byte[] a={1,2},b={3,4,5},all={1,2,3,4,5};store.commitPart(id,1,store.receive(id,new ByteArrayInputStream(a),2,hash(a)));store.commitPart(id,1,store.receive(id,new ByteArrayInputStream(a),2,hash(a)));store.commitPart(id,2,store.receive(id,new ByteArrayInputStream(b),3,hash(b)));
        Path original=store.assemble(id,2,5,hash(all));assertArrayEquals(all,Files.readAllBytes(original));assertEquals(original,store.assemble(id,2,5,hash(all)));assertEquals(1,Files.getAttribute(original,"unix:nlink"));
    }
    @Test void differentRetryDoesNotReplaceExistingPart()throws Exception{
        byte[] a={1},b={2};store.commitPart(id,1,store.receive(id,new ByteArrayInputStream(a),1,hash(a)));var received=store.receive(id,new ByteArrayInputStream(b),1,hash(b));assertEquals("PART_CONFLICT",assertThrows(ApiException.class,()->store.commitPart(id,1,received)).code());store.discard(received);assertArrayEquals(a,Files.readAllBytes(store.path(id,"part-1")));
    }
    @Test void overlongShortAndWrongDigestNeverCommit()throws Exception{
        assertThrows(ApiException.class,()->store.receive(id,new ByteArrayInputStream(new byte[3]),2,hash(new byte[2])));assertThrows(ApiException.class,()->store.receive(id,new ByteArrayInputStream(new byte[1]),2,hash(new byte[2])));assertThrows(ApiException.class,()->store.receive(id,new ByteArrayInputStream(new byte[]{1}),1,hash(new byte[]{2})));try(var files=Files.list(store.directory(id))){assertEquals(0,files.count());}
    }
    @Test void invalidKeysAndAncestorSymlinksAreRejected()throws Exception{
        assertThrows(ApiException.class,()->store.directory("../escape"));assertThrows(IOException.class,()->store.path(id,"../original"));Path outside=directory.resolve("outside");Files.createDirectory(outside);Files.createSymbolicLink(directory.resolve("linked"),outside);FileStore linked=new FileStore(settings(directory.resolve("linked/sub")));assertThrows(IOException.class,()->linked.path(id,"original"));
    }
    @Test void fileSymlinksAndHardlinksAreRejected()throws Exception{
        Path outside=directory.resolve("outside");Files.write(outside,new byte[]{1});Path original=store.path(id,"original");Files.createSymbolicLink(original,outside);assertThrows(IOException.class,()->store.path(id,"original"));Files.delete(original);Files.createLink(original,outside);assertThrows(IOException.class,()->store.path(id,"original"));
    }
    @Test void wholeFileDigestFailureLeavesPartsWithoutCommittedOriginal()throws Exception{
        byte[] data={1,2};store.commitPart(id,1,store.receive(id,new ByteArrayInputStream(data),2,hash(data)));assertEquals("FILE_DIGEST_MISMATCH",assertThrows(ApiException.class,()->store.assemble(id,1,2,hash(new byte[]{2,1}))).code());assertFalse(Files.exists(store.path(id,"original")));assertTrue(Files.exists(store.path(id,"part-1")));
    }
}
