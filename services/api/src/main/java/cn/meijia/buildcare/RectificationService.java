package cn.meijia.buildcare;

import static cn.meijia.buildcare.RectificationAccess.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** 四态人工审核；原始照片、历次提交和审核均保留。没有AI或接单步骤。 */
@Service
public class RectificationService {
    public record CreateInput(String title,String area,String requirement,String dueDate,List<String> beforeFileIds,String idempotencyKey,String responsibleId) {}
    public record SubmissionInput(List<String> afterFileIds,Long expectedVersion,String idempotencyKey) {}
    public record ReviewInput(String submissionId,String decision,String note,Long expectedVersion,String idempotencyKey) {}
    private record Row(String id,String projectId,String title,String area,String requirement,String dueDate,String status,String responsibleId,String initiatorId,List<String> beforeIds,String latestSubmissionId,long version,String createdAt,String updatedAt) {}
    private final JdbcTemplate jdbc;
    private final RectificationAccess access;
    private final BusinessFiles files;
    private final BusinessEvents events;
    public RectificationService(JdbcTemplate jdbc,RectificationAccess access,BusinessFiles files,BusinessEvents events){ this.jdbc=jdbc;this.access=access;this.files=files;this.events=events; }

    public PersonnelService.Page<Map<String,Object>> list(AuthService.AuthContext context,String projectId,String q,String filter,int page,int size){
        IdentityStore.User actor=access.actor(context,false); access.project(projectId,actor,false);
        return page(context,actor,projectId,q,filter,page,size);
    }
    public PersonnelService.Page<Map<String,Object>> reviewCenter(AuthService.AuthContext context,String q,int page,int size){
        IdentityStore.User actor=access.actor(context,false); if(!management(actor)) throw forbidden();
        return page(context,actor,null,q,"review",page,size);
    }
    private PersonnelService.Page<Map<String,Object>> page(AuthService.AuthContext context,IdentityStore.User actor,String projectId,String q,String filter,int page,int size){
        pagination(page,size); List<Object> args=new ArrayList<>(); String where=" WHERE r.deleted_at IS NULL AND p.deleted_at IS NULL";
        if(projectId!=null){where+=" AND r.project_id=?";args.add(projectId);}
        String state=filter==null||filter.isBlank()?"all":filter;
        where+=switch(state){case "all"->"";case "open"->" AND r.status<>'CLOSED'";case "review"->" AND r.status='REVIEW'";case "done"->" AND r.status='CLOSED'";default->throw invalid("整改筛选无效");};
        if(q!=null&&!q.isBlank()){String value=search(q);where+=" AND (r.title LIKE ? ESCAPE '!' OR r.area LIKE ? ESCAPE '!' OR r.requirement LIKE ? ESCAPE '!')";args.add(value);args.add(value);args.add(value);}
        long total=jdbc.queryForObject("SELECT COUNT(*) FROM rectifications r JOIN projects p ON p.id=r.project_id"+where,Long.class,args.toArray());
        args.add(size);args.add((page-1)*size);
        List<Map<String,Object>> items=jdbc.query("SELECT r.*,p.name AS project_name FROM rectifications r JOIN projects p ON p.id=r.project_id"+where+" ORDER BY r.created_at DESC,r.id LIMIT ? OFFSET ?",(rs,n)->{
            Map<String,Object> item=summary(row(rs,n),actor);item.put("projectName",rs.getString("project_name"));return item;
        },args.toArray());
        return new PersonnelService.Page<>(items,total,page,size);
    }
    public Map<String,Object> get(AuthService.AuthContext context,String id){
        IdentityStore.User actor=access.actor(context,false);Row row=find(id,false);access.project(row.projectId(),actor,false);return detail(context,row,actor);
    }
    public Map<String,Object> create(AuthService.AuthContext context,String projectId,CreateInput input,String requestId){
        if(input==null) throw invalid("请求内容不能为空");
        return access.write(context,actor->{
            Project project=access.project(projectId,actor,true);
            return access.command(actor.id(),"RECTIFICATION_CREATE:"+projectId,input.idempotencyKey(),input,()->{
                String title=field(input.title(),80,true),area=field(input.area(),100,true),requirement=field(input.requirement(),500,true),due=dueDate(input.dueDate());List<String> ids=files(input.beforeFileIds());
                String responsible=responsible(project,input.responsibleId());
                String id=UUID.randomUUID().toString();
                jdbc.update("INSERT INTO rectifications(id,project_id,title,area,requirement,due_date,responsible_id,initiator_id,before_file_ids) VALUES (?,?,?,?,?,?,?,?,?)",id,projectId,title,area,requirement,due,responsible,actor.id(),JSON.toJson(ids));
                files.associate(context,projectId,"RECTIFICATION",id,"RECTIFICATION_BEFORE",ids);
                access.audit(projectId,"RECTIFICATION",id,actor.id(),"RECTIFICATION_CREATED",null,Map.of("title",title,"status","PENDING","beforeFileIds",ids,"responsibleId",responsible),requestId);
                events.publish("CREATED",projectId,"RECTIFICATION",id,actor.id(),responsible,actor.id());
                return detail(context,find(id,false),actor);
            });
        });
    }
    public Map<String,Object> submit(AuthService.AuthContext context,String id,SubmissionInput input,String requestId){
        if(input==null) throw invalid("请求内容不能为空");
        return access.write(context,actor->{
            Row initial=find(id,false);access.project(initial.projectId(),actor,true);Row row=find(id,true);
            if(!management(actor)&&!row.responsibleId().equals(actor.id())) throw forbidden();
            return access.command(actor.id(),"RECTIFICATION_SUBMIT:"+id,input.idempotencyKey(),input,()->{
                version(row.version(),input.expectedVersion());
                if(!Set.of("PENDING","REWORK").contains(row.status())) throw conflict("RECTIFICATION_STATE_CONFLICT","只有待整改或审核驳回的记录可以提交");
                List<String> ids=files(input.afterFileIds());String submission=UUID.randomUUID().toString();
                int attempt=jdbc.queryForObject("SELECT COUNT(*)+1 FROM rectification_submissions WHERE rectification_id=?",Integer.class,id);
                jdbc.update("INSERT INTO rectification_submissions(id,rectification_id,project_id,submitted_by,attempt_number,after_file_ids) VALUES (?,?,?,?,?,?)",submission,id,row.projectId(),actor.id(),attempt,JSON.toJson(ids));
                files.associate(context,row.projectId(),"RECTIFICATION",id,"RECTIFICATION_AFTER",ids);
                jdbc.update("UPDATE rectifications SET status='REVIEW',latest_submission_id=?,updated_at=? WHERE id=?",submission,access.now(),id);
                access.audit(row.projectId(),"RECTIFICATION",id,actor.id(),"RECTIFICATION_SUBMITTED",Map.of("status",row.status()),Map.of("status","REVIEW","submissionId",submission,"afterFileIds",ids),requestId);
                events.publish("SUBMITTED",row.projectId(),"RECTIFICATION",id,actor.id(),row.responsibleId(),row.initiatorId());
                return detail(context,find(id,false),actor);
            });
        });
    }
    public Map<String,Object> review(AuthService.AuthContext context,String id,ReviewInput input,String requestId){
        if(input==null) throw invalid("请求内容不能为空");
        return access.write(context,actor->{
            if(!management(actor)) throw forbidden();Row initial=find(id,false);access.project(initial.projectId(),actor,true);Row row=find(id,true);
            return access.command(actor.id(),"RECTIFICATION_REVIEW:"+id,input.idempotencyKey(),input,()->{
                version(row.version(),input.expectedVersion());identifier(input.submissionId());
                if(!Set.of("APPROVE","REJECT").contains(Objects.toString(input.decision(),""))) throw invalid("请选择审核通过或驳回");
                String note=field(input.note(),500,"REJECT".equals(input.decision()));
                if(!"REVIEW".equals(row.status())||!input.submissionId().equals(row.latestSubmissionId())) throw conflict("RECTIFICATION_REVIEW_CONFLICT","只能审核最新待审提交");
                String status="APPROVE".equals(input.decision())?"CLOSED":"REWORK";
                String review=UUID.randomUUID().toString();
                jdbc.update("INSERT INTO rectification_reviews(id,rectification_id,submission_id,project_id,reviewer_id,decision,note) VALUES (?,?,?,?,?,?,?)",review,id,input.submissionId(),row.projectId(),actor.id(),input.decision(),note);
                jdbc.update("UPDATE rectifications SET status=?,updated_at=? WHERE id=?",status,access.now(),id);
                access.audit(row.projectId(),"RECTIFICATION",id,actor.id(),"RECTIFICATION_REVIEWED",Map.of("status",row.status()),Map.of("status",status,"reviewId",review,"submissionId",input.submissionId()),requestId);
                events.publish("CLOSED".equals(status)?"APPROVED":"REJECTED",row.projectId(),"RECTIFICATION",id,actor.id(),row.responsibleId(),row.initiatorId());
                return detail(context,find(id,false),actor);
            });
        });
    }
    public PersonnelService.Page<Map<String,Object>> auditEvents(AuthService.AuthContext context,String projectId,int page,int size){
        IdentityStore.User actor=access.actor(context,false);if(!management(actor))throw forbidden();access.project(projectId,actor,false);pagination(page,size);
        long total=jdbc.queryForObject("SELECT COUNT(*) FROM business_audit_events WHERE project_id=?",Long.class,projectId);
        List<Map<String,Object>> items=jdbc.query("SELECT * FROM business_audit_events WHERE project_id=? ORDER BY id DESC LIMIT ? OFFSET ?",(rs,n)->{
            Map<String,Object> item=new LinkedHashMap<>();item.put("id",rs.getLong("id"));item.put("projectId",rs.getString("project_id"));item.put("resourceType",rs.getString("resource_type"));item.put("resourceId",rs.getString("resource_id"));item.put("actorId",rs.getString("actor_id"));item.put("action",rs.getString("action"));item.put("requestId",rs.getString("request_id"));item.put("beforeSnapshot",JSON.fromJson(rs.getString("before_snapshot"),Map.class));item.put("afterSnapshot",JSON.fromJson(rs.getString("after_snapshot"),Map.class));item.put("createdAt",rs.getTimestamp("created_at").toInstant().toString());return item;
        },projectId,size,(page-1)*size);return new PersonnelService.Page<>(items,total,page,size);
    }
    private Row find(String id,boolean lock){identifier(id);List<Row> rows=jdbc.query("SELECT * FROM rectifications WHERE id=? AND deleted_at IS NULL AND EXISTS (SELECT 1 FROM projects p WHERE p.id=rectifications.project_id AND p.deleted_at IS NULL)"+(lock?" FOR UPDATE":""),this::row,id);if(rows.isEmpty())throw new ApiException(404,"RECTIFICATION_NOT_FOUND","整改记录不存在");return rows.get(0);}
    private Row row(ResultSet rs,int n)throws SQLException{return new Row(rs.getString("id"),rs.getString("project_id"),rs.getString("title"),rs.getString("area"),rs.getString("requirement"),rs.getString("due_date"),rs.getString("status"),rs.getString("responsible_id"),rs.getString("initiator_id"),fileIds(rs.getString("before_file_ids")),rs.getString("latest_submission_id"),rs.getLong("version"),rs.getTimestamp("created_at").toInstant().toString(),rs.getTimestamp("updated_at").toInstant().toString());}
    private String responsible(Project project,String requested){
        if(requested==null||requested.isBlank())return project.managerId();
        identifier(requested);
        long eligible=jdbc.queryForObject("SELECT COUNT(*) FROM p0_users u WHERE u.id=? AND u.deleted_at IS NULL AND u.status='ACTIVE' AND EXISTS (SELECT 1 FROM p0_user_identities ui WHERE ui.user_id=u.id) AND (u.id=? OR EXISTS (SELECT 1 FROM project_members m WHERE m.project_id=? AND m.user_id=u.id))",Long.class,requested,project.managerId(),project.id());
        if(eligible!=1)throw invalid("指派责任人必须是本项目已启用且已绑定身份的成员");
        return requested;
    }
    private Map<String,Object> summary(Row row,IdentityStore.User actor){
        Map<String,Object> result=new LinkedHashMap<>();result.put("id",row.id());result.put("projectId",row.projectId());result.put("title",row.title());result.put("area",row.area());result.put("requirement",row.requirement());result.put("dueDate",row.dueDate());result.put("status",row.status());result.put("responsibleId",row.responsibleId());result.put("initiatorId",row.initiatorId());result.put("version",row.version());result.put("createdAt",row.createdAt());result.put("updatedAt",row.updatedAt());
        result.put("latestSubmissionId",row.latestSubmissionId());result.put("beforePhotoCount",row.beforeIds().size());result.put("afterPhotoCount",jdbc.queryForObject("SELECT COALESCE(SUM(JSON_LENGTH(after_file_ids)),0) FROM rectification_submissions WHERE rectification_id=?",Long.class,row.id()));
        result.put("capabilities",Map.of("canSubmit",(management(actor)||row.responsibleId().equals(actor.id()))&&Set.of("PENDING","REWORK").contains(row.status()),"canReview",management(actor)&&"REVIEW".equals(row.status())));return result;
    }
    private Map<String,Object> detail(AuthService.AuthContext context,Row row,IdentityStore.User actor){
        Map<String,Object> result=summary(row,actor);result.put("beforeFiles",files.describe(context,row.beforeIds()));
        result.put("submissions",jdbc.query("SELECT * FROM rectification_submissions WHERE rectification_id=? ORDER BY attempt_number",(rs,n)->Map.<String,Object>of("id",rs.getString("id"),"attemptNumber",rs.getInt("attempt_number"),"submittedBy",rs.getString("submitted_by"),"createdAt",rs.getTimestamp("created_at").toInstant().toString(),"afterFiles",files.describe(context,fileIds(rs.getString("after_file_ids")))),row.id()));
        result.put("reviews",jdbc.query("SELECT * FROM rectification_reviews WHERE rectification_id=? ORDER BY created_at,id",(rs,n)->{Map<String,Object> v=new LinkedHashMap<>();v.put("id",rs.getString("id"));v.put("submissionId",rs.getString("submission_id"));v.put("reviewerId",rs.getString("reviewer_id"));v.put("decision",rs.getString("decision"));v.put("note",rs.getString("note"));v.put("createdAt",rs.getTimestamp("created_at").toInstant().toString());return v;},row.id()));return result;
    }
    private static String dueDate(String value){if(value==null||value.isBlank())return null;try{LocalDate date=LocalDate.parse(value);if(date.getYear()<1000||date.getYear()>9999)throw invalid("整改期限超出范围");return date.toString();}catch(DateTimeParseException exception){throw invalid("整改期限格式无效");}}
}
