package cn.meijia.buildcare;

import static cn.meijia.buildcare.RectificationAccess.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 仅超管的证据修订及逻辑留档。既有提交/审核/文件不改写，不提供恢复或物理删除。 */
@Service
public class SuperDataService {
    public record RectificationEdit(String title,String area,String requirement,String dueDate,
            List<String> beforeFileIds,List<String> afterFileIds,Long expectedVersion,Boolean confirm,String reason,String idempotencyKey){}
    public record AftersaleEdit(String title,String area,String description,String cause,String method,String result,
            List<String> beforeFileIds,List<String> afterFileIds,Long expectedVersion,Boolean confirm,String reason,String idempotencyKey){}
    public record HiddenEdit(String area,String description,String fileId,Long expectedVersion,Boolean confirm,String reason,String idempotencyKey){}
    public record DeleteInput(Long expectedVersion,Boolean confirm,String reason,String idempotencyKey){}
    private static final Map<String,String> TABLES=Map.of("project","projects","person","p0_users","rectification","rectifications","aftersale","aftersales","hidden","hidden_records");
    private static final String PERSON_COLUMNS="id,display_name,phone,role,status,preferred_provider,permission_version,version,created_at,updated_at,deleted_at";
    private final JdbcTemplate jdbc;private final RectificationAccess access;private final BusinessFiles files;
    private final BusinessEvents events;private final PersonnelService personnel;
    public SuperDataService(JdbcTemplate jdbc,RectificationAccess access,BusinessFiles files,BusinessEvents events,PersonnelService personnel){this.jdbc=jdbc;this.access=access;this.files=files;this.events=events;this.personnel=personnel;}

    public PersonnelService.Page<Map<String,Object>> list(AuthService.AuthContext context,String kind,String q,int page,int size){
        superActor(context);table(kind);pagination(page,size);String from=table(kind)+" r";String where=" WHERE r.deleted_at IS NULL";List<Object> args=new ArrayList<>();
        if(business(kind)){from+=" JOIN projects p ON p.id=r.project_id";where+=" AND p.deleted_at IS NULL";}
        if(q!=null&&!q.isBlank()){where+=" AND r."+switch(kind){case "person"->"display_name";case "project"->"name";case "hidden"->"description";default->"title";}+" LIKE ? ESCAPE '!'";args.add(search(q));}
        long total=jdbc.queryForObject("SELECT COUNT(*) FROM "+from+where,Long.class,args.toArray());args.add(size);args.add((page-1)*size);
        String columns="person".equals(kind)?prefixPerson():"r.*";
        List<Map<String,Object>> items=jdbc.query("SELECT "+columns+" FROM "+from+where+" ORDER BY r.created_at DESC,r.id LIMIT ? OFFSET ?",this::sqlRow,args.toArray());
        return new PersonnelService.Page<>(items,total,page,size);
    }
    public Map<String,Object> get(AuthService.AuthContext context,String kind,String id){superActor(context);Map<String,Object> row=live(kind,id,false);return view(kind,row);}
    public PersonnelService.Page<Map<String,Object>> revisions(AuthService.AuthContext context,String kind,String id,int page,int size){superActor(context);live(kind,id,false);pagination(page,size);long total=jdbc.queryForObject("SELECT COUNT(*) FROM super_data_revisions WHERE resource_kind=? AND resource_id=?",Long.class,kind,id);return new PersonnelService.Page<>(rows("SELECT * FROM super_data_revisions WHERE resource_kind=? AND resource_id=? ORDER BY created_at DESC,id LIMIT ? OFFSET ?",kind,id,size,(page-1)*size),total,page,size);}

