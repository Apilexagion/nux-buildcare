package cn.meijia.buildcare;

import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 公司 NAS/SMB 共享持久化实现，替代企微微盘。
 * 上传链路仍复用 FileService 的本地暂存、合并、分片、租约、容量与恢复机制；
 * 仅把「持久化目标」从微盘改为 NAS 分类目录：工程/上传人员/YYYYMM/<file-id>.<ext>。
 * 返回纯 ASCII 句柄 buildcare-&lt;file-id&gt;.&lt;ext&gt; 写入 files.wedrive_file_id（该列字符集为 ascii，不能存中文路径）；
 * verify/download 由句柄查元数据还原中文分类路径再读回校验 SHA-256。
 * 通过 NAS_PERSISTENCE_ENABLED=true 启用，与 TencentWeDriveGateway 互斥。
 */
@Component
@ConditionalOnProperty(name = "NAS_PERSISTENCE_ENABLED", havingValue = "true")
public class NasPersistenceGateway implements WeDriveGateway {
    static final String ENABLED_KEY = "NAS_PERSISTENCE_ENABLED";
    static final String ROOT_KEY = "NAS_STORAGE_ROOT";
    private static final java.util.regex.Pattern REMOTE_NAME =
            java.util.regex.Pattern.compile("^buildcare-([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})\\.(jpg|png|webp)$");
    private static final java.util.regex.Pattern ILLEGAL = java.util.regex.Pattern.compile("[<>:\"/\\\\|?*\\x00-\\x1f\\x7f]");
    private static final java.util.Set<String> RESERVED = java.util.Set.of("CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9");

    private final JdbcTemplate jdbc;
    private final Path root;
    private final Clock clock;

    @Autowired
    public NasPersistenceGateway(JdbcTemplate jdbc, Environment env, Clock clock) {
        this(jdbc, rootFrom(env.getProperty(ROOT_KEY)), clock);
    }

    NasPersistenceGateway(JdbcTemplate jdbc, Path root, Clock clock) {
        this.jdbc = jdbc;
        this.root = root;
        this.clock = clock;
    }

    private static Path rootFrom(String value) {
        if (value == null || value.isBlank()) return null;
        return Path.of(value).toAbsolutePath().normalize();
    }

    @Override
    public boolean configured() {
        try {
            return root != null && Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) && Files.isWritable(root);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** 由纯 ASCII 句柄查元数据还原中文分类相对路径；verify/download 与 upload 共用同一套路径规则。 */
    String relativeFrom(String remoteName) {
        if (!configured()) throw new SafeWeDriveHttp.Failure("NAS_STORAGE_NOT_CONFIGURED");
        String id = fileId(remoteName);
        String ext = remoteName.substring(remoteName.lastIndexOf('.') + 1);
        List<Meta> rows = jdbc.query(
                "SELECT p.name, u.display_name, f.created_at FROM files f "
                        + "LEFT JOIN projects p ON p.id=f.project_id "
                        + "LEFT JOIN p0_users u ON u.id=f.uploader_id WHERE f.id=?",
                (r, n) -> new Meta(r.getString(1), r.getString(2), r.getTimestamp(3)), id);
        if (rows.size() != 1 || rows.get(0).createdAt() == null) throw new SafeWeDriveHttp.Failure("NAS_META_UNAVAILABLE");
        Meta meta = rows.get(0);
        String ym = java.time.LocalDateTime.ofInstant(meta.createdAt().toInstant(), ZoneId.systemDefault())
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMM", Locale.ROOT));
        return segment(meta.projectName(), "未命名工程") + "/"
                + segment(meta.uploaderName(), "未命名人员") + "/" + ym + "/" + id + "." + ext;
    }

    @Override
    public String upload(Path source, String remoteName, long bytes, String sha256) {
        if (!configured()) throw new SafeWeDriveHttp.Failure("NAS_STORAGE_NOT_CONFIGURED");
        String id = fileId(remoteName);
        String relative = relativeFrom(remoteName);
        Path target = resolveInsideRoot(relative);
        try {
            if (Files.size(source) != bytes || !FileStore.sha256(source).equals(sha256))
                throw new SafeWeDriveHttp.Failure("FILE_SOURCE_CHANGED");
            Files.createDirectories(target.getParent());
            Path temp = target.getParent().resolve("pending-" + UUID.randomUUID());
            try {
                try (FileChannel in = FileChannel.open(source, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
                     FileChannel out = FileChannel.open(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                    long total = 0;
                    java.nio.ByteBuffer buffer = java.nio.ByteBuffer.allocate(65536);
                    while (true) {
                        int n = in.read(buffer);
                        if (n < 0) break;
                        total += n;
                        if (total > bytes) throw new IOException("NAS_WRITE_SIZE_MISMATCH");
                        buffer.flip();
                        while (buffer.hasRemaining()) out.write(buffer);
                        buffer.clear();
                    }
                    out.force(true);
                    if (total != bytes || !FileStore.sha256(temp).equals(sha256)) throw new IOException("NAS_WRITE_DIGEST_MISMATCH");
                }
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    Files.deleteIfExists(temp);
                    if (Files.size(target) != bytes || !FileStore.sha256(target).equals(sha256))
                        throw new IOException("NAS_TARGET_CONFLICT");
                } else {
                    try {
                        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
                    } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                        Files.move(temp, target);
                    }
                    FileStore.sync(target.getParent());
                }
            } catch (IOException | RuntimeException ex) {
                Files.deleteIfExists(temp);
                throw ex;
            }
            return remoteName;
        } catch (IOException ex) {
            throw new SafeWeDriveHttp.Failure("NAS_WRITE_FAILED");
        }
    }

    @Override
    public void verify(String remoteId, long bytes, String sha256) {
        Path target = resolveInsideRoot(relativeFrom(remoteId));
        try {
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(target) != bytes || !FileStore.sha256(target).equals(sha256))
                throw new SafeWeDriveHttp.Failure("NAS_VERIFY_MISMATCH");
        } catch (IOException ex) {
            throw new SafeWeDriveHttp.Failure("NAS_VERIFY_UNAVAILABLE");
        }
    }

