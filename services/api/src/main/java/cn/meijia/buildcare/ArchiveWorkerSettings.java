package cn.meijia.buildcare;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/** 只读专用变量；关闭时不解析路径、不创建目录、不连接任何外部能力。 */
public record ArchiveWorkerSettings(boolean enabled, Path root, Path mount, String source, String fs,
        UUID identity, int batchSize, int reconcilePages, int leaseSeconds, Duration cycleBudget) {
    public static ArchiveWorkerSettings from(Map<String,String> values, String os) {
        return parse(values,os,"NAS_ARCHIVE_ENABLED");
    }
    public static ArchiveWorkerSettings forHistory(Map<String,String> values,String os) { return parse(values,os,"NAS_HISTORY_ENABLED"); }
    private static ArchiveWorkerSettings parse(Map<String,String> values,String os,String enabledKey) {
        // 清理开关是全局禁止项，不能因worker主开关关闭而被忽略。
        if(!"false".equals(values.getOrDefault("NAS_CLEANUP_ENABLED","false")))throw invalid();
        String enabled=values.getOrDefault(enabledKey,"false");
        if(!Set.of("true","false").contains(enabled))throw invalid();
        if(!Boolean.parseBoolean(enabled))return new ArchiveWorkerSettings(false,null,null,null,null,null,20,5,900,Duration.ofSeconds(240));
        if(!"Linux".equals(os))throw invalid();
        Path root=path(values,"NAS_ARCHIVE_ROOT"),mount=path(values,"NAS_ARCHIVE_MOUNT");
        if(root.equals(mount)||!root.startsWith(mount)||mount.getNameCount()<2)throw invalid();
        String source=required(values,"NAS_ARCHIVE_SOURCE"),fs=required(values,"NAS_ARCHIVE_FS");
        // mountinfo会解码共享/导出目录中的空格；来源只做精确身份比较，不用于执行命令。
        if(!Set.of("nfs","nfs4","cifs","smb3").contains(fs)||source.length()>1024||source.chars().anyMatch(c->c<32||c==127))throw invalid();
        if((Set.of("nfs","nfs4").contains(fs)&&!source.matches("[^/:\\\\\\s]+:/[^\\\\]+"))
                ||(Set.of("cifs","smb3").contains(fs)&&!source.matches("//[^/\\\\\\s]+/[^\\\\]+")))throw invalid();
        String id=required(values,"NAS_ARCHIVE_IDENTITY");
        if(!id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw invalid();
        int budget=number(values,"NAS_ARCHIVE_CYCLE_SECONDS",240,30,240),lease=number(values,"NAS_ARCHIVE_LEASE_SECONDS",900,300,1800);
        if(lease<budget+30)throw invalid();
        return new ArchiveWorkerSettings(true,root,mount,source,fs,UUID.fromString(id),number(values,"NAS_ARCHIVE_BATCH",20,1,100),
                number(values,"NAS_ARCHIVE_RECONCILE_PAGES",5,1,20),lease,Duration.ofSeconds(budget));
    }
    private static Path path(Map<String,String> values,String name){String raw=required(values,name);if(!raw.startsWith("/")||raw.contains("\\")||raw.contains("//")||raw.chars().anyMatch(c->c<33||c==127))throw invalid();Path path=Path.of(raw);if(!path.isAbsolute()||!path.equals(path.normalize())||!path.toString().equals(raw)||path.getNameCount()<2)throw invalid();return path;}
    static String required(Map<String,String> values,String name){String value=values.get(name);if(value==null||value.isBlank()||!value.equals(value.strip()))throw invalid();return value;}
    private static int number(Map<String,String> values,String name,int fallback,int min,int max){try{String raw=values.getOrDefault(name,""+fallback);if(!raw.matches("[1-9][0-9]{0,4}"))throw invalid();int n=Integer.parseInt(raw);if(n<min||n>max)throw invalid();return n;}catch(NumberFormatException ex){throw invalid();}}
    static IllegalArgumentException invalid(){return new IllegalArgumentException("ARCHIVE_WORKER_CONFIG_INVALID");}
    @Override public String toString(){return "ArchiveWorkerSettings[redacted]";}
}
