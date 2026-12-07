package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LinuxNasMountProbeTest {
    @TempDir Path temporary;
    @Test void longestMountWinsAndLocalNestedMountIsNotNetwork(){
        String text="1 0 0:1 / / rw - overlay overlay rw\n2 1 0:2 / /nas rw - nfs4 nas.example:/archive rw\n3 2 0:3 / /nas/project rw - tmpfs tmpfs rw\n";
        var selected=assertDoesNotThrow(()->LinuxNasMountProbe.select(text,Path.of("/nas/project/files")));assertEquals("tmpfs",selected.fs());assertEquals(Path.of("/nas/project"),selected.point());
    }
    @Test void escapedMountPointAndSourceAreDecoded(){String text="2 1 0:2 / /nas/company\\040files rw - cifs //nas.example/company\\040files rw\n";var selected=assertDoesNotThrow(()->LinuxNasMountProbe.select(text,Path.of("/nas/company files/archive")));assertEquals(Path.of("/nas/company files"),selected.point());assertEquals("//nas.example/company files",selected.source());}
    @Test void siblingPrefixAndMalformedLinesDoNotMatch(){assertNull(assertDoesNotThrow(()->LinuxNasMountProbe.select("garbage\n2 1 0:2 / /nas/a rw - nfs nas:/a rw\n",Path.of("/nas/ab/archive"))));}
    @Test void malformedKernelEscapesFailClosed(){var failure=assertThrows(NasArchiveStore.ArchiveFailure.class,()->LinuxNasMountProbe.select("2 1 0:2 / /nas/\\bad rw - nfs nas:/a rw\n",Path.of("/nas/a")));assertEquals("NAS_MOUNTINFO_INVALID",failure.code());}
    @Test void localDirectoryCannotBePromotedByNetworkLookingConfig(){var probe=new LinuxNasMountProbe(Path.of("/"),"nas.example:/archive","nfs4",UUID.randomUUID());var failure=assertThrows(NasArchiveStore.ArchiveFailure.class,()->probe.online(temporary,true));assertEquals("NAS_NETWORK_MOUNT_UNVERIFIED",failure.code());assertFalse(probe.toString().contains("nas.example"));assertNull(failure.getCause());}
    @Test void configRequiresAbsoluteNormalizedMountAndKnownNetworkType(){for(String type:List.of("overlay","tmpfs","ext4","fuse"))assertThrows(IllegalArgumentException.class,()->new LinuxNasMountProbe(Path.of("/nas"),"fixture",type,UUID.randomUUID()));assertThrows(IllegalArgumentException.class,()->new LinuxNasMountProbe(Path.of("relative"),"fixture","nfs",UUID.randomUUID()));assertThrows(IllegalArgumentException.class,()->new LinuxNasMountProbe(Path.of("/nas/../nas"),"fixture","nfs",UUID.randomUUID()));}
    @Test void mountinfoNfsAndCifsSourcesRemainExact(){for(String fs:List.of("nfs","nfs4","cifs","smb3")){var selection=assertDoesNotThrow(()->LinuxNasMountProbe.select("7 1 0:9 / /archive rw - "+fs+" fixture:/exact rw\n",Path.of("/archive/project")));assertEquals(fs,selection.fs());assertEquals("fixture:/exact",selection.source());}}
}
