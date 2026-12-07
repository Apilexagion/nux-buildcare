package cn.meijia.buildcare;

import java.io.IOException;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 独立worker显式组装；不注册Bean、不启动调度、不提供删除或清理。外部IO始终在短事务之外。 */
public final class FileArchiveCoordinator {
    public static final Duration COMPENSATION_INTERVAL=Duration.ofMinutes(5);
    public static final String RECONCILIATION_CRON="0 0 3 * * *",RECONCILIATION_ZONE="Asia/Shanghai";
    public static final Set<String> VARIANTS=Set.of("ORIGINAL","THUMBNAIL","PREVIEW");
    private static final Set<String> FILE_STATES=Set.of("WEDRIVE_READY","ARCHIVING","NAS_VERIFIED");
    private static final Set<String> SAFE_ERRORS=Set.of("ARCHIVE_NAS_UNVERIFIED","ARCHIVE_RECEIPT_INVALID","ARCHIVE_EXISTING_RECEIPT_UNVERIFIED","ARCHIVE_SOURCE_SPEC_CHANGED","ARCHIVE_SPEC_CHANGED","ARCHIVE_SOURCE_UNAVAILABLE","NAS_ARCHIVE_BUSY","NAS_SIZE_MISMATCH","NAS_SHA256_MISMATCH","NAS_MANIFEST_MISSING","NAS_MANIFEST_SPEC_CONFLICT","NAS_NETWORK_MOUNT_UNVERIFIED","NAS_RESTART_REQUIRED_PART_RETAINED","WEDRIVE_DOWNLOAD_UNAVAILABLE","WEDRIVE_DOWNLOAD_INCOMPLETE","WEDRIVE_DOWNLOAD_FAILED");
    public record ArchiveObject(String objectId,String fileId,String projectId,long storageVersion,String variant,long bytes,String sha256,String remoteId,boolean hasReceipt){
        public NasArchiveStore.ArchiveSpec archiveSpec(){return new NasArchiveStore.ArchiveSpec(objectId,projectId,storageVersion,bytes,sha256);}
    }
    public record Lease(ArchiveObject object,String owner,int attempt,Instant expiresAt){}
    public record ProcessResult(String state,String errorCode){}
    public record ScanResult(int selected,int queued,int failed,String nextCursor){}
    private record FileRow(String id,String project,long version,long bytes,String sha,String state,String remote,boolean thumbnail,boolean preview){}
    private record Job(String state,String owner,int attempt,boolean active,boolean due,Instant expires){}
    private final JdbcTemplate jdbc;private final TransactionTemplate transactions;private final FileArchiveSources sources;private final FileArchiveTarget target;private final int leaseSeconds;
    public FileArchiveCoordinator(JdbcTemplate jdbc,TransactionTemplate transactions,FileArchiveSources sources,FileArchiveTarget target,int leaseSeconds){
        this.jdbc=Objects.requireNonNull(jdbc);this.transactions=Objects.requireNonNull(transactions);this.sources=Objects.requireNonNull(sources);this.target=Objects.requireNonNull(target);
        if(leaseSeconds<10||leaseSeconds>1800)throw new IllegalArgumentException("ARCHIVE_LEASE_INVALID");this.leaseSeconds=leaseSeconds;
    }

