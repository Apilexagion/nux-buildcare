package cn.meijia.buildcare;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 超管存储管理：只返回本项目元数据和真实已知状态，不接受客户端自报NAS/配额/备份证明。 */
@Service
public final class StorageService {
    public record Retry(Long expectedStorageVersion,Boolean confirm,String reason,String idempotencyKey){}
    public record Simulation(Long incomingBytes){}
    public record FileItem(String id,String projectId,String name,String purpose,long bytes,String state,long storageVersion,
            int archivedVariants,boolean deletedProject,Instant uploadedAt){}
    public record ObjectItem(String id,String variant,long bytes,String sha256,String state,String jobState,int attempts,
            String lastError,Instant nextAttemptAt,Instant verifiedAt,String location){}
    private final JdbcTemplate jdbc;private final RectificationAccess access;private final Clock clock;
    public StorageService(JdbcTemplate jdbc,RectificationAccess access,Clock clock){this.jdbc=jdbc;this.access=access;this.clock=clock;}
    public Map<String,Object> overview(AuthService.AuthContext context){
        superActor(context);Map<String,Object> capacity=jdbc.queryForMap("SELECT reserved_bytes,stored_bytes FROM file_capacity WHERE id=1");
        long reserved=((Number)capacity.get("reserved_bytes")).longValue(),stored=((Number)capacity.get("stored_bytes")).longValue();
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("logicalCapacityBytes",CleanupPlanner.CAPACITY);result.put("warningBytes",CleanupPlanner.WARNING);result.put("minimumCleanupBytes",CleanupPlanner.MIN_BATCH);
        result.put("ledgerStoredBytes",stored);result.put("reservedBytes",reserved);result.put("warning",stored>=CleanupPlanner.WARNING-reserved);
        result.put("platformUsedBytes",null);result.put("platformQuotaStatus","UNVERIFIED");result.put("nasFreeBytes",null);result.put("nasOnlineStatus","UNVERIFIED");
        result.put("independentBackupStatus","UNVERIFIED");result.put("p0Acceptance","BLOCKED");result.put("autoCleanupEnabled",false);
        result.put("fileCount",number("SELECT COUNT(*) FROM files"));result.put("archiveObjectCount",number("SELECT COUNT(*) FROM file_archive_objects"));
        result.put("verifiedObjectCount",number("SELECT COUNT(*) FROM file_archive_objects WHERE archive_state='NAS_VERIFIED' AND receipt_id IS NOT NULL"));
        result.put("verifiedFileCount",number("SELECT COUNT(*) FROM files WHERE storage_state='NAS_VERIFIED'"));
        result.put("archiveFailures",number("SELECT COUNT(*) FROM file_archive_jobs WHERE job_state='RETRY_WAIT'"));
        result.put("uploadFailures",number("SELECT COUNT(*) FROM file_transfer_jobs WHERE job_state IN ('RETRY_WAIT','RECOVERY_REQUIRED')"));
        result.put("recentEvents",jdbc.query("SELECT f.id AS file_id,e.action,e.created_at FROM file_archive_events e JOIN files f ON f.id=e.file_id ORDER BY e.id DESC LIMIT 20",(r,n)->Map.of("fileId",r.getString("file_id"),"action",safe(r.getString("action")),"createdAt",r.getTimestamp("created_at").toInstant())));
        return result;
    }
    public PersonnelService.Page<FileItem> files(AuthService.AuthContext context,int page,int pageSize,String state){
        superActor(context);RectificationAccess.pagination(page,pageSize);String where="";List<Object> whereArgs=new ArrayList<>();
        Instant asOf=clock.instant();Timestamp asOfTimestamp=Timestamp.from(asOf);
        // EXPIRED是上传会话的派生展示状态，数据库只持久化RECEIVING；同一表达式用于过滤和响应投影。
        String effectiveState="CASE WHEN f.storage_state='RECEIVING' AND u.expires_at<=? THEN 'EXPIRED' ELSE f.storage_state END";
        if(state!=null&&!state.isBlank()){
            if(!Set.of("RECEIVING","TEMP_READY","UPLOADING","VERIFYING","WEDRIVE_READY","ARCHIVING","NAS_VERIFIED","CLEAN_ELIGIBLE","WEDRIVE_REMOVED","RECOVERY_REQUIRED","CANCELLED","EXPIRED").contains(state))throw RectificationAccess.invalid("文件状态无效");
            where=" WHERE "+effectiveState+"=?";whereArgs.add(asOfTimestamp);whereArgs.add(state);
        }
        String joins=" FROM files f LEFT JOIN file_uploads u ON u.file_id=f.id";
        List<Object> countArgs=new ArrayList<>(whereArgs);
        long total=jdbc.queryForObject("SELECT COUNT(*)"+joins+where,Long.class,countArgs.toArray());
        List<Object> itemArgs=new ArrayList<>();itemArgs.add(asOfTimestamp);itemArgs.addAll(whereArgs);itemArgs.add(pageSize);itemArgs.add((page-1)*pageSize);
        List<FileItem> items=jdbc.query("SELECT f.*,p.deleted_at AS project_deleted,"+effectiveState+" AS effective_state,(SELECT COUNT(*) FROM file_archive_objects o WHERE o.file_id=f.id AND o.storage_version=f.storage_version AND o.archive_state='NAS_VERIFIED' AND o.receipt_id IS NOT NULL) AS verified_count FROM files f JOIN projects p ON p.id=f.project_id LEFT JOIN file_uploads u ON u.file_id=f.id"+where+" ORDER BY f.created_at DESC,f.id LIMIT ? OFFSET ?",(r,n)->new FileItem(r.getString("id"),r.getString("project_id"),r.getString("file_name"),r.getString("purpose"),r.getLong("byte_size"),r.getString("effective_state"),r.getLong("storage_version"),r.getInt("verified_count"),r.getTimestamp("project_deleted")!=null,r.getTimestamp("created_at").toInstant()),itemArgs.toArray());
        return new PersonnelService.Page<>(items,total,page,pageSize);
    }
    public List<ObjectItem> objects(AuthService.AuthContext context,String file){
        superActor(context);file(file);
        return jdbc.query("SELECT o.*,j.job_state,j.attempt_count,j.last_error,j.next_attempt_at,r.verified_at FROM file_archive_objects o JOIN file_archive_jobs j ON j.object_id=o.id LEFT JOIN file_archive_receipts r ON r.id=o.receipt_id AND r.object_id=o.id AND r.file_id=o.file_id AND r.project_id=o.project_id AND r.storage_version=o.storage_version AND r.variant=o.variant AND r.byte_size=o.byte_size AND r.sha256=o.sha256 AND r.nas_verified=TRUE AND r.storage_kind='NAS_NETWORK_MOUNT' WHERE o.file_id=? ORDER BY o.variant",(r,n)->new ObjectItem(r.getString("id"),r.getString("variant"),r.getLong("byte_size"),r.getString("sha256"),r.getString("archive_state"),r.getString("job_state"),r.getInt("attempt_count"),safe(r.getString("last_error")),instant(r.getTimestamp("next_attempt_at")),instant(r.getTimestamp("verified_at")),r.getTimestamp("verified_at")==null?"NOT_VERIFIED":"NAS_NETWORK_MOUNT"),file);
    }
    public Map<String,Object> retry(AuthService.AuthContext context,String fileId,Retry input,String requestId){
        if(input==null||input.expectedStorageVersion()==null||input.expectedStorageVersion()!=1||!Boolean.TRUE.equals(input.confirm()))throw RectificationAccess.invalid("请确认固定存储版本1的失败任务重试");
        String reason=RectificationAccess.field(input.reason(),200,true);
        return access.write(context,actor->{requireSuper(actor);Map<String,Object> f=file(fileId);return access.command(actor.id(),"STORAGE_ARCHIVE_RETRY:"+fileId,input.idempotencyKey(),input,()->{
            int updated=jdbc.update("UPDATE file_archive_jobs j JOIN file_archive_objects o ON o.id=j.object_id SET j.job_state='PENDING',j.lease_owner=NULL,j.lease_until=NULL,j.next_attempt_at=NULL,j.last_error=NULL WHERE o.file_id=? AND o.storage_version=1 AND j.job_state='RETRY_WAIT' AND (j.lease_until IS NULL OR j.lease_until<=UTC_TIMESTAMP(6))",fileId);
            jdbc.update("INSERT INTO file_events(file_id,actor_user_id,action) VALUES (?,?,'ARCHIVE_RETRY_REQUESTED')",fileId,actor.id());
            access.audit(f.get("project_id").toString(),"FILE",fileId,actor.id(),"ARCHIVE_RETRY_REQUESTED",null,Map.of("reason",reason,"queuedObjects",updated,"storageVersion",1),requestId);
            return Map.of("queuedObjects",updated,"fileId",fileId,"state",updated>0?"QUEUED":"UNCHANGED","autoCleanupEnabled",false);
        });});
    }
    public CleanupPlanner.Plan simulate(AuthService.AuthContext context,Simulation input){
        superActor(context);long incoming=input==null||input.incomingBytes()==null?0:input.incomingBytes();
        if(incoming<0||incoming>FileService.MAX_BYTES)throw RectificationAccess.invalid("待上传字节须为0至50MiB");
        long reserved=number("SELECT reserved_bytes FROM file_capacity WHERE id=1");
        // 现无真实平台用量、独立恢复及新鲜在线重读证据。不能从旧receipt或客户端参数推导清理授权。
        var gates=new CleanupPlanner.Gates(false,false,false,false,false,null,null,reserved);
        List<CleanupPlanner.Candidate> candidates=jdbc.query("SELECT id,storage_version,byte_size,created_at,storage_state FROM files WHERE storage_state IN ('NAS_VERIFIED','CLEAN_ELIGIBLE') ORDER BY created_at,id LIMIT 5000",(r,n)->new CleanupPlanner.Candidate(r.getString("id"),r.getLong("storage_version"),r.getLong("byte_size"),r.getTimestamp("created_at").toInstant(),r.getString("storage_state"),null,false,true,true));
        return CleanupPlanner.simulate(gates,candidates,incoming,clock.instant());
    }
    private IdentityStore.User superActor(AuthService.AuthContext context){IdentityStore.User user=access.actor(context,false);requireSuper(user);return user;}
    private static void requireSuper(IdentityStore.User user){if(!"SUPER_ADMIN".equals(user.role()))throw RectificationAccess.forbidden();}
    private Map<String,Object> file(String id){RectificationAccess.identifier(id);List<Map<String,Object>> rows=jdbc.queryForList("SELECT id,project_id,storage_version FROM files WHERE id=?",id);if(rows.size()!=1)throw new ApiException(404,"STORAGE_FILE_NOT_FOUND","文件不存在");return rows.get(0);}
    private long number(String sql){return jdbc.queryForObject(sql,Long.class);}
    private static Instant instant(Timestamp timestamp){return timestamp==null?null:timestamp.toInstant();}
    private static String safe(String value){return value==null?null:value.matches("[A-Z0-9_]{1,64}")?value:"REDACTED_ERROR";}
}
