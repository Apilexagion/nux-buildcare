package cn.meijia.buildcare;

import static cn.meijia.buildcare.RectificationAccess.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 每张隐蔽照片一条记录；说明编辑保留每次版本，工人无说明编辑权。 */
@Service
public class HiddenRecordService {
    public record CreateInput(String area,String description,List<String> fileIds,String capturedAt,String idempotencyKey) {}
    public record EditInput(String area,String description,Long expectedVersion) {}
    private record Row(String id,String projectId,String uploaderId,String area,String description,String capturedAt,String fileId,long version,String createdAt,String updatedAt) {}
    private final JdbcTemplate jdbc; private final RectificationAccess access; private final BusinessFiles files; private final BusinessEvents events;
    public HiddenRecordService(JdbcTemplate jdbc,RectificationAccess access,BusinessFiles files,BusinessEvents events){this.jdbc=jdbc;this.access=access;this.files=files;this.events=events;}
    public PersonnelService.Page<Map<String,Object>> list(AuthService.AuthContext context,String projectId,String q,int page,int size){
        IdentityStore.User actor=access.actor(context,false);Project project=access.project(projectId,actor,false);pagination(page,size);
        List<Object> args=new ArrayList<>();args.add(projectId);String where=" WHERE project_id=? AND deleted_at IS NULL AND EXISTS (SELECT 1 FROM projects p WHERE p.id=hidden_records.project_id AND p.deleted_at IS NULL)";
        if(q!=null&&!q.isBlank()){String value=search(q);where+=" AND (area LIKE ? ESCAPE '!' OR description LIKE ? ESCAPE '!')";args.add(value);args.add(value);}
        long total=jdbc.queryForObject("SELECT COUNT(*) FROM hidden_records"+where,Long.class,args.toArray());args.add(size);args.add((page-1)*size);
        List<Map<String,Object>> items=jdbc.query("SELECT * FROM hidden_records"+where+" ORDER BY created_at DESC,id LIMIT ? OFFSET ?",(rs,n)->view(context,row(rs,n),actor,project.managerId(),false),args.toArray());return new PersonnelService.Page<>(items,total,page,size);
    }
    public Map<String,Object> get(AuthService.AuthContext context,String id){IdentityStore.User actor=access.actor(context,false);Row row=find(id,false);Project project=access.project(row.projectId(),actor,false);return view(context,row,actor,project.managerId(),true);}
    public Map<String,Object> create(AuthService.AuthContext context,String projectId,CreateInput input,String requestId){
        if(input==null)throw invalid("请求内容不能为空");
        return access.write(context,actor->{Project project=access.project(projectId,actor,true);
            if(!management(actor)&&!project.managerId().equals(actor.id())&&!"WORKER".equals(actor.role()))throw forbidden();
            return access.command(actor.id(),"HIDDEN_CREATE:"+projectId,input.idempotencyKey(),input,()->{
                String area=field(input.area(),100,false),description=field(input.description(),500,true);List<String> ids=files(input.fileIds());Timestamp captured=capturedAt(input.capturedAt());List<Map<String,Object>> result=new ArrayList<>();
                for(String file:ids){String id=UUID.randomUUID().toString();
                    jdbc.update("INSERT INTO hidden_records(id,project_id,uploader_id,area,description,captured_at,file_id) VALUES (?,?,?,?,?,?,?)",id,projectId,actor.id(),area,description,captured,file);
                    files.associate(context,projectId,"HIDDEN",id,"HIDDEN",List.of(file));
                    saveVersion(id,projectId,actor.id(),1,area,description);
                    access.audit(projectId,"HIDDEN",id,actor.id(),"HIDDEN_CREATED",null,Map.of("fileId",file,"description",description),requestId);
                    events.publish("CREATED",projectId,"HIDDEN",id,actor.id(),project.managerId(),actor.id());
                    result.add(view(context,find(id,false),actor,project.managerId(),true));
                }
                return Map.of("items",result);
            });
        });
    }
    public Map<String,Object> edit(AuthService.AuthContext context,String id,EditInput input,String requestId){
        if(input==null)throw invalid("请求内容不能为空");
        return access.write(context,actor->{Row initial=find(id,false);Project project=access.project(initial.projectId(),actor,true);Row row=find(id,true);
            if(!canEdit(row,actor,project.managerId()))throw forbidden();version(row.version(),input.expectedVersion());
            String area=field(input.area(),100,false),description=field(input.description(),500,true);
            if(Objects.equals(area,row.area())&&description.equals(row.description()))return view(context,row,actor,project.managerId(),true);
            jdbc.update("UPDATE hidden_records SET area=?,description=?,updated_at=? WHERE id=?",area,description,access.now(),id);Row changed=find(id,false);
            saveVersion(id,row.projectId(),actor.id(),changed.version(),area,description);
            Map<String,Object> before=new LinkedHashMap<>();before.put("area",row.area());before.put("description",row.description());before.put("version",row.version());
            Map<String,Object> after=new LinkedHashMap<>();after.put("area",area);after.put("description",description);after.put("version",changed.version());
            access.audit(row.projectId(),"HIDDEN",id,actor.id(),"HIDDEN_DESCRIPTION_UPDATED",before,after,requestId);
            return view(context,changed,actor,project.managerId(),true);
        });
    }
    private void saveVersion(String id,String projectId,String actor,long version,String area,String description){jdbc.update("INSERT INTO hidden_record_versions(id,hidden_record_id,project_id,actor_id,record_version,area,description) VALUES (?,?,?,?,?,?,?)",UUID.randomUUID().toString(),id,projectId,actor,version,area,description);}
    private Row find(String id,boolean lock){identifier(id);List<Row> rows=jdbc.query("SELECT * FROM hidden_records WHERE id=? AND deleted_at IS NULL AND EXISTS (SELECT 1 FROM projects p WHERE p.id=hidden_records.project_id AND p.deleted_at IS NULL)"+(lock?" FOR UPDATE":""),this::row,id);if(rows.isEmpty())throw new ApiException(404,"HIDDEN_RECORD_NOT_FOUND","隐蔽记录不存在");return rows.get(0);}
    private Row row(ResultSet rs,int n)throws SQLException{Timestamp captured=rs.getTimestamp("captured_at");return new Row(rs.getString("id"),rs.getString("project_id"),rs.getString("uploader_id"),rs.getString("area"),rs.getString("description"),captured==null?null:captured.toInstant().toString(),rs.getString("file_id"),rs.getLong("version"),rs.getTimestamp("created_at").toInstant().toString(),rs.getTimestamp("updated_at").toInstant().toString());}
    private boolean canEdit(Row row,IdentityStore.User actor,String manager){return management(actor)||(manager.equals(actor.id())&&row.uploaderId().equals(actor.id()));}
    private Map<String,Object> view(AuthService.AuthContext context,Row row,IdentityStore.User actor,String manager,boolean history){
        Map<String,Object> result=new LinkedHashMap<>();result.put("id",row.id());result.put("projectId",row.projectId());result.put("uploaderId",row.uploaderId());result.put("area",row.area());result.put("description",row.description());result.put("capturedAt",row.capturedAt());result.put("version",row.version());result.put("createdAt",row.createdAt());result.put("updatedAt",row.updatedAt());result.put("files",files.describe(context,List.of(row.fileId())));result.put("capabilities",Map.of("canEdit",canEdit(row,actor,manager)));
        if(history)result.put("versions",jdbc.query("SELECT * FROM hidden_record_versions WHERE hidden_record_id=? ORDER BY record_version",(rs,n)->{Map<String,Object> item=new LinkedHashMap<>();item.put("id",rs.getString("id"));item.put("actorId",rs.getString("actor_id"));item.put("version",rs.getLong("record_version"));item.put("area",rs.getString("area"));item.put("description",rs.getString("description"));item.put("createdAt",rs.getTimestamp("created_at").toInstant().toString());return item;},row.id()));return result;
    }
    private static Timestamp capturedAt(String value){if(value==null||value.isBlank())return null;try{Instant instant=Instant.parse(value);if(instant.isBefore(Instant.parse("1970-01-01T00:00:01Z"))||instant.isAfter(Instant.parse("2038-01-19T03:14:07Z")))throw invalid("拍摄时间超出可保存范围");return Timestamp.from(instant);}catch(DateTimeParseException exception){throw invalid("拍摄时间格式无效");}}
}