    /** 微盘安全持久化后的即时入口；原件和每个派生图各自拥有固定权威spec。 */
    public List<ArchiveObject> enqueue(String fileId){return enqueue(fileId,false);}
    private List<ArchiveObject> enqueue(String fileId,boolean reconcile){
        outsideTransaction();identifier(fileId);file(fileId,false);
        final List<FileArchiveSources.Derivative> prepared;
        try{prepared=List.copyOf(sources.derivatives(fileId));}catch(IOException|RuntimeException ex){throw unavailable("ARCHIVE_SOURCE_UNAVAILABLE");}
        Map<String,FileArchiveSources.Derivative> derived=new HashMap<>();
        for(var value:prepared){if(value==null||!Set.of("THUMBNAIL","PREVIEW").contains(value.variant())||derived.put(value.variant(),value)!=null)throw conflict("ARCHIVE_SOURCE_SPEC_CHANGED");spec(value.bytes(),value.sha256());}
        return transactions.execute(status->{
            FileRow f=file(fileId,true);List<ArchiveObject> result=new ArrayList<>();
            result.add(ensure(f,"ORIGINAL",f.bytes(),f.sha(),reconcile));
            for(String variant:List.of("THUMBNAIL","PREVIEW")){
                var value=derived.get(variant);boolean ready="THUMBNAIL".equals(variant)?f.thumbnail():f.preview();
                if(ready&&value!=null)result.add(ensure(f,variant,value.bytes(),value.sha256(),reconcile));
            }
            refresh(f.id());return List.copyOf(result);
        });
    }
    private ArchiveObject ensure(FileRow file,String variant,long bytes,String sha,boolean reconcile){
        List<ArchiveObject> existing=objects("WHERE o.file_id=? AND o.storage_version=1 AND o.variant=? FOR UPDATE",file.id(),variant);
        if(existing.isEmpty()){
            String object="ORIGINAL".equals(variant)?file.id():UUID.randomUUID().toString();
            jdbc.update("INSERT INTO file_archive_objects(id,file_id,project_id,storage_version,variant,byte_size,sha256) VALUES (?,?,?,1,?,?,?)",object,file.id(),file.project(),variant,bytes,sha);
            jdbc.update("INSERT INTO file_archive_jobs(object_id) VALUES (?)",object);event(file.id(),object,"ARCHIVE_QUEUED",null,null);
            return object(object,false);
        }
        ArchiveObject object=existing.get(0);if(!object.projectId().equals(file.project())||object.bytes()!=bytes||!object.sha256().equals(sha)||object.storageVersion()!=1)throw conflict("ARCHIVE_SOURCE_SPEC_CHANGED");
        if(reconcile){
            int changed=jdbc.update("UPDATE file_archive_jobs SET job_state='PENDING',lease_owner=NULL,lease_until=NULL,next_attempt_at=NULL,last_error=NULL WHERE object_id=? AND job_state='DONE'",object.objectId());
            if(changed==1){jdbc.update("UPDATE file_archive_objects SET archive_state='PENDING' WHERE id=?",object.objectId());event(file.id(),object.objectId(),"ARCHIVE_RECHECK_QUEUED",null,null);}
        }return object;
    }

    /** 每5分钟补扫只补缺失对象，不清掉失败退避，也不因用户离职或项目软删跳过历史。 */
    public ScanResult compensate(int limit){
        outsideTransaction();limit(limit);
        List<String> files=jdbc.queryForList("SELECT f.id FROM files f WHERE f.storage_state IN ('WEDRIVE_READY','ARCHIVING','NAS_VERIFIED') AND (NOT EXISTS (SELECT 1 FROM file_archive_objects o WHERE o.file_id=f.id AND o.variant='ORIGINAL') OR (f.thumbnail_ready=TRUE AND NOT EXISTS (SELECT 1 FROM file_archive_objects o WHERE o.file_id=f.id AND o.variant='THUMBNAIL')) OR (f.preview_ready=TRUE AND NOT EXISTS (SELECT 1 FROM file_archive_objects o WHERE o.file_id=f.id AND o.variant='PREVIEW'))) ORDER BY f.created_at,f.id LIMIT ?",String.class,limit);
        return scan(files,false,null);
    }
    /** 03:00对账采用显式游标的有界页；调度/运行开关由独立worker后续接线。 */
    public ScanResult reconcilePage(String afterFileId,int limit){
        outsideTransaction();limit(limit);if(afterFileId!=null)identifier(afterFileId);
        List<String> files=afterFileId==null?jdbc.queryForList("SELECT id FROM files WHERE storage_state IN ('WEDRIVE_READY','ARCHIVING','NAS_VERIFIED') ORDER BY id LIMIT ?",String.class,limit):jdbc.queryForList("SELECT id FROM files WHERE storage_state IN ('WEDRIVE_READY','ARCHIVING','NAS_VERIFIED') AND id>? ORDER BY id LIMIT ?",String.class,afterFileId,limit);
        return scan(files,true,files.isEmpty()?null:files.get(files.size()-1));
    }
    private ScanResult scan(List<String> files,boolean reconcile,String next){
        int queued=0,failed=0;for(String file:files)try{enqueue(file,reconcile);queued++;}catch(ApiException ex){failed++;transactions.executeWithoutResult(status->event(file,null,"ARCHIVE_SCAN_FAILED",null,safe(ex)));}
        return new ScanResult(files.size(),queued,failed,next);
    }

