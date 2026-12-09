package cn.meijia.buildcare;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ArchiveWorkerSettingsTest {
    static Map<String,String> valid(){return new HashMap<>(Map.of("NAS_ARCHIVE_ENABLED","true","NAS_ARCHIVE_ROOT","/mnt/buildcare-nas/archive","NAS_ARCHIVE_MOUNT","/mnt/buildcare-nas","NAS_ARCHIVE_SOURCE","nas.company.test:/buildcare","NAS_ARCHIVE_FS","nfs4","NAS_ARCHIVE_IDENTITY","a31ee106-134e-4a9c-8b17-f66767c081f6"));}
    @Test void disabledDoesNotParseUnrelatedPaths(){assertFalse(ArchiveWorkerSettings.from(Map.of("NAS_ARCHIVE_ROOT","secret\\bad"),"Windows 11").enabled());}
    @Test void cleanupCannotBeEnabledWhileWorkerIsDisabled(){assertThrows(IllegalArgumentException.class,()->ArchiveWorkerSettings.from(Map.of("NAS_ARCHIVE_ENABLED","false","NAS_CLEANUP_ENABLED","true"),"Windows 11"));}
    @Test void defaultIsDisabled(){assertFalse(ArchiveWorkerSettings.from(Map.of(),"Linux").enabled());}
    @Test void enabledLinuxDefaultsAreBounded(){var s=ArchiveWorkerSettings.from(valid(),"Linux");assertTrue(s.enabled());assertEquals(900,s.leaseSeconds());assertEquals(20,s.batchSize());assertEquals(240,s.cycleBudget().toSeconds());assertFalse(s.toString().contains("company"));}
    @Test void cifsIsExplicitlyAccepted(){var v=valid();v.put("NAS_ARCHIVE_FS","cifs");v.put("NAS_ARCHIVE_SOURCE","//nas.company.test/buildcare");assertTrue(ArchiveWorkerSettings.from(v,"Linux").enabled());}
    @Test void chineseSmbShareAndNfsExportWithSpacesMatchDecodedMountinfo()throws Exception {
        for(String fs:List.of("cifs","smb3","nfs","nfs4")){
            var v=valid();String source=Set.of("cifs","smb3").contains(fs)?"//10.126.126.2/10 工程部":"nas.company.test:/工程部/项目 文件";
            v.put("NAS_ARCHIVE_FS",fs);v.put("NAS_ARCHIVE_SOURCE",source);v.put("NAS_HISTORY_ENABLED","true");
            var worker=ArchiveWorkerSettings.from(v,"Linux");var history=ArchiveWorkerSettings.forHistory(v,"Linux");
            String mountinfo="7 1 0:9 / /mnt/buildcare-nas rw - "+fs+" "+source.replace(" ","\\040")+" rw\n";
            var actual=LinuxNasMountProbe.select(mountinfo,worker.root());
            assertEquals(source,worker.source());assertEquals(worker.source(),actual.source());assertEquals(history.source(),actual.source());
            assertEquals(worker.mount(),actual.point());assertEquals(worker.fs(),actual.fs());assertFalse(worker.toString().contains("工程部"));
        }
    }
    @Test void sourceSpacesDoNotAllowControlCharactersOrWhitespaceInHost(){
        for(String source:List.of("//nas company.test/10 工程部","//nas\tcompany.test/工程部","//nas.company.test/工程\n部","//nas.company.test/工程\r部","//nas.company.test/工程\0部","//nas.company.test/工程\u007f部","//nas.company.test/工程\\040部"," //nas.company.test/工程部","//nas.company.test/工程部 ")){
            var v=valid();v.put("NAS_ARCHIVE_FS","cifs");v.put("NAS_ARCHIVE_SOURCE",source);
            assertThrows(IllegalArgumentException.class,()->ArchiveWorkerSettings.from(v,"Linux"));
        }
        var v=valid();v.put("NAS_ARCHIVE_SOURCE","nas company.test:/工程部");assertThrows(IllegalArgumentException.class,()->ArchiveWorkerSettings.from(v,"Linux"));
    }
    @Test void windowsCannotClaimNetworkMount(){assertThrows(IllegalArgumentException.class,()->ArchiveWorkerSettings.from(valid(),"Windows 11"));}
    @Test void localFilesystemCannotClaimNas(){var v=valid();v.put("NAS_ARCHIVE_FS","ext4");assertThrows(IllegalArgumentException.class,()->ArchiveWorkerSettings.from(v,"Linux"));}
    @Test void malformedPathsFailClosed(){for(String path:List.of("relative","/mnt/buildcare-nas/../archive","/mnt//buildcare-nas/archive","C:\\nas\\archive","/mnt/buildcare-nas","/mnt/buildcare-nas/archive/")){var v=valid();v.put("NAS_ARCHIVE_ROOT",path);assertThrows(IllegalArgumentException.class,()->ArchiveWorkerSettings.from(v,"Linux"),path);}}
    @Test void mountSourceAndIdentityAreMandatory(){for(String key:List.of("NAS_ARCHIVE_MOUNT","NAS_ARCHIVE_SOURCE","NAS_ARCHIVE_FS","NAS_ARCHIVE_IDENTITY")){var v=valid();v.remove(key);assertThrows(IllegalArgumentException.class,()->ArchiveWorkerSettings.from(v,"Linux"));}}
    @Test void boundsAndCleanupAreNotSilentlyClamped(){for(var pair:List.of(Map.entry("NAS_ARCHIVE_BATCH","101"),Map.entry("NAS_ARCHIVE_RECONCILE_PAGES","0"),Map.entry("NAS_ARCHIVE_CYCLE_SECONDS","241"),Map.entry("NAS_ARCHIVE_LEASE_SECONDS","299"),Map.entry("NAS_CLEANUP_ENABLED","true"),Map.entry("NAS_ARCHIVE_ENABLED","TRUE"))){var v=valid();v.put(pair.getKey(),pair.getValue());assertThrows(IllegalArgumentException.class,()->ArchiveWorkerSettings.from(v,"Linux"));}}
    @Test void historyAndWorkerEnableSeparately(){var v=valid();assertFalse(ArchiveWorkerSettings.forHistory(v,"Linux").enabled());v.put("NAS_ARCHIVE_ENABLED","false");v.put("NAS_HISTORY_ENABLED","true");assertFalse(ArchiveWorkerSettings.from(v,"Linux").enabled());assertTrue(ArchiveWorkerSettings.forHistory(v,"Linux").enabled());}
}
