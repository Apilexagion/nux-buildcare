package cn.meijia.buildcare;

import java.io.IOException;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** API只登记归档意图，不持有NAS配置或执行NAS IO；失败由独立worker补扫恢复。 */
@Component
public final class FileArchiveEnqueuer {
    private final boolean enabled;
    private final FileArchiveCoordinator coordinator;
    @Autowired public FileArchiveEnqueuer(Environment environment,JdbcTemplate jdbc,TransactionTemplate transactions,
            FileStore store,WeDriveGateway gateway){
        this(environment.getProperty("ARCHIVE_ENQUEUE_ENABLED",Boolean.class,false),
            new FileArchiveCoordinator(jdbc,transactions,new StoredFileArchiveSources(store,gateway),new NoNasTarget(),900));
    }
    FileArchiveEnqueuer(boolean enabled,FileArchiveCoordinator coordinator){this.enabled=enabled;this.coordinator=coordinator;}
    public boolean enqueue(String id){
        if(!enabled)return false;
        try{coordinator.enqueue(id);return true;}
        catch(RuntimeException unavailable){return false;/* 不传播路径/凭据；已提交的微盘结果不能被入队失败回滚或改成未知。 */}
    }
    private static final class NoNasTarget implements FileArchiveTarget {
        @Override public Optional<NasArchiveStore.ArchiveReceipt> recover(FileArchiveCoordinator.ArchiveObject object)throws IOException{throw new IOException("ARCHIVE_API_IO_FORBIDDEN");}
        @Override public NasArchiveStore.ArchiveReceipt archive(FileArchiveCoordinator.ArchiveObject object,FileArchiveSources source)throws IOException{throw new IOException("ARCHIVE_API_IO_FORBIDDEN");}
    }
}