    public Optional<Lease> claimNext(){
        outsideTransaction();List<String> candidates=jdbc.queryForList("SELECT object_id FROM file_archive_jobs WHERE job_state='PENDING' OR (job_state='RETRY_WAIT' AND (next_attempt_at IS NULL OR next_attempt_at<=UTC_TIMESTAMP(6))) OR (job_state='RUNNING' AND lease_until<=UTC_TIMESTAMP(6)) ORDER BY updated_at,object_id LIMIT 100",String.class);
        for(String id:candidates){Optional<Lease> lease=claim(id);if(lease.isPresent())return lease;}return Optional.empty();
    }
    public Optional<Lease> claim(String objectId){
        outsideTransaction();identifier(objectId);ArchiveObject preliminary=object(objectId,false);
        return transactions.execute(status->{
            FileRow file=file(preliminary.fileId(),true);ArchiveObject object=object(objectId,true);consistent(file,object);Job job=job(objectId,true);if(!job.due())return Optional.empty();
            String owner=UUID.randomUUID().toString();jdbc.update("UPDATE file_archive_jobs SET job_state='RUNNING',attempt_count=attempt_count+1,lease_owner=?,lease_until=DATE_ADD(UTC_TIMESTAMP(6),INTERVAL ? SECOND),next_attempt_at=NULL,last_error=NULL WHERE object_id=?",owner,leaseSeconds,objectId);
            jdbc.update("UPDATE file_archive_objects SET archive_state='ARCHIVING' WHERE id=?",objectId);jdbc.update("UPDATE files SET storage_state='ARCHIVING' WHERE id=?",file.id());
            Job claimed=job(objectId,false);event(file.id(),objectId,"ARCHIVE_CLAIMED",owner,null);return Optional.of(new Lease(object,owner,claimed.attempt(),claimed.expires()));
        });
    }
    public Lease renew(Lease lease){
        outsideTransaction();return transactions.execute(status->{FileRow f=file(lease.object().fileId(),true);ArchiveObject object=object(lease.object().objectId(),true);consistent(f,object);sameSpec(lease.object(),object);requireLease(lease,job(object.objectId(),true));
            if(jdbc.update("UPDATE file_archive_jobs SET lease_until=DATE_ADD(UTC_TIMESTAMP(6),INTERVAL ? SECOND) WHERE object_id=? AND job_state='RUNNING' AND lease_owner=? AND lease_until>UTC_TIMESTAMP(6)",leaseSeconds,object.objectId(),lease.owner())!=1)throw conflict("ARCHIVE_LEASE_LOST");event(f.id(),object.objectId(),"ARCHIVE_LEASE_RENEWED",lease.owner(),null);Job j=job(object.objectId(),false);return new Lease(object,lease.owner(),j.attempt(),j.expires());});
    }
    public ProcessResult runOne(){
        outsideTransaction();Optional<Lease> found=claimNext();if(found.isEmpty())return new ProcessResult("IDLE",null);Lease lease=found.get();
        try{
            Optional<NasArchiveStore.ArchiveReceipt> recovered=target.recover(lease.object());
            if(recovered.isEmpty()&&lease.object().hasReceipt())throw conflict("ARCHIVE_EXISTING_RECEIPT_UNVERIFIED");
            NasArchiveStore.ArchiveReceipt receipt=recovered.isPresent()?recovered.get():target.archive(lease.object(),sources);
            complete(lease,receipt);return new ProcessResult("NAS_VERIFIED",null);
        }catch(IOException|RuntimeException ex){
            if(ex instanceof ApiException api&&"ARCHIVE_LEASE_LOST".equals(api.code()))return new ProcessResult("STALE_LEASE","ARCHIVE_LEASE_LOST");
            String error=ex instanceof DataAccessException?"ARCHIVE_DATABASE_UNAVAILABLE":safe(ex);
            try{return fail(lease,error)?new ProcessResult("RETRY_WAIT",error):new ProcessResult("STALE_LEASE","ARCHIVE_LEASE_LOST");}catch(DataAccessException unavailable){return new ProcessResult("RECOVERY_PENDING","ARCHIVE_DATABASE_UNAVAILABLE");}
        }
    }
    public List<ProcessResult> runBatch(int limit){outsideTransaction();limit(limit);List<ProcessResult> result=new ArrayList<>();for(int i=0;i<limit;i++){ProcessResult next=runOne();if("IDLE".equals(next.state()))break;result.add(next);}return List.copyOf(result);}

