package cn.meijia.buildcare;

import java.io.IOException;
import java.time.Clock;
import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

/** Separate read-only switch. Disabled API startup performs no NAS filesystem I/O and never starts a worker. */
@Configuration(proxyBeanMethods=false)
public class FileHistoryConfiguration {
    private static final Set<String> KEYS=Set.of("NAS_HISTORY_ENABLED","NAS_ARCHIVE_ROOT","NAS_ARCHIVE_MOUNT","NAS_ARCHIVE_SOURCE","NAS_ARCHIVE_FS","NAS_ARCHIVE_IDENTITY","NAS_ARCHIVE_BATCH","NAS_ARCHIVE_RECONCILE_PAGES","NAS_ARCHIVE_LEASE_SECONDS","NAS_ARCHIVE_CYCLE_SECONDS","NAS_CLEANUP_ENABLED");
    @Bean public NasHistoryProvider nasHistoryProvider(Environment environment,Clock clock){
        Map<String,String> values=new HashMap<>();for(String name:KEYS){String value=environment.getProperty(name);if(value!=null)values.put(name,value);}
        ArchiveWorkerSettings settings=ArchiveWorkerSettings.forHistory(values,System.getProperty("os.name"));
        return new NasHistoryProvider(){
            private volatile NasArchiveStore store;
            @Override public boolean configured(){return settings.enabled();}
            @Override public NasArchiveStore.VerifiedRead open(NasArchiveStore.ArchiveSpec spec,String key,String sha)throws IOException{
                if(!settings.enabled())throw new IOException("NAS_HISTORY_NOT_CONFIGURED",null);
                NasArchiveStore current=store;
                if(current==null)synchronized(this){current=store;if(current==null){current=NasArchiveRuntime.openStore(settings,clock,false).orElseThrow(()->new IOException("NAS_HISTORY_NOT_CONFIGURED",null));store=current;}}
                return current.openVerified(spec,key,sha);
            }
        };
    }
}