    public Map<String,Object> editRectification(AuthService.AuthContext context,String id,RectificationEdit input,String request){
        if(input==null)throw invalid("请求内容不能为空");
        return access.write(context,actor->{requireSuper(actor);Map<String,Object> row=locked("rectification",id,actor);
            return access.command(actor.id(),"SUPER_EDIT_RECTIFICATION:"+id,input.idempotencyKey(),input,()->{
                String reason=danger(input.expectedVersion(),input.confirm(),input.reason(),row);
                String title=field(input.title(),80,true),area=field(input.area(),100,true),requirement=field(input.requirement(),500,true),due=due(input.dueDate());
                String project=text(row,"project_id");List<String> oldBefore=ids(row,"before_file_ids"),before=input.beforeFileIds()==null?oldBefore:files(input.beforeFileIds());
                Map<String,Object> latest=latest("rectification",row);List<String> oldAfter=latest==null?List.of():ids(latest,"after_file_ids");
                if(latest==null&&input.afterFileIds()!=null)throw conflict("COMPLETION_EVIDENCE_REQUIRED","尚无完成证据，请通过原提交接口提交，不能凭修订创建待审证据");
                List<String> after=input.afterFileIds()==null?oldAfter:files(input.afterFileIds());boolean evidence=!before.equals(oldBefore)||!after.equals(oldAfter);
                Map<String,Object> previous=snapshot("rectification",row);
                link(context,project,"RECTIFICATION",id,"RECTIFICATION_BEFORE",before,known("rectification",row,"BEFORE"));
                String submission=text(row,"latest_submission_id"),state=text(row,"status");
                if(evidence&&latest!=null){
                    link(context,project,"RECTIFICATION",id,"RECTIFICATION_AFTER",after,known("rectification",row,"AFTER"));
                    submission=UUID.randomUUID().toString();int attempt=nextAttempt("rectification",id);
                    jdbc.update("INSERT INTO rectification_submissions(id,rectification_id,project_id,submitted_by,attempt_number,after_file_ids) VALUES (?,?,?,?,?,?)",submission,id,project,actor.id(),attempt,JSON.toJson(after));state="REVIEW";
                }
                jdbc.update("UPDATE rectifications SET title=?,area=?,requirement=?,due_date=?,before_file_ids=?,status=?,latest_submission_id=?,updated_at=? WHERE id=?",title,area,requirement,due,JSON.toJson(before),state,submission,access.now(),id);
                Map<String,Object> changed=live("rectification",id,false);revision("rectification",row,changed,actor,reason,request,previous);
                if(evidence&&latest!=null)events.publish("SUBMITTED",project,"RECTIFICATION",id,actor.id(),text(changed,"responsible_id"),text(changed,"initiator_id"));
                return view("rectification",changed);
            });
        });
    }
    public Map<String,Object> editAftersale(AuthService.AuthContext context,String id,AftersaleEdit input,String request){
        if(input==null)throw invalid("请求内容不能为空");
        return access.write(context,actor->{requireSuper(actor);Map<String,Object> row=locked("aftersale",id,actor);
            return access.command(actor.id(),"SUPER_EDIT_AFTERSALE:"+id,input.idempotencyKey(),input,()->{
                String reason=danger(input.expectedVersion(),input.confirm(),input.reason(),row),project=text(row,"project_id");
                String title=field(input.title(),100,true),area=field(input.area(),100,true),description=field(input.description(),1000,true);
                List<String> oldBefore=ids(row,"before_file_ids"),before=input.beforeFileIds()==null?oldBefore:files(input.beforeFileIds());
                Map<String,Object> latest=latest("aftersale",row);
                if(latest==null&&(input.cause()!=null||input.method()!=null||input.result()!=null||input.afterFileIds()!=null))throw conflict("REPAIR_EVIDENCE_REQUIRED","尚无维修提交，请通过原维修接口提交，不能凭修订创建待审维修");
                String cause=latest==null?null:field(input.cause()==null?text(latest,"repair_cause"):input.cause(),2000,true);
                String method=latest==null?null:field(input.method()==null?text(latest,"repair_method"):input.method(),2000,true);
                String result=latest==null?null:field(input.result()==null?text(latest,"repair_result"):input.result(),2000,true);
                List<String> oldAfter=latest==null?List.of():ids(latest,"after_file_ids"),after=input.afterFileIds()==null?oldAfter:files(input.afterFileIds());
                boolean evidence=!before.equals(oldBefore)||!after.equals(oldAfter)||(latest!=null&&(!cause.equals(text(latest,"repair_cause"))||!method.equals(text(latest,"repair_method"))||!result.equals(text(latest,"repair_result"))));
                Map<String,Object> previous=snapshot("aftersale",row);
                link(context,project,"AFTERSALE",id,"AFTERSALE_BEFORE",before,known("aftersale",row,"BEFORE"));
                String submission=text(row,"latest_submission_id"),state=text(row,"status");
                if(evidence&&latest!=null){
                    link(context,project,"AFTERSALE",id,"AFTERSALE_AFTER",after,known("aftersale",row,"AFTER"));submission=UUID.randomUUID().toString();
                    jdbc.update("INSERT INTO aftersale_submissions(id,aftersale_id,project_id,submitted_by,attempt_number,repair_cause,repair_method,repair_result,after_file_ids) VALUES (?,?,?,?,?,?,?,?,?)",submission,id,project,actor.id(),nextAttempt("aftersale",id),cause,method,result,JSON.toJson(after));state="REVIEW";
                }
                jdbc.update("UPDATE aftersales SET title=?,area=?,description=?,before_file_ids=?,status=?,latest_submission_id=?,updated_at=? WHERE id=?",title,area,description,JSON.toJson(before),state,submission,access.now(),id);
                Map<String,Object> changed=live("aftersale",id,false);revision("aftersale",row,changed,actor,reason,request,previous);
                if(evidence&&latest!=null)events.publish("SUBMITTED",project,"AFTERSALE",id,actor.id(),text(changed,"responsible_id"),text(changed,"initiator_id"));return view("aftersale",changed);
            });
        });
    }
    public Map<String,Object> editHidden(AuthService.AuthContext context,String id,HiddenEdit input,String request){
        if(input==null)throw invalid("请求内容不能为空");
        return access.write(context,actor->{requireSuper(actor);Map<String,Object> row=locked("hidden",id,actor);
            return access.command(actor.id(),"SUPER_EDIT_HIDDEN:"+id,input.idempotencyKey(),input,()->{
                String reason=danger(input.expectedVersion(),input.confirm(),input.reason(),row),area=field(input.area(),100,false),description=field(input.description(),500,true),project=text(row,"project_id");
                String file=input.fileId()==null?text(row,"file_id"):input.fileId();identifier(file);Map<String,Object> before=snapshot("hidden",row);
                link(context,project,"HIDDEN",id,"HIDDEN",List.of(file),known("hidden",row,"BEFORE"));
                jdbc.update("UPDATE hidden_records SET area=?,description=?,file_id=?,updated_at=? WHERE id=?",area,description,file,access.now(),id);Map<String,Object> changed=live("hidden",id,false);
                jdbc.update("INSERT INTO hidden_record_versions(id,hidden_record_id,project_id,actor_id,record_version,area,description) VALUES (?,?,?,?,?,?,?)",UUID.randomUUID().toString(),id,project,actor.id(),number(changed,"version"),area,description);
                revision("hidden",row,changed,actor,reason,request,before);return view("hidden",changed);
            });
        });
    }

