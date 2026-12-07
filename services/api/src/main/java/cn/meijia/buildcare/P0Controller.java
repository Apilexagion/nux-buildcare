package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class P0Controller {
    public static final long MAX_FILE_BYTES = 52_428_800L;
    public record Check(String id, String name, String status, String detail) {}
    public record Storage(long maxFileBytes, boolean autoCleanupEnabled) {}
    public record Status(String phase, String overall, List<Check> checks, Map<String, Boolean> capabilities, Storage storage) {}
    public record LoginCapabilities(Map<String, Boolean> capabilities) {}
    private final JdbcTemplate jdbc;
    private final P0Settings settings;
    private final AuthService auth;
    public P0Controller(JdbcTemplate jdbc, P0Settings settings, AuthService auth) { this.jdbc = jdbc; this.settings = settings; this.auth = auth; }

    @GetMapping("/health") public ResponseEntity<Map<String, String>> health() {
        return databaseAvailable() ? ResponseEntity.ok(Map.of("status", "UP"))
                : ResponseEntity.status(503).body(Map.of("status", "DOWN"));
    }
    @GetMapping("/p0/status") public LoginCapabilities loginCapabilities() {
        return new LoginCapabilities(capabilities());
    }
    @GetMapping("/p0/status/details") public Status status(HttpServletRequest request) {
        auth.requireSuperAdmin(request);
        List<Check> checks = new ArrayList<>();
        boolean database = databaseAvailable();
        checks.add(new Check("mysql_flyway", "MySQL 与数据库迁移", database ? "LOCAL_VERIFIED" : "BLOCKED",
                database ? "当前进程可连接 MySQL，Flyway 成功迁移记录可读取；不代表备份恢复已验收" : "数据库连接或迁移记录不可用"));
        checks.add(configured("public_ingress", "公网 HTTPS 入口", settings.publicUrlConfigured(), "域名已配置，尚未验证 ECS、EasyTier 与真机公网链路"));
        boolean egress = settings.egressProxyConfigured();
        checks.add(configured("fixed_egress", "受控固定出口", egress, "代理参数已配置，尚未验证实际出口 IP、目标限制和服务认证"));
        checks.add(configured("wecom_oauth", "企业微信身份认证", settings.configured(Provider.WECOM), "配置齐备，尚未通过 Android/iOS 企微真实 OAuth 验收"));
        checks.add(configured("wechat_oauth", "普通微信身份绑定", settings.configured(Provider.WECHAT), "配置齐备，尚未通过未关注服务号客户的真机 OAuth 与邀请验收"));
        boolean wedrive = settings.wedrive() != null && P0Settings.present(settings.wedrive().spaceId()) && settings.configured(Provider.WECOM);
        checks.add(configured("wedrive", "微盘 50MiB 读写与配额", wedrive, "空间参数已配置，微盘适配和真实权限、上传下载、配额、回收站尚未验证"));
        checks.add(new Check("mobile_photo", "真机拍照与预览", "NOT_RUN", "待 Android/iOS 微信及企微拍照、相册多选和预览实测"));
        checks.add(new Check("nas_archive", "NAS 归档与清理后回读", "NOT_RUN", "待 NAS 实际拉取、SHA-256 校验、凭证续签、独立备份及旧图回读"));
        checks.add(new Check("safe_cleanup", "安全清理与容量释放", "BLOCKED", "自动清理固定关闭，待 NAS、独立备份及微盘真实释放容量验证"));
        checks.add(new Check("cold_start", "冷启动与无人值守恢复", "NOT_RUN", "待真实冷启动、无人登录和断网恢复记录"));
        return new Status("P0", "BLOCKED", List.copyOf(checks), capabilities(), new Storage(MAX_FILE_BYTES, false));
    }
    private Map<String, Boolean> capabilities() { return Map.of("wecom", settings.configured(Provider.WECOM), "wechat", settings.configured(Provider.WECHAT)); }
    private Check configured(String id, String name, boolean configured, String detail) {
        return new Check(id, name, configured ? "CONFIGURED_UNVERIFIED" : "NOT_CONFIGURED", configured ? detail : "必需配置尚未齐备；未执行真实接入验证");
    }
    private boolean databaseAvailable() {
        try {
            Integer version = jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success=1 AND version='1'", Integer.class);
            return version != null && version > 0;
        } catch (DataAccessException ex) { return false; }
    }
}
