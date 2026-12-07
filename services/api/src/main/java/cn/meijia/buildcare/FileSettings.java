package cn.meijia.buildcare;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** 独立文件设置；未配置外部能力时保留本地会话并明确失败，不回退为成功。 */
@Component
public class FileSettings {
    private final Environment env;
    private final P0Settings p0;
    public FileSettings(Environment env, P0Settings p0) { this.env=env; this.p0=p0; }
    public Path root() { return Path.of(env.getProperty("FILES_STORAGE_ROOT", ".runtime/files")).toAbsolutePath().normalize(); }
    public boolean enabled() { return env.getProperty("WEDRIVE_ENABLED", Boolean.class, false); }
    public boolean workerEnabled() { return env.getProperty("FILES_WORKER_ENABLED", Boolean.class, true); }
    public String spaceId() { return env.getProperty("WEDRIVE_SPACE_ID", p0.wedrive()==null?"":p0.wedrive().spaceId()); }
    public String folderId() { return env.getProperty("WEDRIVE_FOLDER_ID", ""); }
    public String secret() { String value=env.getProperty("WECOM_WEDRIVE_SECRET");return P0Settings.present(value)?value:p0.wecom()==null?"":p0.wecom().secret(); }
    public String corpId() { return p0.wecom()==null?"":p0.wecom().corpId(); }
    public List<String> downloadHosts() { return Arrays.stream(env.getProperty("WEDRIVE_DOWNLOAD_HOSTS", "").split(",")).map(String::strip).filter(s->!s.isEmpty()).map(s->s.toLowerCase(Locale.ROOT)).distinct().toList(); }
    public boolean downloadHostsValid() { List<String> hosts=downloadHosts();return !hosts.isEmpty()&&hosts.stream().allMatch(FileSettings::downloadHostValid); }
    static boolean downloadHostValid(String host) {
        if(host==null||host.length()>253||!host.contains(".")||host.matches("[0-9.]+"))return false;
        for(String label:host.split("\\.",-1))if(label.length()>63||!label.matches("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?"))return false;
        return true;
    }
    public long maxPixels() { return Math.min(40000000L, Math.max(1000000L, env.getProperty("FILES_MAX_PIXELS", Long.class, 20000000L))); }
    @Override public String toString() { return "FileSettings[redacted]"; }
}
