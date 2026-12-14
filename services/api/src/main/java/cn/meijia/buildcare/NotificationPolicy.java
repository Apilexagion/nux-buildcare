package cn.meijia.buildcare;

import java.time.Clock;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 必须在独立发送事务持有personnel_security_lock后调用。没有实时授权即拒发。 */
@Component
final class NotificationPolicy {
    record Decision(NotificationGateway.Delivery delivery,String code) {
        static Decision deny(String code){return new Decision(null,code);}
        static Decision allow(String user,String summary,String path){return new Decision(new NotificationGateway.Delivery(user,summary,path),null);}
        boolean allowed(){return delivery!=null;}
    }
    private final JdbcTemplate jdbc;private final NotificationSettings settings;private final Clock clock;
    NotificationPolicy(JdbcTemplate jdbc,NotificationSettings settings,Clock clock){this.jdbc=jdbc;this.settings=settings;this.clock=clock;}
    Decision authorize(NotificationDispatcher.Claim claim) {
        if(claim.permissionVersion()==null||claim.identityId()==null||claim.identityHash()==null)return Decision.deny("MISSING_RECIPIENT_SNAPSHOT");
        List<Map<String,Object>> users=jdbc.queryForList("SELECT u.id,u.role,u.status,u.permission_version,u.deleted_at,i.external_id,SHA2(CONCAT(i.tenant_key,CHAR(31),i.external_id),256) identity_hash FROM p0_users u JOIN p0_user_identities i ON i.user_id=u.id WHERE u.id=? AND i.id=? AND i.provider='wecom' AND i.tenant_key=? FOR UPDATE",claim.userId(),claim.identityId(),settings.corpId());
        if(users.size()!=1)return Decision.deny("RECIPIENT_IDENTITY_CHANGED");
        Map<String,Object> user=users.get(0);
        if(!"ACTIVE".equals(user.get("status"))||user.get("deleted_at")!=null||number(user,"permission_version")!=claim.permissionVersion()
                ||!claim.identityHash().equals(user.get("identity_hash")))return Decision.deny("RECIPIENT_PERMISSION_CHANGED");
        String role=text(user,"role"),external=text(user,"external_id");
        if("DAILY".equals(claim.kind()))return daily(claim,role,external);
        List<Map<String,Object>> events=jdbc.queryForList("SELECT * FROM business_events WHERE id=?",claim.eventId());
        if(events.size()!=1)return Decision.deny("EVENT_NOT_FOUND");
        Map<String,Object> event=events.get(0);String projectId=text(event,"project_id"),type=text(event,"resource_type"),resource=text(event,"resource_id"),eventType=text(event,"event_type");
        List<Map<String,Object>> projects=jdbc.queryForList("SELECT id,manager_id,version FROM projects WHERE id=? AND deleted_at IS NULL FOR UPDATE",projectId);
        if(projects.size()!=1)return Decision.deny("PARENT_PROJECT_NOT_LIVE");
        Map<String,Object> project=projects.get(0);boolean manager=PersonnelRole.isProjectManager(role)&&claim.userId().equals(project.get("manager_id"));
        if("PROJECT".equals(type)) {
            if(!"MANAGER_TRANSFERRED".equals(eventType)||!projectId.equals(resource)||!manager||!sameVersion(claim,project))return Decision.deny("MANAGER_RELATION_CHANGED");
            return Decision.allow(external,"您有新的项目交接事项，请登录查看。","/projects/"+projectId);
        }
        String table=switch(type){case "RECTIFICATION"->"rectifications";case "AFTERSALE"->"aftersales";case "HIDDEN"->"hidden_records";default->null;};
        if(table==null)return Decision.deny("RESOURCE_TYPE_UNSUPPORTED");
        List<Map<String,Object>> resources=jdbc.queryForList("SELECT * FROM "+table+" WHERE id=? AND project_id=? AND deleted_at IS NULL FOR UPDATE",resource,projectId);
        if(resources.size()!=1)return Decision.deny("RESOURCE_NOT_LIVE");
        Map<String,Object> record=resources.get(0);
        if("HIDDEN".equals(type)) {
            if(!"CREATED".equals(eventType)||!manager||!sameVersion(claim,record))return Decision.deny("HIDDEN_RELATION_CHANGED");
            return Decision.allow(external,"项目有新的隐蔽照片记录，请登录查看。","/hidden-records/"+resource);
        }
        String status=text(record,"status"),label="AFTERSALE".equals(type)?"售后":"整改";
        String path=("AFTERSALE".equals(type)?"/aftersales/":"/rectifications/")+resource;
        if("CREATED".equals(eventType)||"REJECTED".equals(eventType)) {
            if(!Set.of("PENDING","REWORK").contains(status)||!manager||!claim.userId().equals(record.get("responsible_id"))||!sameVersion(claim,record))return Decision.deny("WORK_RELATION_CHANGED");
            return Decision.allow(external,"您有待处理的"+label+"事项，请登录查看。",path);
        }
        if("SUBMITTED".equals(eventType)) {
            String latest=text(record,"latest_submission_id");
            if(!"REVIEW".equals(status)||latest==null||!latest.equals(claim.submissionId()))return Decision.deny("REVIEW_NO_LONGER_CURRENT");
            boolean aftersale="AFTERSALE".equals(type);
            if(!("SUPER_ADMIN".equals(role)||(aftersale?"AFTERSALES_REVIEWER":"ADMIN").equals(role)))return Decision.deny("REVIEW_ROLE_CHANGED");
            String submissionTable=aftersale?"aftersale_submissions":"rectification_submissions",key=aftersale?"aftersale_id":"rectification_id";
            if(jdbc.queryForObject("SELECT COUNT(*) FROM "+submissionTable+" WHERE id=? AND "+key+"=? AND project_id=?",Integer.class,latest,resource,projectId)!=1)return Decision.deny("REAL_SUBMISSION_REQUIRED");
            return Decision.allow(external,"有"+label+"结果待您审核，请登录查看。",aftersale?"/aftersale-review-center/"+resource:path);
        }
        if("APPROVED".equals(eventType)) {
            boolean currentResponsible=manager&&claim.userId().equals(record.get("responsible_id"));
            boolean initiator=claim.userId().equals(record.get("initiator_id"))&&canView(role,claim.userId(),projectId,manager);
            if(!"CLOSED".equals(status)||!sameVersion(claim,record)||!(currentResponsible||initiator))return Decision.deny("COMPLETION_RELATION_CHANGED");
            return Decision.allow(external,label+"事项已通过审核，请登录查看。",path);
        }
        return Decision.deny("EVENT_TYPE_UNSUPPORTED");
    }
    private Decision daily(NotificationDispatcher.Claim claim,String role,String external) {
        if(!PersonnelRole.isProjectManager(role))return Decision.deny("DAILY_ROLE_CHANGED");
        List<java.sql.Date> dates=jdbc.queryForList("SELECT day_bucket FROM notification_daily_buckets WHERE id=? AND recipient_user_id=?",java.sql.Date.class,claim.eventId(),claim.userId());
        if(dates.size()!=1||!dates.get(0).toLocalDate().equals(clock.instant().atZone(NotificationSettings.zone()).toLocalDate()))return Decision.deny("DAILY_BUCKET_EXPIRED");
        long rectification=dailyCount(claim,"RECTIFICATION","rectifications"),aftersale=dailyCount(claim,"AFTERSALE","aftersales");
        if(rectification+aftersale==0)return Decision.deny("NO_CURRENT_CONSTRUCTION_WORK");
        return Decision.allow(external,"今日待整改 "+rectification+" 项，待维修 "+aftersale+" 项；请登录查看当前待办。","/todos");
    }
    private long dailyCount(NotificationDispatcher.Claim claim,String type,String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notification_daily_items d JOIN "+table+" r ON r.id=d.resource_id AND r.project_id=d.project_id JOIN projects p ON p.id=r.project_id WHERE d.bucket_id=? AND d.resource_type=? AND p.deleted_at IS NULL AND p.status<>'PAUSED' AND p.manager_id=? AND r.deleted_at IS NULL AND r.status IN ('PENDING','REWORK') AND r.responsible_id=p.manager_id",Long.class,claim.eventId(),type,claim.userId());
    }
    private boolean canView(String role,String user,String project,boolean manager) {
        if(Set.of("SUPER_ADMIN","ADMIN").contains(role)||manager)return true;
        return Set.of("DESIGNER","WORKER","CUSTOMER").contains(role)&&jdbc.queryForObject("SELECT COUNT(*) FROM project_members WHERE project_id=? AND user_id=?",Integer.class,project,user)==1;
    }
    private boolean sameVersion(NotificationDispatcher.Claim claim,Map<String,Object> row){return claim.resourceVersion()!=null&&claim.resourceVersion()==number(row,"version");}
    private static String text(Map<String,Object> row,String key){return row.get(key)==null?null:row.get(key).toString();}
    private static long number(Map<String,Object> row,String key){return ((Number)row.get(key)).longValue();}
}