    public String complete(Lease lease,NasArchiveStore.ArchiveReceipt receipt){
        outsideTransaction();receipt(lease.object(),receipt);
        return transactions.execute(status->{
            FileRow file=file(lease.object().fileId(),true);ArchiveObject object=object(lease.object().objectId(),true);consistent(file,object);sameSpec(lease.object(),object);Job job=job(object.objectId(),true);
            if("DONE".equals(job.state())&&lease.owner().equals(job.owner())){
                List<String> previous=jdbc.queryForList("SELECT id FROM file_archive_receipts WHERE object_id=? AND lease_owner=? AND manifest_sha256=?",String.class,object.objectId(),lease.owner(),receipt.manifestSha256());if(previous.size()!=1)throw conflict("ARCHIVE_RECEIPT_INVALID");return previous.get(0);
            }
            requireLease(lease,job);String id=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO file_archive_receipts(id,object_id,file_id,project_id,storage_version,variant,byte_size,sha256,object_key,lease_owner,manifest_key,manifest_sha256,storage_kind,nas_verified,mount_fingerprint,verified_at,recovered) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,'NAS_NETWORK_MOUNT',TRUE,?,?,?)",id,object.objectId(),object.fileId(),object.projectId(),object.storageVersion(),object.variant(),object.bytes(),object.sha256(),receipt.objectKey(),lease.owner(),receipt.manifestKey(),receipt.manifestSha256(),receipt.mountFingerprint(),Timestamp.from(Instant.parse(receipt.verifiedAt())),receipt.recovered());
            if(jdbc.update("UPDATE file_archive_jobs SET job_state='DONE',lease_until=NULL,next_attempt_at=NULL,last_error=NULL WHERE object_id=? AND job_state='RUNNING' AND lease_owner=? AND lease_until>UTC_TIMESTAMP(6)",object.objectId(),lease.owner())!=1)throw conflict("ARCHIVE_LEASE_LOST");
            jdbc.update("UPDATE file_archive_objects SET archive_state='NAS_VERIFIED',receipt_id=? WHERE id=?",id,object.objectId());event(file.id(),object.objectId(),"ARCHIVE_VERIFIED",lease.owner(),null);refresh(file.id());return id;
        });
    }
    public boolean fail(Lease lease,String error){
        outsideTransaction();String safe=SAFE_ERRORS.contains(error)||"ARCHIVE_DATABASE_UNAVAILABLE".equals(error)?error:"ARCHIVE_IO_FAILED";
        return transactions.execute(status->{FileRow file=file(lease.object().fileId(),true);ArchiveObject object=object(lease.object().objectId(),true);Job job=job(object.objectId(),true);
            if(!"RUNNING".equals(job.state())||!lease.owner().equals(job.owner())||!job.active())return false;
            int delay=(int)Math.min(3600,30L<<Math.min(Math.max(job.attempt()-1,0),7));if(jdbc.update("UPDATE file_archive_jobs SET job_state='RETRY_WAIT',lease_owner=NULL,lease_until=NULL,next_attempt_at=DATE_ADD(UTC_TIMESTAMP(6),INTERVAL ? SECOND),last_error=? WHERE object_id=? AND job_state='RUNNING' AND lease_owner=? AND lease_until>UTC_TIMESTAMP(6)",delay,safe,object.objectId(),lease.owner())!=1)return false;
            jdbc.update("UPDATE file_archive_objects SET archive_state='PENDING' WHERE id=?",object.objectId());jdbc.update("UPDATE files SET storage_state='ARCHIVING' WHERE id=?",file.id());event(file.id(),object.objectId(),"ARCHIVE_RETRY_SCHEDULED",lease.owner(),safe);return true;
        });
    }

    private FileRow file(String id,boolean lock){
        List<FileRow> values=jdbc.query("SELECT id,project_id,storage_version,byte_size,sha256,storage_state,wedrive_file_id,thumbnail_ready,preview_ready FROM files WHERE id=?"+(lock?" FOR UPDATE":""),(rs,n)->new FileRow(rs.getString("id"),rs.getString("project_id"),rs.getLong("storage_version"),rs.getLong("byte_size"),rs.getString("sha256"),rs.getString("storage_state"),rs.getString("wedrive_file_id"),rs.getBoolean("thumbnail_ready"),rs.getBoolean("preview_ready")),id);
        if(values.size()!=1)throw new ApiException(404,"ARCHIVE_FILE_NOT_FOUND","待归档文件不存在");FileRow value=values.get(0);if(value.version()!=1||!FILE_STATES.contains(value.state())||value.remote()==null||value.remote().isBlank())throw conflict("ARCHIVE_FILE_NOT_READY");spec(value.bytes(),value.sha());identifier(value.project());return value;
    }
    private List<ArchiveObject> objects(String where,Object...args){return jdbc.query("SELECT o.id,o.file_id,o.project_id,o.storage_version,o.variant,o.byte_size,o.sha256,o.receipt_id,f.wedrive_file_id FROM file_archive_objects o JOIN files f ON f.id=o.file_id "+where,(rs,n)->new ArchiveObject(rs.getString("id"),rs.getString("file_id"),rs.getString("project_id"),rs.getLong("storage_version"),rs.getString("variant"),rs.getLong("byte_size"),rs.getString("sha256"),rs.getString("wedrive_file_id"),rs.getString("receipt_id")!=null),args);}
    private ArchiveObject object(String id,boolean lock){List<ArchiveObject> values=objects("WHERE o.id=?"+(lock?" FOR UPDATE":""),id);if(values.size()!=1)throw new ApiException(404,"ARCHIVE_OBJECT_NOT_FOUND","归档对象不存在");return values.get(0);}
    private Job job(String id,boolean lock){return jdbc.queryForObject("SELECT job_state,lease_owner,attempt_count,lease_until,lease_until>UTC_TIMESTAMP(6) AS lease_active,(job_state='PENDING' OR (job_state='RETRY_WAIT' AND (next_attempt_at IS NULL OR next_attempt_at<=UTC_TIMESTAMP(6))) OR (job_state='RUNNING' AND lease_until<=UTC_TIMESTAMP(6))) AS is_due FROM file_archive_jobs WHERE object_id=?"+(lock?" FOR UPDATE":""),(rs,n)->new Job(rs.getString("job_state"),rs.getString("lease_owner"),rs.getInt("attempt_count"),rs.getBoolean("lease_active"),rs.getBoolean("is_due"),rs.getTimestamp("lease_until")==null?null:rs.getTimestamp("lease_until").toInstant()),id);}
    private void consistent(FileRow file,ArchiveObject object){
        if(!object.fileId().equals(file.id())||!object.projectId().equals(file.project())||object.storageVersion()!=file.version()||!VARIANTS.contains(object.variant()))throw conflict("ARCHIVE_SPEC_CHANGED");
        List<ArchiveObject> original=objects("WHERE o.file_id=? AND o.variant='ORIGINAL'",file.id());if(original.size()!=1||original.get(0).bytes()!=file.bytes()||!original.get(0).sha256().equals(file.sha()))throw conflict("ARCHIVE_SPEC_CHANGED");
    }
    private void refresh(String file){long count=jdbc.queryForObject("SELECT COUNT(*) FROM file_archive_objects WHERE file_id=? AND storage_version=1 AND archive_state='NAS_VERIFIED' AND receipt_id IS NOT NULL",Long.class,file);jdbc.update("UPDATE files SET storage_state=? WHERE id=?",count==3?"NAS_VERIFIED":"ARCHIVING",file);}
    private void event(String file,String object,String action,String owner,String error){jdbc.update("INSERT INTO file_archive_events(file_id,object_id,action,lease_owner,error_code) VALUES (?,?,?,?,?)",file,object,action,owner,error);}
    private static void sameSpec(ArchiveObject expected,ArchiveObject actual){if(!expected.objectId().equals(actual.objectId())||!expected.fileId().equals(actual.fileId())||!expected.projectId().equals(actual.projectId())||expected.storageVersion()!=actual.storageVersion()||!expected.variant().equals(actual.variant())||expected.bytes()!=actual.bytes()||!expected.sha256().equals(actual.sha256())||!Objects.equals(expected.remoteId(),actual.remoteId()))throw conflict("ARCHIVE_SPEC_CHANGED");}
    private static void requireLease(Lease lease,Job job){identifier(lease.owner());if(!"RUNNING".equals(job.state())||!lease.owner().equals(job.owner())||!job.active())throw conflict("ARCHIVE_LEASE_LOST");}
    private static void receipt(ArchiveObject object,NasArchiveStore.ArchiveReceipt value){
        if(value==null||!value.nasVerified()||value.storageKind()!=NasArchiveStore.StorageKind.NAS_NETWORK_MOUNT)throw conflict("ARCHIVE_NAS_UNVERIFIED");
        String stem=object.objectId()+"-v1",prefix=object.objectId().substring(0,2)+"/";
        if(!object.archiveSpec().equals(value.spec())||!(prefix+stem+".blob").equals(value.objectKey())||value.manifestKey()==null||!value.manifestKey().matches(java.util.regex.Pattern.quote(prefix+stem+".manifest-")+"[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}-verified\\.json")||!hash(value.manifestSha256())||!hash(value.mountFingerprint()))throw conflict("ARCHIVE_RECEIPT_INVALID");
        try{Instant.parse(value.verifiedAt());}catch(RuntimeException ex){throw conflict("ARCHIVE_RECEIPT_INVALID");}
    }
    private static String safe(Exception ex){String code=ex instanceof ApiException api?api.code():ex instanceof NasArchiveStore.ArchiveFailure nas?nas.code():null;return SAFE_ERRORS.contains(code==null?"":code)?code:"ARCHIVE_IO_FAILED";}
    private static void spec(long bytes,String sha){if(bytes<1||bytes>FileService.MAX_BYTES||!hash(sha))throw conflict("ARCHIVE_SOURCE_SPEC_CHANGED");}
    private static boolean hash(String value){return value!=null&&value.matches("[0-9a-f]{64}");}
    private static void identifier(String value){if(value==null||!value.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))throw new IllegalArgumentException("ARCHIVE_ID_INVALID");}
    private static void limit(int value){if(value<1||value>100)throw new IllegalArgumentException("ARCHIVE_BATCH_INVALID");}
    private static void outsideTransaction(){if(TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("归档协调入口不能嵌套调用方事务");}
    private static ApiException conflict(String code){return new ApiException(409,code,"归档状态或权威证据不满足要求，保留现有对象等待核实");}
    private static ApiException unavailable(String code){return new ApiException(503,code,"归档源当前不可用，原件及既有对象继续保留");}
}
