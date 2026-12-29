package cn.meijia.buildcare;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class FileService implements BusinessFiles {
    public static final int PART_BYTES=2097152;
    public static final long MAX_BYTES=52428800L;
    private static final Set<String> PURPOSES=Set.of("RECTIFICATION_BEFORE","RECTIFICATION_AFTER","HIDDEN","AFTERSALE_BEFORE","AFTERSALE_AFTER");
    private static final Set<String> READY=Set.of("WEDRIVE_READY","ARCHIVING","NAS_VERIFIED","CLEAN_ELIGIBLE","WEDRIVE_REMOVED");
    private static final String SELECT="SELECT f.*,u.expires_at,u.part_count,u.last_error FROM files f JOIN file_uploads u ON u.file_id=f.id";
    public record CreateUpload(String purpose,String fileName,String mediaType,Long bytes,String sha256) {}
    public record UploadView(String id,String fileId,String projectId,String purpose,String fileName,String mediaType,long bytes,String sha256,String state,int partBytes,int partCount,List<Integer> uploadedParts,Instant expiresAt,FileView file,String lastError) {}
    record Row(String id,String project,String uploader,String purpose,String name,String media,long bytes,String sha,String state,String remote,boolean thumbnail,boolean preview,Instant expires,int parts,String error) {}
    record Actor(String id,String role) {}
    record Content(InputStream body,String media,String name,long bytes)implements AutoCloseable {public void close()throws IOException{body.close();}}
    private final JdbcTemplate jdbc;private final TransactionTemplate tx;private final FileStore store;private final FileImages images;private final FileSettings settings;private final WeDriveGateway gateway;private final Clock clock;private final FileContentResolver contentResolver;private final FileArchiveEnqueuer archiveEnqueuer;
    public FileService(JdbcTemplate jdbc,TransactionTemplate tx,FileStore store,FileImages images,FileSettings settings,WeDriveGateway gateway,Clock clock,FileContentResolver contentResolver,FileArchiveEnqueuer archiveEnqueuer){this.jdbc=jdbc;this.tx=tx;this.store=store;this.images=images;this.settings=settings;this.gateway=gateway;this.clock=clock;this.contentResolver=contentResolver;this.archiveEnqueuer=archiveEnqueuer;}

    public UploadView create(AuthService.AuthContext context,String projectId,CreateUpload input){
        if(input==null||!PURPOSES.contains(input.purpose()==null?"":input.purpose())||input.bytes()==null||input.bytes()<1||input.bytes()>MAX_BYTES)throw invalid("请选择有效图片及用途，单图不能超过50MiB");
        String name=input.fileName();if(name==null||name.isBlank()||name.codePointCount(0,name.length())>150||name.chars().anyMatch(c->Character.isISOControl(c)||"/\\:".indexOf(c)>=0))throw invalid("文件名称无效");
        if(!Set.of("image/jpeg","image/png","image/webp").contains(input.mediaType()==null?"":input.mediaType()))throw new ApiException(415,"IMAGE_FORMAT_UNSUPPORTED","请选择JPEG、PNG或可解码的WebP图片");hash(input.sha256());
        return locked(()->{
            Actor actor=actor(context);project(actor,projectId,input.purpose(),true);capacity(input.bytes());String id=UUID.randomUUID().toString();Instant expiry=clock.instant().plusSeconds(86400);
            jdbc.update("INSERT INTO files(id,project_id,uploader_id,purpose,file_name,media_type,byte_size,sha256) VALUES (?,?,?,?,?,?,?,?)",id,projectId,actor.id(),input.purpose(),name.strip(),input.mediaType(),input.bytes(),input.sha256());
            jdbc.update("INSERT INTO file_uploads(id,file_id,expires_at,part_count) VALUES (?,?,?,?)",id,id,Timestamp.from(expiry),(int)((input.bytes()+PART_BYTES-1)/PART_BYTES));event(id,actor.id(),"UPLOAD_CREATED");return view(row(id,false));
        });
    }
    public UploadView get(AuthService.AuthContext context,String id){Row row=row(id,false);owner(context,row,false);return view(row);}
    public UploadView put(AuthService.AuthContext context,String id,int index,String partHash,InputStream input){
        hash(partHash);Row preliminary=row(id,false);owner(context,preliminary,true);receiving(preliminary);if(index<1||index>preliminary.parts())throw invalid("分片序号无效");
        long expected=Math.min(PART_BYTES,preliminary.bytes()-(long)(index-1)*PART_BYTES);FileStore.Received part;
        try{part=store.receive(id,input,expected,partHash);}catch(IOException ex){throw storage();}
        try{return locked(()->{Row current=row(id,true);Actor actor=owner(context,current,true);receiving(current);
            List<String> existing=jdbc.queryForList("SELECT sha256 FROM file_upload_parts WHERE upload_id=? AND part_index=?",String.class,id,index);
            if(!existing.isEmpty()&&!existing.get(0).equals(partHash))throw conflict("PART_CONFLICT","此分片已收到不同内容");
            try{store.commitPart(id,index,part);}catch(IOException ex){throw storage();}
            if(existing.isEmpty()){jdbc.update("INSERT INTO file_upload_parts(upload_id,part_index,byte_size,sha256) VALUES (?,?,?,?)",id,index,expected,partHash);event(id,actor.id(),"UPLOAD_PART_RECEIVED");}return view(row(id,false));
        });}finally{store.discard(part);}
    }
    public UploadView complete(AuthService.AuthContext context,String id){
        UploadView result=locked(()->{Row r=row(id,true);Actor a=owner(context,r,true);
            if(!"RECEIVING".equals(r.state())){if("TEMP_READY".equals(r.state())||"UPLOADING".equals(r.state())||"VERIFYING".equals(r.state())||READY.contains(r.state()))return view(r);throw conflict("UPLOAD_NOT_RECEIVING","该上传会话不能完成");}
            receiving(r);int count=jdbc.queryForObject("SELECT COUNT(*) FROM file_upload_parts WHERE upload_id=?",Integer.class,id);if(count!=r.parts())throw conflict("UPLOAD_INCOMPLETE","仍有未收到的分片，请恢复上传");
            try{Path original=store.assemble(id,r.parts(),r.bytes(),r.sha());images.inspect(original,r.media());}catch(IOException ex){throw storage();}
            jdbc.update("UPDATE files SET storage_state='TEMP_READY' WHERE id=?",id);jdbc.update("UPDATE file_uploads SET completed_at=?,last_error=NULL WHERE id=?",Timestamp.from(clock.instant()),id);
            jdbc.update("INSERT INTO file_transfer_jobs(file_id) VALUES (?)",id);event(id,a.id(),"LOCAL_ORIGINAL_DURABLE");return view(row(id,false));
        });
        if("TEMP_READY".equals(result.state())&&!gateway.configured())throw new ApiException(503,"WEDRIVE_NOT_CONFIGURED","原件已在本机保留，可恢复；公司 NAS 存储未配置或未启用，尚不能提交业务");return result;
    }
    public UploadView retry(AuthService.AuthContext context,String id){
        if(!gateway.configured())throw new ApiException(503,"WEDRIVE_NOT_CONFIGURED","公司 NAS 存储未配置或未启用，本地原件继续保留");
        return locked(()->{Row r=row(id,true);Actor a=owner(context,r,true);
            if("RECOVERY_REQUIRED".equals(r.state())&&r.remote()==null)throw conflict("REMOTE_OUTCOME_UNKNOWN","远端写入结果尚不确定，禁止盲目重复创建；请由管理员核实");
            if(!"TEMP_READY".equals(r.state())&&!"VERIFYING".equals(r.state()))throw conflict("UPLOAD_RETRY_FORBIDDEN","当前文件不能重试");
            jdbc.update("UPDATE file_transfer_jobs SET job_state='PENDING',lease_until=NULL,next_attempt_at=NULL,last_error=NULL WHERE file_id=? AND job_state<>'RUNNING'",id);jdbc.update("UPDATE file_uploads SET last_error=NULL WHERE id=?",id);event(id,a.id(),"TRANSFER_RETRY_REQUESTED");return view(row(id,false));
        });
    }
    public UploadView cancel(AuthService.AuthContext context,String id){return locked(()->{Row r=row(id,true);Actor a=owner(context,r,false);
        if("CANCELLED".equals(r.state()))return view(r);if(!Set.of("RECEIVING","TEMP_READY").contains(r.state())||r.remote()!=null)throw conflict("UPLOAD_CANCEL_UNSAFE","远端操作已开始或完成，不能将取消当作删除");
        if(jdbc.queryForObject("SELECT COUNT(*) FROM file_links WHERE file_id=?",Integer.class,id)>0)throw conflict("FILE_ALREADY_LINKED","已关联业务的文件不能取消");
        jdbc.update("UPDATE files SET storage_state='CANCELLED' WHERE id=?",id);jdbc.update("UPDATE file_uploads SET cancelled_at=? WHERE id=?",Timestamp.from(clock.instant()),id);jdbc.update("UPDATE file_transfer_jobs SET job_state='CANCELLED' WHERE file_id=?",id);jdbc.update("UPDATE file_capacity SET reserved_bytes=reserved_bytes-? WHERE id=1",r.bytes());event(id,a.id(),"UPLOAD_CANCELLED_RETAINED");return view(row(id,false));
    });}

    @Override public List<FileView> associate(AuthService.AuthContext context,String projectId,String resourceType,String resourceId,String purpose,List<String> ids){
        if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("业务附件关联必须与业务操作位于同一事务");
        identifiers(ids);FileStore.identifier(resourceId);resourcePurpose(resourceType,purpose);
        jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE",Integer.class);Actor a=actor(context);project(a,projectId,purpose,true);resource(resourceType,resourceId,projectId);
        List<FileView> result=new ArrayList<>();for(String id:ids){Row r=row(id,true);
            if(!r.project().equals(projectId)||!r.uploader().equals(a.id())||!r.purpose().equals(purpose)||!READY.contains(r.state()))throw conflict("FILE_NOT_ASSOCIABLE","附件须为本人上传、同项目同用途且已通过微盘持久化验证的原件");
            List<Map<String,Object>> links=jdbc.queryForList("SELECT resource_type,resource_id,purpose FROM file_links WHERE file_id=? FOR UPDATE",id);
            if(links.isEmpty()){jdbc.update("INSERT INTO file_links(file_id,project_id,resource_type,resource_id,purpose,created_by) VALUES (?,?,?,?,?,?)",id,projectId,resourceType,resourceId,purpose,a.id());event(id,a.id(),"FILE_ASSOCIATED");}
            else{Map<String,Object> link=links.get(0);if(!resourceType.equals(link.get("resource_type"))||!resourceId.equals(link.get("resource_id"))||!purpose.equals(link.get("purpose")))throw conflict("FILE_ALREADY_LINKED","附件已关联其他业务，不能复用历史照片");}
            result.add(fileView(r));
        }return List.copyOf(result);
    }
    @Override public List<FileView> retain(AuthService.AuthContext context,String projectId,String resourceType,String resourceId,String purpose,List<String> ids){
        if(!TransactionSynchronizationManager.isActualTransactionActive())throw new IllegalStateException("保留既有证据必须与业务修订同事务");
        identifiers(ids);FileStore.identifier(resourceId);resourcePurpose(resourceType,purpose);jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE",Integer.class);Actor a=actor(context);
        if(!"SUPER_ADMIN".equals(a.role()))throw forbidden();project(a,projectId,purpose,false);resource(resourceType,resourceId,projectId);
        List<FileView> result=new ArrayList<>();for(String id:ids){Row r=row(id,true);if(!r.project().equals(projectId)||!r.purpose().equals(purpose)||!READY.contains(r.state()))throw forbidden();
            List<Map<String,Object>> links=jdbc.queryForList("SELECT project_id,resource_type,resource_id,purpose FROM file_links WHERE file_id=? FOR UPDATE",id);
            if(links.size()!=1)throw forbidden();Map<String,Object> link=links.get(0);if(!projectId.equals(link.get("project_id"))||!resourceType.equals(link.get("resource_type"))||!resourceId.equals(link.get("resource_id"))||!purpose.equals(link.get("purpose")))throw forbidden();result.add(fileView(r));
        }return List.copyOf(result);
    }
    private static void resourcePurpose(String type,String purpose){if(!("RECTIFICATION".equals(type)&&Set.of("RECTIFICATION_BEFORE","RECTIFICATION_AFTER").contains(purpose)||"HIDDEN".equals(type)&&"HIDDEN".equals(purpose)||"AFTERSALE".equals(type)&&Set.of("AFTERSALE_BEFORE","AFTERSALE_AFTER").contains(purpose)))throw invalid("附件资源及用途不匹配");}
    @Override public List<FileView> describe(AuthService.AuthContext context,List<String> ids){identifiers(ids);List<FileView> result=new ArrayList<>();for(String id:ids){Row r=row(id,false);readable(context,r);result.add(fileView(r));}return List.copyOf(result);}
    public Content content(AuthService.AuthContext context,String id,String variant){Row r=row(id,false);readable(context,r);
        if(Set.of("RECEIVING","CANCELLED","EXPIRED").contains(r.state()))throw new ApiException(404,"FILE_CONTENT_UNAVAILABLE","文件内容尚不可用");
        String key,media,name;switch(variant){case "original"->{key="original";media=r.media();name=r.name();}case "thumbnail"->{if(!r.thumbnail())throw new ApiException(404,"DERIVATIVE_NOT_READY","缩略图尚未生成");key="thumbnail.jpg";media="image/jpeg";name="thumbnail.jpg";}case "preview"->{if(!r.preview())throw new ApiException(404,"DERIVATIVE_NOT_READY","预览图尚未生成");key="preview.jpg";media="image/jpeg";name="preview.jpg";}default->throw invalid("图片版本无效");}
        FileContentResolver.OpenContent opened=contentResolver.open(r.id(),r.project(),variant);return new Content(opened.body(),media,name,opened.bytes());
    }
    private void readable(AuthService.AuthContext context,Row r){Actor a=actor(context);List<Map<String,Object>> links=jdbc.queryForList("SELECT resource_type,resource_id,project_id,purpose FROM file_links WHERE file_id=?",r.id());
        if("AFTERSALES_REVIEWER".equals(a.role())){
            if(links.size()!=1||!READY.contains(r.state())||!Set.of("AFTERSALE_BEFORE","AFTERSALE_AFTER").contains(r.purpose()))throw forbidden();Map<String,Object> link=links.get(0);
            if(!"AFTERSALE".equals(link.get("resource_type"))||!r.project().equals(link.get("project_id"))||!r.purpose().equals(link.get("purpose")))throw forbidden();
            if(jdbc.queryForObject("SELECT COUNT(*) FROM aftersales a JOIN projects p ON p.id=a.project_id WHERE a.id=? AND a.project_id=? AND p.deleted_at IS NULL AND a.deleted_at IS NULL AND EXISTS (SELECT 1 FROM aftersale_submissions s WHERE s.aftersale_id=a.id)",Integer.class,link.get("resource_id"),r.project())!=1)throw forbidden();return;
        }
        project(a,r.project(),r.purpose(),false);
        if(links.isEmpty()){if(!r.uploader().equals(a.id()))throw forbidden();}
        else{Map<String,Object> l=links.get(0);if(!r.project().equals(l.get("project_id"))||!READY.contains(r.state()))throw forbidden();resource((String)l.get("resource_type"),(String)l.get("resource_id"),r.project());}
    }
    private void resource(String type,String id,String project){String table=switch(type){case "RECTIFICATION"->"rectifications";case "HIDDEN"->"hidden_records";case "AFTERSALE"->"aftersales";default->throw forbidden();};if(jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE id=? AND project_id=? AND deleted_at IS NULL",Integer.class,id,project)!=1)throw new ApiException(403,"FILE_RESOURCE_UNAVAILABLE","附件所属业务不存在、已删除或不在项目内");}
    private Actor owner(AuthService.AuthContext context,Row r,boolean write){Actor a=actor(context);if(!r.uploader().equals(a.id()))throw forbidden();project(a,r.project(),r.purpose(),write);return a;}
    private Actor actor(AuthService.AuthContext context){
        if(context==null||context.user()==null||context.identity()==null||!context.user().id().equals(context.identity().boundUserId()))throw forbidden();
        List<Map<String,Object>> users=jdbc.queryForList("SELECT role,status,permission_version FROM p0_users WHERE id=? AND deleted_at IS NULL",context.user().id());if(users.isEmpty())throw new ApiException(401,"IDENTITY_REVOKED","人员身份已失效");Map<String,Object> u=users.get(0);
        if(!"ACTIVE".equals(u.get("status"))||((Number)u.get("permission_version")).longValue()!=context.identity().permissionVersion())throw new ApiException(401,"PERMISSIONS_CHANGED","人员权限已变化，请重新登录");
        if(jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=? AND provider=? AND tenant_key=? AND external_id=?",Integer.class,context.user().id(),context.identity().provider().id(),context.identity().tenant(),context.identity().externalId())!=1)throw forbidden();
        return new Actor(context.user().id(),(String)u.get("role"));
    }
    private void project(Actor a,String id,String purpose,boolean write){FileStore.identifier(id);List<String> manager=jdbc.queryForList("SELECT manager_id FROM projects WHERE id=? AND deleted_at IS NULL",String.class,id);if(manager.isEmpty())throw forbidden();boolean management=Set.of("ADMIN","SUPER_ADMIN").contains(a.role()),current=PersonnelRole.isProjectManager(a.role())&&manager.get(0).equals(a.id()),member=Set.of("DESIGNER","WORKER","CUSTOMER").contains(a.role());
        if(!management&&!current&&(!member||jdbc.queryForObject("SELECT COUNT(*) FROM project_members WHERE project_id=? AND user_id=?",Integer.class,id,a.id())==0))throw forbidden();
        if(write&&!(Set.of("RECTIFICATION_BEFORE","AFTERSALE_BEFORE").contains(purpose)||Set.of("RECTIFICATION_AFTER","AFTERSALE_AFTER").contains(purpose)&&(management||current)||"HIDDEN".equals(purpose)&&(management||current||"WORKER".equals(a.role()))))throw forbidden();
    }
    private void capacity(long bytes){Map<String,Object> c=jdbc.queryForMap("SELECT reserved_bytes,stored_bytes FROM file_capacity WHERE id=1 FOR UPDATE");long reserved=((Number)c.get("reserved_bytes")).longValue(),stored=((Number)c.get("stored_bytes")).longValue();if(bytes>10000000000L-reserved-stored)throw new ApiException(507,"FILE_LOGICAL_CAPACITY_FULL","本应用逻辑容量不足，原件不会被自动删除，请联系管理员");jdbc.update("UPDATE file_capacity SET reserved_bytes=reserved_bytes+? WHERE id=1",bytes);}
    private Row row(String id,boolean lock){FileStore.identifier(id);List<Row> rows=jdbc.query(SELECT+" WHERE f.id=?"+(lock?" FOR UPDATE":""),this::map,id);if(rows.isEmpty())throw new ApiException(404,"UPLOAD_NOT_FOUND","上传或文件不存在");return rows.get(0);}
    private Row map(ResultSet r,int n)throws SQLException{return new Row(r.getString("id"),r.getString("project_id"),r.getString("uploader_id"),r.getString("purpose"),r.getString("file_name"),r.getString("media_type"),r.getLong("byte_size"),r.getString("sha256"),r.getString("storage_state"),r.getString("wedrive_file_id"),r.getBoolean("thumbnail_ready"),r.getBoolean("preview_ready"),r.getTimestamp("expires_at").toInstant(),r.getInt("part_count"),r.getString("last_error"));}
    private UploadView view(Row r){return new UploadView(r.id(),r.id(),r.project(),r.purpose(),r.name(),r.media(),r.bytes(),r.sha(),"RECEIVING".equals(r.state())&&!r.expires().isAfter(clock.instant())?"EXPIRED":r.state(),PART_BYTES,r.parts(),jdbc.queryForList("SELECT part_index FROM file_upload_parts WHERE upload_id=? ORDER BY part_index",Integer.class,r.id()),r.expires(),Set.of("RECEIVING","CANCELLED","EXPIRED").contains(r.state())?null:fileView(r),r.error());}
    private FileView fileView(Row r){String base="/api/v1/files/"+r.id()+"/content?variant=";return new FileView(r.id(),r.name(),r.media(),r.bytes(),r.sha(),r.state(),base+"original",r.thumbnail()?base+"thumbnail":null,r.preview()?base+"preview":null);}
    private void receiving(Row r){if(!"RECEIVING".equals(r.state()))throw conflict("UPLOAD_NOT_RECEIVING","该会话已停止接收分片");if(!r.expires().isAfter(clock.instant()))throw new ApiException(410,"UPLOAD_EXPIRED","上传会话已过期，本地数据保留待安全处理");}
    private <T>T locked(Supplier<T> work){return tx.execute(s->{jdbc.queryForObject("SELECT id FROM personnel_security_lock WHERE id=1 FOR UPDATE",Integer.class);return work.get();});}
    private void event(String file,String actor,String action){jdbc.update("INSERT INTO file_events(file_id,actor_user_id,action) VALUES (?,?,?)",file,actor,action);}
    private static void identifiers(List<String> ids){if(ids==null||ids.size()>100||new HashSet<>(ids).size()!=ids.size())throw invalid("附件ID列表无效或重复");ids.forEach(FileStore::identifier);}
    private static void hash(String sha){if(sha==null||!sha.matches("[0-9a-f]{64}"))throw invalid("请提供小写SHA-256摘要");}
    private static ApiException invalid(String text){return new ApiException(400,"FILE_INPUT_INVALID",text);}
    private static ApiException conflict(String code,String text){return new ApiException(409,code,text);}
    private static ApiException forbidden(){return new ApiException(403,"FILE_ACCESS_FORBIDDEN","当前身份没有该项目文件的操作权限");}
    private static ApiException storage(){return new ApiException(503,"FILE_STORAGE_UNAVAILABLE","本机持久化存储暂不可用，原件与上传会话将保留，请稍后恢复");}

    /** 本地衍生图和微盘传输独立运行；外部参数未就绪时不发出请求。 */
    @Scheduled(fixedDelayString="${FILES_WORKER_DELAY_MS:3000}",scheduler="fileScheduler")
    public void processPending(){
        if(!settings.workerEnabled())return;
        try{
            for(String id:jdbc.queryForList("SELECT id FROM files WHERE storage_state IN ('TEMP_READY','UPLOADING','VERIFYING','WEDRIVE_READY','ARCHIVING','NAS_VERIFIED','CLEAN_ELIGIBLE','RECOVERY_REQUIRED') AND (thumbnail_ready=FALSE OR preview_ready=FALSE) AND derivative_error IS NULL ORDER BY created_at,id LIMIT 1",String.class)){
                Row r=row(id,false);try{images.derivatives(id,r.media());jdbc.update("UPDATE files SET thumbnail_ready=TRUE,preview_ready=TRUE WHERE id=?",id);archiveEnqueuer.enqueue(id);}catch(IOException|RuntimeException ex){jdbc.update("UPDATE files SET derivative_error='DERIVATIVE_FAILED' WHERE id=?",id);}
            }
            recoverInterrupted();
            if(!gateway.configured())return;
            List<String> next=jdbc.queryForList("SELECT file_id FROM file_transfer_jobs WHERE job_state IN ('PENDING','RETRY_WAIT') AND (next_attempt_at IS NULL OR next_attempt_at<=?) ORDER BY updated_at LIMIT 1",String.class,Timestamp.from(clock.instant()));if(!next.isEmpty())transfer(next.get(0));
        }catch(RuntimeException ignored){/* 不输出可能含URL/路径/凭据的异常；持久租约到期后转人工核实，绝不伪报成功。 */}
    }
    void recoverInterrupted(){locked(()->{List<String> abandoned=jdbc.queryForList("SELECT file_id FROM file_transfer_jobs WHERE job_state='RUNNING' AND lease_until<? FOR UPDATE",String.class,Timestamp.from(clock.instant()));for(String id:abandoned){Row r=row(id,true);jdbc.update("UPDATE file_transfer_jobs SET job_state=?,last_error='PROCESS_INTERRUPTED',lease_until=NULL WHERE file_id=?",r.remote()==null?"RECOVERY_REQUIRED":"RETRY_WAIT",id);jdbc.update("UPDATE files SET storage_state=? WHERE id=?",r.remote()==null?"RECOVERY_REQUIRED":"VERIFYING",id);jdbc.update("UPDATE file_uploads SET last_error='PROCESS_INTERRUPTED' WHERE id=?",id);event(id,null,"TRANSFER_INTERRUPTED_RETAINED");}return null;});}
    void transfer(String id){
        Row claimed=locked(()->{List<String> states=jdbc.queryForList("SELECT job_state FROM file_transfer_jobs WHERE file_id=? FOR UPDATE",String.class,id);if(states.isEmpty()||!Set.of("PENDING","RETRY_WAIT").contains(states.get(0)))return null;Row r=row(id,true);
            List<Map<String,Object>> users=jdbc.queryForList("SELECT role,status FROM p0_users WHERE id=? AND deleted_at IS NULL",r.uploader());
            try{if(users.isEmpty()||!"ACTIVE".equals(users.get(0).get("status"))||jdbc.queryForObject("SELECT COUNT(*) FROM p0_user_identities WHERE user_id=?",Integer.class,r.uploader())==0)throw forbidden();project(new Actor(r.uploader(),(String)users.get(0).get("role")),r.project(),r.purpose(),true);}
            catch(ApiException ex){jdbc.update("UPDATE file_transfer_jobs SET job_state='RECOVERY_REQUIRED',last_error='UPLOADER_PERMISSION_CHANGED' WHERE file_id=?",id);jdbc.update("UPDATE file_uploads SET last_error='UPLOADER_PERMISSION_CHANGED' WHERE id=?",id);return null;}
            jdbc.update("UPDATE file_transfer_jobs SET job_state='RUNNING',attempt_count=attempt_count+1,lease_until=? WHERE file_id=?",Timestamp.from(clock.instant().plusSeconds(900)),id);jdbc.update("UPDATE files SET storage_state=? WHERE id=?",r.remote()==null?"UPLOADING":"VERIFYING",id);event(id,null,"WEDRIVE_TRANSFER_STARTED");return r;
        });if(claimed==null)return;
        boolean remoteKnown=claimed.remote()!=null;
        try{
            String remote=claimed.remote();if(remote==null){remote=gateway.upload(store.path(id,"original"),"buildcare-"+id+switch(claimed.media()){case "image/png"->".png";case "image/webp"->".webp";default->".jpg";},claimed.bytes(),claimed.sha());if(remote==null||remote.isBlank()||remote.length()>512)throw new SafeWeDriveHttp.Failure("WEDRIVE_INVALID_RESPONSE");
                jdbc.update("UPDATE files SET wedrive_file_id=?,storage_state='VERIFYING' WHERE id=?",remote,id);remoteKnown=true;}
            gateway.verify(remote,claimed.bytes(),claimed.sha());
            locked(()->{Row r=row(id,true);if(!READY.contains(r.state())){jdbc.queryForMap("SELECT reserved_bytes FROM file_capacity WHERE id=1 FOR UPDATE");jdbc.update("UPDATE file_capacity SET reserved_bytes=reserved_bytes-?,stored_bytes=stored_bytes+? WHERE id=1",r.bytes(),r.bytes());jdbc.update("UPDATE files SET storage_state='WEDRIVE_READY' WHERE id=?",id);jdbc.update("UPDATE file_transfer_jobs SET job_state='DONE',lease_until=NULL,last_error=NULL WHERE file_id=?",id);jdbc.update("UPDATE file_uploads SET last_error=NULL WHERE id=?",id);event(id,null,"WEDRIVE_READBACK_VERIFIED");}return null;});
            archiveEnqueuer.enqueue(id);
        }catch(IOException|RuntimeException ex){final boolean known=remoteKnown;String code=ex instanceof SafeWeDriveHttp.Failure failure?failure.code:ex instanceof ApiException api?api.code():"WEDRIVE_TRANSFER_FAILED";
            locked(()->{jdbc.update("UPDATE file_transfer_jobs SET job_state=?,lease_until=NULL,next_attempt_at=?,last_error=? WHERE file_id=?",known?"RETRY_WAIT":"RECOVERY_REQUIRED",known?Timestamp.from(clock.instant().plusSeconds(60)):null,code,id);jdbc.update("UPDATE files SET storage_state=? WHERE id=?",known?"VERIFYING":"RECOVERY_REQUIRED",id);jdbc.update("UPDATE file_uploads SET last_error=? WHERE id=?",code,id);event(id,null,known?"WEDRIVE_READBACK_RETRY":"WEDRIVE_OUTCOME_UNKNOWN");return null;});
        }
    }
}
