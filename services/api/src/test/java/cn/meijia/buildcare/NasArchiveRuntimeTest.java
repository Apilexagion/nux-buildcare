package cn.meijia.buildcare;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class NasArchiveRuntimeTest {
    @TempDir Path temp;
    ArchiveWorkerSettings settings;NasArchiveStore.MountProbe proof;
    @BeforeEach void layout()throws Exception{Path root=temp.resolve("archive");Files.createDirectory(root);Files.setPosixFilePermissions(root,PosixFilePermissions.fromString("rwx------"));var values=ArchiveWorkerSettingsTest.valid();values.put("NAS_ARCHIVE_MOUNT",temp.toString());values.put("NAS_ARCHIVE_ROOT",root.toString());settings=ArchiveWorkerSettings.from(values,"Linux");Files.writeString(root.resolve(".buildcare-nas-id"),"buildcare-nas-v1\n"+settings.identity()+"\n");Files.setPosixFilePermissions(root.resolve(".buildcare-nas-id"),PosixFilePermissions.fromString("rw-------"));for(int i=0;i<256;i++)Files.createDirectory(root.resolve(String.format("%02x",i)),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));proof=(p,w)->new NasArchiveStore.MountProof(NasArchiveStore.StorageKind.NAS_NETWORK_MOUNT,settings.identity().toString(),"a".repeat(64));}
    @Test void disabledFactoryDoesNoFilesystemIo()throws Exception{assertTrue(NasArchiveRuntime.openStore(ArchiveWorkerSettings.from(Map.of(),"Windows"),Clock.systemUTC()).isEmpty());}
    @Test void verifiesAllPrecreatedShardsWithoutChangingLayout()throws Exception{assertDoesNotThrow(()->NasArchiveRuntime.verifyLayout(settings,proof));try(var files=Files.walk(settings.root())){assertEquals(258,files.count());}}
    @Test void localProofCannotBecomeNas(){assertThrows(java.io.IOException.class,()->NasArchiveRuntime.verifyLayout(settings,(p,w)->new NasArchiveStore.MountProof(NasArchiveStore.StorageKind.LOCAL_FIXTURE_UNVERIFIED,settings.identity().toString(),"a".repeat(64))));}
    @Test void missingShardIsNotCreated()throws Exception{Path shard=settings.root().resolve("fe");Files.delete(shard);assertThrows(java.io.IOException.class,()->NasArchiveRuntime.verifyLayout(settings,proof));assertFalse(Files.exists(shard));}
    @Test void markerWrongIdentityIsRejected()throws Exception{Files.writeString(settings.root().resolve(".buildcare-nas-id"),"buildcare-nas-v1\n00000000-0000-0000-0000-000000000000\n");assertThrows(java.io.IOException.class,()->NasArchiveRuntime.verifyLayout(settings,proof));}
    @Test void shardSymlinkIsRejected()throws Exception{Path shard=settings.root().resolve("fe");Files.delete(shard);Files.createSymbolicLink(shard,settings.root().resolve("ff"));assertThrows(java.io.IOException.class,()->NasArchiveRuntime.verifyLayout(settings,proof));}
    @Test void groupWritableDirectoryIsRejected()throws Exception{Files.setPosixFilePermissions(settings.root().resolve("fe"),PosixFilePermissions.fromString("rwxrwx---"));assertThrows(java.io.IOException.class,()->NasArchiveRuntime.verifyLayout(settings,proof));}
    @Test void historyCanRequireReadOnlyMountProof()throws Exception{NasArchiveStore.MountProbe readonly=(p,write)->{assertFalse(write);return proof.online(p,false);};assertDoesNotThrow(()->NasArchiveRuntime.verifyLayout(settings,readonly,false));}
}
