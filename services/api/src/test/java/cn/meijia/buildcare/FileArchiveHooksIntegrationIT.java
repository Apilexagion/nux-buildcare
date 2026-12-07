package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 真实隔离MySQL/HTTP与本地文件；仅测试入队接线，不连接NAS或真实微盘。 */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({P0IntegrationIT.GatewayConfiguration.class,FileIntegrationIT.FixtureConfiguration.class})
class FileArchiveHooksIntegrationIT {
    @Autowired JdbcTemplate jdbc;@Autowired Environment env;@Autowired FileService files;@Autowired FileStore store;
    @Autowired FileImages images;@Autowired TransactionTemplate tx;@Autowired FileIntegrationIT.FixtureWeDrive drive;
    @Autowired FileContentResolver resolver;@Autowired Clock clock;
    FileIntegrationIT h;FileArchiveTarget target;FileService hooked;
    static final java.nio.file.Path STORAGE=FileIntegrationIT.storage();
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){P0IntegrationIT.database(r);r.add("FILES_STORAGE_ROOT",()->STORAGE.toString());r.add("FILES_WORKER_ENABLED",()->"false");}
    @BeforeEach void setup()throws Exception{
        h=new FileIntegrationIT();h.jdbc=jdbc;h.env=env;h.files=files;h.store=store;h.images=images;h.tx=tx;h.drive=drive;h.setup();
        target=mock(FileArchiveTarget.class);FileArchiveSources delegate=new StoredFileArchiveSources(store,drive);
        FileArchiveSources source=new FileArchiveSources(){
            public List<Derivative> derivatives(String id)throws java.io.IOException{assertFalse(TransactionSynchronizationManager.isActualTransactionActive());return delegate.derivatives(id);}
            public <T>T read(FileArchiveCoordinator.ArchiveObject object,WeDriveGateway.DownloadReader<T> reader)throws java.io.IOException{throw new java.io.IOException("NO_NAS_IO_IN_API");}
        };
        hooked=service(new FileArchiveEnqueuer(true,new FileArchiveCoordinator(jdbc,tx,source,target,900)),false);
    }
    FileService service(FileArchiveEnqueuer enqueuer,boolean worker){FileSettings settings=mock(FileSettings.class);when(settings.workerEnabled()).thenReturn(worker);return new FileService(jdbc,tx,store,images,settings,drive,clock,resolver,enqueuer);}
    String ready()throws Exception{var a=h.actor("PROJECT_MANAGER");return h.localReady(a,h.project(a.id()),"HIDDEN");}
    @Test void verifiedTransferCommitsBeforeQueueAndNeverStartsNasIo()throws Exception{
        String id=ready();hooked.transfer(id);assertEquals("DONE",jdbc.queryForObject("SELECT job_state FROM file_transfer_jobs WHERE file_id=?",String.class,id));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM file_archive_jobs j JOIN file_archive_objects o ON o.id=j.object_id WHERE o.file_id=? AND o.variant='ORIGINAL'",Integer.class,id));
        assertEquals(0L,jdbc.queryForObject("SELECT reserved_bytes FROM file_capacity WHERE id=1",Long.class));assertEquals((long)h.png.length,jdbc.queryForObject("SELECT stored_bytes FROM file_capacity WHERE id=1",Long.class));
        hooked.transfer(id);assertEquals(1,drive.uploads);verifyNoInteractions(target);
    }
    @Test void failedReadbackCannotQueueAnyArchiveObject()throws Exception{
        String id=ready();drive.mismatch=true;hooked.transfer(id);assertEquals("VERIFYING",h.state(id));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM file_archive_objects WHERE file_id=?",Integer.class,id));verifyNoInteractions(target);
    }
    @Test void enqueueFailureCannotUndoVerifiedRemoteResult()throws Exception{
        String id=ready();var coordinator=mock(FileArchiveCoordinator.class);when(coordinator.enqueue(id)).thenThrow(new IllegalStateException("fixture-private-path"));
        service(new FileArchiveEnqueuer(true,coordinator),false).transfer(id);assertEquals("WEDRIVE_READY",h.state(id));assertEquals("DONE",jdbc.queryForObject("SELECT job_state FROM file_transfer_jobs WHERE file_id=?",String.class,id));assertNull(jdbc.queryForObject("SELECT last_error FROM file_uploads WHERE file_id=?",String.class,id));assertEquals(1,drive.uploads);
    }
    @Test void archivingAndPartlyReadyDerivativesStillGetBothIndependentObjects()throws Exception{
        for(boolean thumbnailAlreadyReady:List.of(false,true)){
            String id=ready();hooked.transfer(id);String object=jdbc.queryForObject("SELECT id FROM file_archive_objects WHERE file_id=? AND variant='ORIGINAL'",String.class,id);
            jdbc.update("UPDATE files SET storage_state='ARCHIVING',thumbnail_ready=?,preview_ready=FALSE,created_at='2000-01-01 00:00:00' WHERE id=?",thumbnailAlreadyReady,id);
            FileArchiveEnqueuer enqueuer=new FileArchiveEnqueuer(true,new FileArchiveCoordinator(jdbc,tx,new StoredFileArchiveSources(store,drive),target,900));service(enqueuer,true).processPending();
            assertEquals(3,jdbc.queryForObject("SELECT COUNT(*) FROM file_archive_objects WHERE file_id=?",Integer.class,id));assertEquals(object,jdbc.queryForObject("SELECT id FROM file_archive_objects WHERE file_id=? AND variant='ORIGINAL'",String.class,id));
            assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM files WHERE id=? AND thumbnail_ready=TRUE AND preview_ready=TRUE AND derivative_error IS NULL",Integer.class,id));
        }verifyNoInteractions(target);
    }
}
