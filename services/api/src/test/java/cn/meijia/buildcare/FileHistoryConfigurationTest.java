package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.nio.file.*;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class FileHistoryConfigurationTest {
    @TempDir Path temporary;
    @Test void historyIsDisabledByDefaultAndDoesNotParseOrTouchNasPaths()throws Exception{
        Path absent=temporary.resolve("never-created");var env=new MockEnvironment().withProperty("NAS_ARCHIVE_ROOT",absent.toString()).withProperty("NAS_ARCHIVE_ENABLED","true");var provider=new FileHistoryConfiguration().nasHistoryProvider(env,Clock.systemUTC());
        assertFalse(provider.configured());assertThrows(IOException.class,()->provider.open(null,null,null));assertFalse(Files.exists(absent));
    }
    @Test void enabledHistoryUsesLazyReadOnlyPreflightAndDoesNotCreateMissingLayout()throws Exception{
        Path mount=temporary.resolve("mount"),root=mount.resolve("archive");var env=new MockEnvironment().withProperty("NAS_HISTORY_ENABLED","true").withProperty("NAS_ARCHIVE_ENABLED","false").withProperty("NAS_ARCHIVE_ROOT",root.toString()).withProperty("NAS_ARCHIVE_MOUNT",mount.toString()).withProperty("NAS_ARCHIVE_SOURCE","fixture-nas:/buildcare").withProperty("NAS_ARCHIVE_FS","nfs4").withProperty("NAS_ARCHIVE_IDENTITY",UUID.randomUUID().toString());
        var provider=new FileHistoryConfiguration().nasHistoryProvider(env,Clock.systemUTC());assertTrue(provider.configured());assertFalse(Files.exists(mount));IOException error=assertThrows(IOException.class,()->provider.open(null,null,null));assertEquals("ARCHIVE_NAS_LAYOUT_UNVERIFIED",error.getMessage());assertNull(error.getCause());assertFalse(Files.exists(mount));
    }
    @Test void historySwitchRejectsAmbiguousBooleanRatherThanEnablingIt(){assertThrows(IllegalArgumentException.class,()->new FileHistoryConfiguration().nasHistoryProvider(new MockEnvironment().withProperty("NAS_HISTORY_ENABLED","yes"),Clock.systemUTC()));}
}
