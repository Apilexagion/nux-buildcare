package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class NasPersistenceGatewayTest {
    private static final String ID = "12345678-1234-1234-1234-1234567890ab";
    private static final String REMOTE = "buildcare-" + ID + ".jpg";

    private static JdbcTemplate meta(String project, String uploader) {
        Timestamp at = Timestamp.from(Instant.parse("2026-12-29T07:00:00Z"));
        return new JdbcTemplate() {
            @Override public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
                assertTrue(sql.contains("LEFT JOIN projects"));
                assertEquals(ID, args[0]);
                try { return List.of(mapper.mapRow(result(project, uploader, at), 0)); }
                catch (Exception ex) { throw new IllegalStateException(ex); }
            }
        };
    }

    private static java.sql.ResultSet result(String project, String uploader, Timestamp at) {
        return (java.sql.ResultSet) java.lang.reflect.Proxy.newProxyInstance(
                NasPersistenceGatewayTest.class.getClassLoader(), new Class<?>[]{java.sql.ResultSet.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getString" -> (args[0] instanceof Integer i && i == 1) || "name".equals(args[0]) ? project : uploader;
                    case "getTimestamp" -> at;
                    default -> null;
                });
    }

    private static byte[] sample() { return new byte[]{1, 2, 3, 4, 5, 6, 7, 8}; }
    private static String sha(byte[] b) { try { return FileStore.sha256(write(b)); } catch (Exception ex) { throw new IllegalStateException(ex); } }
    private static Path write(byte[] b) throws Exception {
        Path p = Files.createTempFile("nas-src-", ".bin");
        Files.write(p, b);
        return p;
    }

    @Test void uploadClassifiesByProjectUploaderMonthAndVerifiesDigest() throws Exception {
        Path root = Files.createTempDirectory("nas-root-");
        byte[] data = sample();
        Path src = write(data);
        NasPersistenceGateway gw = new NasPersistenceGateway(meta("滨江一号项目", "张三"), root, java.time.Clock.systemUTC());
        assertTrue(gw.configured());
        assertEquals(REMOTE, gw.upload(src, REMOTE, data.length, sha(data)), "写入 wedrive_file_id 的句柄必须是纯 ASCII");
        String relative = "滨江一号项目/张三/202612/" + ID + ".jpg";
        assertEquals(relative, gw.relativeFrom(REMOTE));
        Path target = root.resolve(relative);
        assertArrayEquals(data, Files.readAllBytes(target));
        gw.verify(REMOTE, data.length, sha(data));
        assertThrows(SafeWeDriveHttp.Failure.class, () -> gw.verify(REMOTE, data.length, "0".repeat(64)));
    }

    @Test void unsafeProjectAndUploaderNamesAreSanitized() throws Exception {
        Path root = Files.createTempDirectory("nas-root-");
        byte[] data = sample();
        Path src = write(data);
        NasPersistenceGateway gw = new NasPersistenceGateway(meta("../../etc\\passwd", "CON/.."), root, java.time.Clock.systemUTC());
        assertEquals(REMOTE, gw.upload(src, REMOTE, data.length, sha(data)));
        String relative = gw.relativeFrom(REMOTE);
        assertFalse(relative.contains(".."));
        assertFalse(relative.contains("\\"));
        assertTrue(Files.isRegularFile(root.resolve(relative)));
        assertTrue(relative.contains("etc_passwd"), "连续点应被清除: " + relative);

        NasPersistenceGateway reservedGw = new NasPersistenceGateway(meta("项目", "CON"), root, java.time.Clock.systemUTC());
        assertEquals(REMOTE, reservedGw.upload(src, REMOTE, data.length, sha(data)));
        assertTrue(reservedGw.relativeFrom(REMOTE).contains("/_CON/"), "纯保留名应加前缀");
    }

    @Test void unconfiguredOrInvalidKeysFailClosed() {
        byte[] data = sample();
        NasPersistenceGateway gw = new NasPersistenceGateway(meta("p", "u"), (Path) null, java.time.Clock.systemUTC());
        assertFalse(gw.configured());
        assertThrows(SafeWeDriveHttp.Failure.class, () -> gw.upload(Path.of("x"), REMOTE, data.length, sha(data)));
        Path root = Path.of("").toAbsolutePath();
        NasPersistenceGateway gw2 = new NasPersistenceGateway(meta("p", "u"), root, java.time.Clock.systemUTC());
        assertThrows(SafeWeDriveHttp.Failure.class, () -> gw2.verify("../../etc/passwd", 1, "a".repeat(64)));
        assertThrows(SafeWeDriveHttp.Failure.class, () -> gw2.verify("/absolute/path", 1, "a".repeat(64)));
    }

    @Test void remoteNameMustMatchGeneratedFormat() throws Exception {
        Path root = Files.createTempDirectory("nas-root-");
        byte[] data = sample();
        Path src = write(data);
        NasPersistenceGateway gw = new NasPersistenceGateway(meta("p", "u"), root, java.time.Clock.systemUTC());
        assertThrows(SafeWeDriveHttp.Failure.class, () -> gw.upload(src, "../evil.jpg", data.length, sha(data)));
        assertThrows(SafeWeDriveHttp.Failure.class, () -> gw.upload(src, "buildcare-" + ID + ".exe", data.length, sha(data)));
    }
}