    public Map<String,Object> delete(AuthService.AuthContext context,String kind,String id,DeleteInput input,String request){
        table(kind);identifier(id);if(input==null)throw invalid("请求内容不能为空");
        return access.write(context,actor->{requireSuper(actor);
            return access.command(actor.id(),"SUPER_DELETE:"+kind+":"+id,input.idempotencyKey(),input,()->{
                Map<String,Object> row=locked(kind,id,actor);String reason=danger(input.expectedVersion(),input.confirm(),input.reason(),row);Map<String,Object> before=snapshot(kind,row);
                String project="project".equals(kind)?id:business(kind)?text(row,"project_id"):null;
                if("person".equals(kind))personnel.delete(context,id,input.expectedVersion(),true,request);
                else jdbc.update("UPDATE "+table(kind)+" SET deleted_at=?,updated_at=? WHERE id=?",access.now(),access.now(),id);
                Map<String,Object> effects=closeEffects(kind,id,project);String archive=UUID.randomUUID().toString();
                jdbc.update("INSERT INTO super_deleted_records(id,resource_kind,resource_id,project_id,actor_id,reason,request_id,record_version,snapshot,effects) VALUES (?,?,?,?,?,?,?,?,?,?)",archive,kind,id,project,actor.id(),reason,request,number(row,"version"),JSON.toJson(before),JSON.toJson(effects));
                if(project!=null)access.audit(project,resourceType(kind),id,actor.id(),"SUPER_DATA_DELETED",before,Map.of("archiveId",archive,"reason",reason,"effects",effects),request);
                return Map.of("archiveId",archive,"kind",kind,"id",id,"deleted",true,"effects",effects);
            });
        });
    }
    public PersonnelService.Page<Map<String,Object>> deleted(AuthService.AuthContext context,String kind,int page,int size){
        superActor(context);pagination(page,size);List<Object> args=new ArrayList<>();String where="";if(kind!=null&&!kind.isBlank()){table(kind);where=" WHERE resource_kind=?";args.add(kind);}
        long total=jdbc.queryForObject("SELECT COUNT(*) FROM super_deleted_records"+where,Long.class,args.toArray());args.add(size);args.add((page-1)*size);
        return new PersonnelService.Page<>(jdbc.query("SELECT id,resource_kind,resource_id,project_id,actor_id,reason,request_id,record_version,effects,created_at FROM super_deleted_records"+where+" ORDER BY created_at DESC,id LIMIT ? OFFSET ?",this::sqlRow,args.toArray()),total,page,size);
    }
    public Map<String,Object> deletedRecord(AuthService.AuthContext context,String id){superActor(context);identifier(id);List<Map<String,Object>> rows=rows("SELECT * FROM super_deleted_records WHERE id=?",id);if(rows.isEmpty())throw new ApiException(404,"DELETED_RECORD_NOT_FOUND","留档记录不存在");return rows.get(0);}