    @Override
    public <T> T download(String remoteId, long bytes, String sha256, DownloadReader<T> reader) {
        Path target = resolveInsideRoot(relativeFrom(remoteId));
        try {
            if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                    || Files.size(target) != bytes || !FileStore.sha256(target).equals(sha256))
                throw new SafeWeDriveHttp.Failure("NAS_DOWNLOAD_MISMATCH");
            try (InputStream in = Files.newInputStream(target, LinkOption.NOFOLLOW_LINKS)) {
                return reader.read(in);
            }
        } catch (IOException ex) {
            throw new SafeWeDriveHttp.Failure("NAS_DOWNLOAD_UNAVAILABLE");
        }
    }

    private Path resolveInsideRoot(String relative) {
        if (root == null || relative == null || relative.isBlank() || relative.length() > 480)
            throw new SafeWeDriveHttp.Failure("NAS_KEY_INVALID");
        String[] parts = relative.split("/", -1);
        Path cursor = root;
        for (String part : parts) {
            if (part.isEmpty() || part.equals(".") || part.equals("..") || ILLEGAL.matcher(part).find())
                throw new SafeWeDriveHttp.Failure("NAS_KEY_INVALID");
            cursor = cursor.resolve(part);
        }
        Path normalized = cursor.normalize();
        if (!normalized.startsWith(root) || normalized.equals(root)) throw new SafeWeDriveHttp.Failure("NAS_KEY_INVALID");
        return normalized;
    }

    private static String segment(String raw, String fallback) {
        if (raw == null) return fallback;
        String cleaned = ILLEGAL.matcher(raw.strip()).replaceAll("_").replaceAll("\\.{2,}", "_").replaceAll("^\\.+|\\.+$", "").strip();
        if (cleaned.isEmpty()) return fallback;
        if (cleaned.length() > 60) cleaned = cleaned.substring(0, 60).strip();
        if (RESERVED.contains(cleaned.toUpperCase(Locale.ROOT))) cleaned = "_" + cleaned;
        return cleaned;
    }

    private static String fileId(String remoteName) {
        if (remoteName == null) throw new SafeWeDriveHttp.Failure("NAS_REMOTE_NAME_INVALID");
        java.util.regex.Matcher m = REMOTE_NAME.matcher(remoteName);
        if (!m.matches()) throw new SafeWeDriveHttp.Failure("NAS_REMOTE_NAME_INVALID");
        return m.group(1);
    }

    private record Meta(String projectName, String uploaderName, java.sql.Timestamp createdAt) {}
    @Override public String toString() { return "NasPersistenceGateway[redacted]"; }
}
