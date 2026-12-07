package cn.meijia.buildcare;

import java.util.*;

/** 仅PropertiesLauncher显式启动；默认关闭，无HTTP监听、组件扫描、迁移或清理。 */
public final class ArchiveWorkerMain {
    @FunctionalInterface interface Factory { ArchiveWorkerLoop open(ArchiveWorkerSettings settings,Map<String,String> env)throws Exception; }
    public static void main(String[] args) {
        int result=execute(args,System.getenv(),System.getProperty("os.name"),ArchiveWorkerRuntime::open);
        if(result!=0)System.exit(result);
    }
    static int execute(String[] args,Map<String,String> env,String os,Factory factory) {
        try {
            if(args.length!=1||!Set.of("--once","--daemon","--validate-config").contains(args[0]))throw ArchiveWorkerSettings.invalid();
            ArchiveWorkerSettings settings=ArchiveWorkerSettings.from(env,os);
            if(!settings.enabled()){System.out.println("ARCHIVE_WORKER_DISABLED");return 0;}
            if("--validate-config".equals(args[0])){System.out.println("ARCHIVE_CONFIG_SYNTAX_VALID_NOT_NAS_VERIFIED");return 0;}
            try(ArchiveWorkerWatchdog watchdog=new ArchiveWorkerWatchdog(settings.cycleBudget(),System::nanoTime,code->{System.err.println("ARCHIVE_WORKER_DEADLINE_EXIT_LEASE_RECOVERY_REQUIRED");Runtime.getRuntime().halt(code);},true)) {
                // 挂载预检及连接初始化也受同一进程deadline监督。
                watchdog.begin();ArchiveWorkerLoop loop;try{loop=factory.open(settings,env);}finally{watchdog.end();}
                while(!Thread.currentThread().isInterrupted()) {
                    watchdog.begin();ArchiveWorkerLoop.Tick tick;try{tick=loop.tick();}finally{watchdog.end();}
                    System.out.println(tick.failed()?"ARCHIVE_CYCLE_RETRY_PENDING":"ARCHIVE_CYCLE_FINISHED_NO_FILE_COMPLETION_CLAIM");
                    if("--once".equals(args[0]))return tick.failed()?1:0;
                    Thread.sleep(tick.failed()?60_000:15_000);
                }
                return 0;
            }
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();return 0;}
        catch(Exception failure){System.err.println("ARCHIVE_WORKER_START_OR_CYCLE_FAILED");return 1;}
    }
}