    private Map<String,Object> locked(String kind,String id,IdentityStore.User actor){
        Map<String,Object> initial=live(kind,id,false);
        if(business(kind)){Map<String,Object> project=live("project",text(initial,"project_id"),true);access.project(text(project,"id"),actor,false);}
        return live(kind,id,true);
    }
    private Map<String,Object> live(String kind,String id,boolean lock){
        identifier(id);String sql="SELECT "+("person".equals(kind)?PERSON_COLUMNS:"*")+" FROM "+table(kind)+" WHERE id=? AND deleted_at IS NULL"+(lock?" FOR UPDATE":"");
        List<Map<String,Object>> rows=rows(sql,id);if(rows.isEmpty())throw new ApiException(404,"DATA_NOT_FOUND","记录不存在或已删除");Map<String,Object> row=rows.get(0);
        if(business(kind)&&jdbc.queryForObject("SELECT COUNT(*) FROM projects WHERE id=? AND deleted_at IS NULL",Integer.class,text(row,"project_id"))!=1)throw new ApiException(404,"PROJECT_NOT_FOUND","项目不存在或已删除");return row;
    }
    private Map<String,Object> view(String kind,Map<String,Object> row){Map<String,Object> value=new LinkedHashMap<>();value.put("kind",kind);value.put("id",text(row,"id"));value.put("version",number(row,"version"));value.put("record",snapshot(kind,row));if("project".equals(kind)||"person".equals(kind)){String path="/api/v1/"+("project".equals(kind)?"projects":"admin/users");value.put("existingEditPath",path+"/"+text(row,"id"));value.put("existingCreatePath",path);}return value;}
    private Map<String,Object> snapshot(String kind,Map<String,Object> row){
        Map<String,Object> snapshot=new LinkedHashMap<>();snapshot.put("record",new LinkedHashMap<>(row));String id=text(row,"id");
        if(Set.of("rectification","aftersale").contains(kind)){snapshot.put("submissions",rows("SELECT * FROM "+kind+"_submissions WHERE "+kind+"_id=? ORDER BY attempt_number",id));snapshot.put("reviews",rows("SELECT * FROM "+kind+"_reviews WHERE "+kind+"_id=? ORDER BY created_at,id",id));}
        else if("hidden".equals(kind))snapshot.put("versions",rows("SELECT * FROM hidden_record_versions WHERE hidden_record_id=? ORDER BY record_version",id));
        else if("person".equals(kind)){snapshot.put("memberProjectIds",jdbc.queryForList("SELECT project_id FROM project_members WHERE user_id=? ORDER BY project_id",String.class,id));snapshot.put("boundProviders",jdbc.queryForList("SELECT DISTINCT provider FROM p0_user_identities WHERE user_id=? ORDER BY provider",String.class,id));}
        else if("project".equals(kind)){
            snapshot.put("memberIds",jdbc.queryForList("SELECT user_id FROM project_members WHERE project_id=? ORDER BY user_id",String.class,id));
            snapshot.put("projectAuditEvents",rows("SELECT id,project_id,actor_user_id,action,request_id,before_snapshot,after_snapshot,created_at FROM project_audit_events WHERE project_id=? ORDER BY id",id));
            snapshot.put("businessAuditEvents",rows("SELECT id,project_id,resource_type,resource_id,actor_id,action,request_id,before_snapshot,after_snapshot,created_at FROM business_audit_events WHERE project_id=? ORDER BY id",id));
            for(String child:List.of("rectification","aftersale","hidden")){List<Map<String,Object>> children=rows("SELECT * FROM "+table(child)+" WHERE project_id=? ORDER BY id",id);snapshot.put(child+"Records",children.stream().map(r->snapshot(child,r)).toList());}
        }
        if(business(kind))snapshot.put("superRevisions",rows("SELECT id,actor_id,reason,request_id,previous_version,resulting_version,created_at FROM super_data_revisions WHERE resource_kind=? AND resource_id=? ORDER BY created_at,id",kind,id));return snapshot;
    }
    private void revision(String kind,Map<String,Object> before,Map<String,Object> after,IdentityStore.User actor,String reason,String request,Map<String,Object> previous){
        String id=text(before,"id"),project=text(before,"project_id");Map<String,Object> next=snapshot(kind,after);
        jdbc.update("INSERT INTO super_data_revisions(id,resource_kind,resource_id,project_id,actor_id,reason,request_id,previous_version,resulting_version,before_snapshot,after_snapshot) VALUES (?,?,?,?,?,?,?,?,?,?,?)",UUID.randomUUID().toString(),kind,id,project,actor.id(),reason,request,number(before,"version"),number(after,"version"),JSON.toJson(previous),JSON.toJson(next));
        access.audit(project,resourceType(kind),id,actor.id(),"SUPER_DATA_REVISED",Map.of("reason",reason,"snapshot",previous),next,request);
    }
    private Map<String,Object> closeEffects(String kind,String id,String project){
        String condition;List<Object> args=new ArrayList<>();if("project".equals(kind)){condition="project_id=?";args.add(id);}else if("person".equals(kind)){condition="assignee_user_id=?";args.add(id);}else{condition="project_id=? AND resource_type=? AND resource_id=?";args.add(project);args.add(resourceType(kind));args.add(id);}
        List<Object> todoArgs=new ArrayList<>(List.of(access.now(),access.now()));todoArgs.addAll(args);
        int todos=jdbc.update("UPDATE work_todos SET status='DONE',version=version+1,completed_at=?,updated_at=? WHERE status='PENDING' AND "+condition,todoArgs.toArray());
        String outboxCondition="person".equals(kind)?"o.recipient_user_id=?":condition.replace("project_id","e.project_id").replace("resource_type","e.resource_type").replace("resource_id","e.resource_id");
        List<Object> outboxArgs=new ArrayList<>();outboxArgs.add(access.now());outboxArgs.addAll(args);
        int canceled=jdbc.update("UPDATE notification_outbox o JOIN business_events e ON e.id=o.event_id SET o.status='CANCELED',o.updated_at=? WHERE o.status IN ('PENDING','FAILED','BLOCKED') AND "+outboxCondition,outboxArgs.toArray());
        long uncertain=jdbc.queryForObject("SELECT COUNT(*) FROM notification_outbox o JOIN business_events e ON e.id=o.event_id WHERE o.status IN ('SENDING','UNKNOWN') AND "+outboxCondition,Long.class,args.toArray());
        int invites="project".equals(kind)?jdbc.update("UPDATE p0_identity_invites SET revoked_at=? WHERE project_id=? AND consumed_at IS NULL AND revoked_at IS NULL",access.now(),id):0;
        return Map.of("completedTodos",todos,"canceledPendingOutbox",canceled,"uncertainOutboxNotRecalled",uncertain,"revokedProjectInvites",invites);
    }
    private Set<String> known(String kind,Map<String,Object> row,String phase){
        Set<String> values=new HashSet<>();String id=text(row,"id");if("hidden".equals(kind))values.add(text(row,"file_id"));else if("BEFORE".equals(phase))values.addAll(ids(row,"before_file_ids"));else for(Map<String,Object> previous:rows("SELECT after_file_ids FROM "+kind+"_submissions WHERE "+kind+"_id=?",id))values.addAll(ids(previous,"after_file_ids"));
        String field="hidden".equals(kind)?"file_id":"before_file_ids";
        if("BEFORE".equals(phase))for(Map<String,Object> revision:rows("SELECT before_snapshot,after_snapshot FROM super_data_revisions WHERE resource_kind=? AND resource_id=?",kind,id))for(String side:List.of("before_snapshot","after_snapshot")){
            Object s=revision.get(side);if(s instanceof Map<?,?> snap&&snap.get("record") instanceof Map<?,?> record){Object raw=record.get(field);if(raw instanceof List<?> list)list.forEach(v->values.add(v.toString()));else if(raw!=null&&"hidden".equals(kind))values.add(raw.toString());}
        }return values;
    }
    private void link(AuthService.AuthContext context,String project,String type,String id,String purpose,List<String> desired,Set<String> known){
        List<String> old=desired.stream().filter(known::contains).toList(),fresh=desired.stream().filter(v->!known.contains(v)).toList();
        if(!old.isEmpty())files.retain(context,project,type,id,purpose,old);if(!fresh.isEmpty())files.associate(context,project,type,id,purpose,fresh);
    }
    private Map<String,Object> latest(String kind,Map<String,Object> row){String id=text(row,"latest_submission_id");if(id==null)return null;List<Map<String,Object>> values=rows("SELECT * FROM "+kind+"_submissions WHERE id=? AND "+kind+"_id=?",id,text(row,"id"));if(values.size()!=1)throw conflict("EVIDENCE_HISTORY_CONFLICT","最新证据历史缺失，不能继续更正");return values.get(0);}
    private int nextAttempt(String kind,String id){return jdbc.queryForObject("SELECT COALESCE(MAX(attempt_number),0)+1 FROM "+kind+"_submissions WHERE "+kind+"_id=?",Integer.class,id);}
    private String danger(Long expected,Boolean confirm,String reason,Map<String,Object> row){version(number(row,"version"),expected);if(!Boolean.TRUE.equals(confirm))throw conflict("SUPER_CONFIRMATION_REQUIRED","请再次确认本次更正或删除");return field(reason,500,true);}
    private IdentityStore.User superActor(AuthService.AuthContext context){IdentityStore.User actor=access.actor(context,false);requireSuper(actor);return actor;}
    private static void requireSuper(IdentityStore.User actor){if(!"SUPER_ADMIN".equals(actor.role()))throw forbidden();}
    private static String table(String kind){String table=TABLES.get(kind);if(table==null)throw invalid("数据类型无效");return table;}
    private static boolean business(String kind){return Set.of("rectification","aftersale","hidden").contains(kind);}
    private static String resourceType(String kind){return "aftersale".equals(kind)?"AFTERSALE":kind.toUpperCase(Locale.ROOT);}
    private static String prefixPerson(){return String.join(",",Arrays.stream(PERSON_COLUMNS.split(",")).map(v->"r."+v).toList());}
    private static String text(Map<String,Object> row,String key){Object value=row.get(key);return value==null?null:value.toString();}
    private static long number(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}
    private static List<String> ids(Map<String,Object> row,String key){Object value=row.get(key);if(value instanceof List<?> values)return values.stream().map(Object::toString).toList();return fileIds(value.toString());}
    private static String due(String value){if(value==null||value.isBlank())return null;try{if(!value.matches("\\d{4}-\\d{2}-\\d{2}"))throw invalid("整改期限格式无效");LocalDate parsed=LocalDate.parse(value);if(parsed.getYear()<1970||parsed.getYear()>9999)throw invalid("整改期限超出范围");return parsed.toString();}catch(DateTimeParseException e){throw invalid("整改期限格式无效");}}
    private List<Map<String,Object>> rows(String sql,Object...args){return jdbc.query(sql,this::sqlRow,args);}
    private Map<String,Object> sqlRow(ResultSet rs,int ignored)throws SQLException{
        Map<String,Object> row=new LinkedHashMap<>();var meta=rs.getMetaData();for(int i=1;i<=meta.getColumnCount();i++){String key=meta.getColumnLabel(i);Object value=rs.getObject(i);if("JSON".equalsIgnoreCase(meta.getColumnTypeName(i)))value=JSON.fromJson(rs.getString(i),Object.class);else if(value instanceof java.util.Date||value instanceof java.time.temporal.TemporalAccessor)value=value.toString();else if(value instanceof byte[])value=rs.getString(i);row.put(key,value);}return row;
    }
}
