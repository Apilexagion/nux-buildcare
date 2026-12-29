package cn.meijia.buildcare;

import com.google.gson.JsonParser;

import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.JsonObject;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({P0IntegrationIT.GatewayConfiguration.class,RectificationTestSupport.FilesConfiguration.class})
class RectificationIntegrationIT extends RectificationTestSupport {
    @Test void sevenRolesHaveExactReadCreateAndCrossProjectGates()throws Exception{
        Fixture manager=seed("PROJECT_MANAGER");String project=project(manager);Actor admin=login(seed("ADMIN"));
        assertEquals(401,send(browser(),"GET","/projects/"+project+"/rectifications",null,null).statusCode());
        assertEquals(403,send(login(seed("CUSTOMER",null)),"GET","/projects/"+project+"/rectifications",null).statusCode());
        for(String role:List.of("SUPER_ADMIN","ADMIN","PROJECT_MANAGER","DESIGNER","WORKER","CUSTOMER","AFTERSALES_REVIEWER")){
            Fixture f="PROJECT_MANAGER".equals(role)?manager:seed(role);Actor actor=login(f);if(Set.of("DESIGNER","WORKER","CUSTOMER").contains(role))member(project,f);
            int expected="AFTERSALES_REVIEWER".equals(role)?403:200;assertEquals(expected,send(actor,"GET","/projects/"+project+"/rectifications",null).statusCode(),role);
            assertEquals("AFTERSALES_REVIEWER".equals(role)?403:201,send(actor,"POST","/projects/"+project+"/rectifications",createInput(actor,project)).statusCode(),role);
        }
        JsonObject record=create(admin,project);Actor outsider=login(seed("CUSTOMER"));assertEquals(403,send(outsider,"GET","/rectifications/"+id(record),null).statusCode());assertEquals(403,send(outsider,"POST","/projects/"+project+"/rectifications",createInput(outsider,project)).statusCode());
        assertEquals(403,send(admin.client(),"POST","/projects/"+project+"/rectifications",createInput(admin,project),null).statusCode());
    }
    @Test void fourStatesKeepEveryEvidenceAndReviewAndNoReceivingStep()throws Exception{
        Fixture manager=seed("PROJECT_MANAGER");String project=project(manager);Actor pm=login(manager),admin=login(seed("ADMIN"));JsonObject created=create(pm,project);String id=id(created);assertEquals("PENDING",created.get("status").getAsString());assertFalse(created.has("dueDate"));
        JsonObject submitted=json(send(pm,"POST","/rectifications/"+id+"/submissions",submission(pm,project,1)));assertEquals("REVIEW",submitted.get("status").getAsString());assertEquals(2,submitted.get("version").getAsInt());
        JsonObject rejected=json(send(admin,"POST","/rectifications/"+id+"/reviews",review(submitted,"REJECT","仍有裂缝")));assertEquals("REWORK",rejected.get("status").getAsString());
        JsonObject next=json(send(pm,"POST","/rectifications/"+id+"/submissions",submission(pm,project,3)));JsonObject approved=json(send(admin,"POST","/rectifications/"+id+"/reviews",review(next,"APPROVE",null)));assertEquals("CLOSED",approved.get("status").getAsString());assertEquals(2,approved.getAsJsonArray("submissions").size());assertEquals(2,approved.getAsJsonArray("reviews").size());assertEquals(2,approved.getAsJsonArray("submissions").get(1).getAsJsonObject().get("attemptNumber").getAsInt());assertEquals(1,approved.getAsJsonArray("beforeFiles").size());
        code(409,"RECTIFICATION_STATE_CONFLICT",send(pm,"POST","/rectifications/"+id+"/submissions",submission(pm,project,5)));
        assertEquals(5,count("business_events","resource_id",id));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM work_todos WHERE resource_id=? AND status='PENDING'",Integer.class,id));
    }
    @Test void onlyCurrentManagerAndManagementSubmitAndOnlyManagementReview()throws Exception{
        Fixture manager=seed("PROJECT_MANAGER");String project=project(manager);Actor pm=login(manager),admin=login(seed("ADMIN"));JsonObject created=create(admin,project);String id=id(created);
        for(String role:List.of("DESIGNER","WORKER","CUSTOMER")){Fixture member=seed(role);member(project,member);Actor actor=login(member);assertEquals(403,send(actor,"POST","/rectifications/"+id+"/submissions",submission(actor,project,1)).statusCode());}
        JsonObject pending=json(send(pm,"POST","/rectifications/"+id+"/submissions",submission(pm,project,1)));assertEquals(403,send(pm,"POST","/rectifications/"+id+"/reviews",review(pending,"APPROVE",null)).statusCode());assertEquals(403,send(pm,"GET","/rectification-review-center",null).statusCode());assertEquals(1,json(send(admin,"GET","/rectification-review-center",null)).get("total").getAsInt());
    }
    @Test void selfSubmitAndReviewIsAllowedForManagementAndRepeatActionUsesExpectedVersion()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER"));String id=id(create(admin,project));JsonObject submitted=json(send(admin,"POST","/rectifications/"+id+"/submissions",submission(admin,project,1)));Map<String,Object> input=review(submitted,"APPROVE",null);assertEquals(200,send(admin,"POST","/rectifications/"+id+"/reviews",input).statusCode());input.put("idempotencyKey",key());code(409,"VERSION_CONFLICT",send(admin,"POST","/rectifications/"+id+"/reviews",input));assertEquals(1,count("rectification_reviews","rectification_id",id));
    }
    @Test void latestSubmissionAndReasonAndFilesAreMandatory()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER"));String id=id(create(admin,project));Map<String,Object> missing=new HashMap<>(submission(admin,project,1));missing.put("afterFileIds",List.of());assertEquals(400,send(admin,"POST","/rectifications/"+id+"/submissions",missing).statusCode());JsonObject submitted=json(send(admin,"POST","/rectifications/"+id+"/submissions",submission(admin,project,1)));
        assertEquals(400,send(admin,"POST","/rectifications/"+id+"/reviews",review(submitted,"REJECT"," ")).statusCode());Map<String,Object> wrong=review(submitted,"APPROVE",null);wrong.put("submissionId",UUID.randomUUID().toString());code(409,"RECTIFICATION_REVIEW_CONFLICT",send(admin,"POST","/rectifications/"+id+"/reviews",wrong));JsonObject rejected=json(send(admin,"POST","/rectifications/"+id+"/reviews",review(submitted,"REJECT","补图")));JsonObject next=json(send(admin,"POST","/rectifications/"+id+"/submissions",submission(admin,project,rejected.get("version").getAsLong())));Map<String,Object> stale=review(next,"APPROVE",null);stale.put("submissionId",submitted.get("latestSubmissionId").getAsString());code(409,"RECTIFICATION_REVIEW_CONFLICT",send(admin,"POST","/rectifications/"+id+"/reviews",stale));
    }
    @Test void idempotencyRetriesAreAtomicAndDifferentContentCannotReuseKey()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER"));Map<String,Object> input=createInput(admin,project);JsonObject first=json(send(admin,"POST","/projects/"+project+"/rectifications",input));assertEquals(id(first),id(json(send(admin,"POST","/projects/"+project+"/rectifications",input))));assertEquals(1,count("rectifications","project_id",project));assertEquals(1,count("business_events","resource_id",id(first)));
        input.put("title","不同内容");code(409,"IDEMPOTENCY_KEY_REUSED",send(admin,"POST","/projects/"+project+"/rectifications",input));Map<String,Object> submit=submission(admin,project,1);assertEquals(200,send(admin,"POST","/rectifications/"+id(first)+"/submissions",submit).statusCode());assertEquals(200,send(admin,"POST","/rectifications/"+id(first)+"/submissions",submit).statusCode());assertEquals(1,count("rectification_submissions","rectification_id",id(first)));
    }
    @Test void competingSubmissionsAndReviewsEachCommitOnlyOnce()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER"));String id=id(create(admin,project));ExecutorService pool=Executors.newFixedThreadPool(2);try{
            List<Callable<Integer>> submits=List.of(()->send(admin,"POST","/rectifications/"+id+"/submissions",submission(admin,project,1)).statusCode(),()->send(admin,"POST","/rectifications/"+id+"/submissions",submission(admin,project,1)).statusCode());List<Integer> statuses=new ArrayList<>();for(Future<Integer> result:pool.invokeAll(submits))statuses.add(result.get());Collections.sort(statuses);assertEquals(List.of(200,409),statuses);
            JsonObject pending=json(send(admin,"GET","/rectifications/"+id,null));List<Callable<Integer>> reviews=List.of(()->send(admin,"POST","/rectifications/"+id+"/reviews",review(pending,"APPROVE",null)).statusCode(),()->send(admin,"POST","/rectifications/"+id+"/reviews",review(pending,"REJECT","重做")).statusCode());statuses.clear();for(Future<Integer> result:pool.invokeAll(reviews))statuses.add(result.get());Collections.sort(statuses);assertEquals(List.of(200,409),statuses);assertEquals(1,count("rectification_reviews","rectification_id",id));
        }finally{pool.shutdownNow();}
    }
    @Test void nonDurableWrongOwnerAndStorageFailureRollBackWholeBusinessCommand()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER"));Map<String,Object> input=createInput(admin,project);input.put("beforeFileIds",List.of(testFiles.add(admin.id(),project,"RECTIFICATION_BEFORE",false)));code(409,"FILE_NOT_DURABLE",send(admin,"POST","/projects/"+project+"/rectifications",input));
        input=createInput(admin,project);input.put("beforeFileIds",List.of(testFiles.add(UUID.randomUUID().toString(),project,"RECTIFICATION_BEFORE",true)));assertEquals(403,send(admin,"POST","/projects/"+project+"/rectifications",input).statusCode());testFiles.failAssociation=true;code(503,"FILE_STORAGE_UNAVAILABLE",send(admin,"POST","/projects/"+project+"/rectifications",createInput(admin,project)));assertEquals(0,count("rectifications","project_id",project));assertEquals(0,count("business_events","project_id",project));assertEquals(0,count("business_audit_events","project_id",project));assertEquals(0,count("business_command_keys","actor_id",admin.id()));
    }
    @Test void invalidFieldsAndPaginationDoNotCreateDataAndSearchIsLiteral()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER"));for(var bad:Map.<String,Object>of("title","x".repeat(81),"area"," ","requirement","x".repeat(501),"dueDate","2026-02-30","idempotencyKey","short").entrySet()){Map<String,Object> input=createInput(admin,project);input.put(bad.getKey(),bad.getValue());assertEquals(400,send(admin,"POST","/projects/"+project+"/rectifications",input).statusCode(),bad.getKey());}assertEquals(0,count("rectifications","project_id",project));create(admin,project);assertEquals(0,json(send(admin,"GET","/projects/"+project+"/rectifications?q=%25_%27",null)).get("total").getAsInt());for(String query:List.of("page=0","pageSize=101","filter=unknown"))assertEquals(400,send(admin,"GET","/projects/"+project+"/rectifications?"+query,null).statusCode());
    }
    @Test void statisticsIncludeReviewInOpenAndExcludeSoftDeletedRecords()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER"));JsonObject pending=create(admin,project),review=create(admin,project),closed=create(admin,project),deleted=create(admin,project);send(admin,"POST","/rectifications/"+id(review)+"/submissions",submission(admin,project,1));JsonObject submitted=json(send(admin,"POST","/rectifications/"+id(closed)+"/submissions",submission(admin,project,1)));send(admin,"POST","/rectifications/"+id(closed)+"/reviews",review(submitted,"APPROVE",null));jdbc.update("UPDATE rectifications SET deleted_at=NOW() WHERE id=?",id(deleted));JsonObject stats=json(send(admin,"GET","/projects/"+project+"/statistics",null));JsonObject rect=stats.getAsJsonObject("rectifications");assertEquals(3,rect.get("total").getAsInt());assertEquals(2,rect.get("open").getAsInt());assertEquals(1,rect.get("review").getAsInt());assertEquals(1,rect.get("closed").getAsInt());assertTrue(stats.getAsJsonObject("aftersales").get("available").getAsBoolean());assertEquals(0,stats.getAsJsonObject("aftersales").get("total").getAsInt());assertEquals(2,json(send(admin,"GET","/projects/"+project+"/rectifications?filter=open",null)).get("total").getAsInt());assertEquals(404,send(admin,"GET","/rectifications/"+id(deleted),null).statusCode());
    }
    @Test void transferMovesEveryUnclosedResponsibilityAndTodosAndPreservesHistory()throws Exception{
        Fixture original=seed("PROJECT_MANAGER"),next=seed("PROJECT_MANAGER");Actor admin=login(seed("ADMIN")),pm=login(original);String project=project(original);String pending=id(create(pm,project)),review=id(create(pm,project)),closed=id(create(pm,project));send(pm,"POST","/rectifications/"+review+"/submissions",submission(pm,project,1));JsonObject submitted=json(send(pm,"POST","/rectifications/"+closed+"/submissions",submission(pm,project,1)));send(admin,"POST","/rectifications/"+closed+"/reviews",review(submitted,"APPROVE",null));assertEquals(200,send(admin,"POST","/projects/"+project+"/transfer",Map.of("managerId",next.id(),"reason","工程交接","expectedVersion",1)).statusCode());
        for(String id:List.of(pending,review))assertEquals(next.id(),jdbc.queryForObject("SELECT responsible_id FROM rectifications WHERE id=?",String.class,id));assertEquals(original.id(),jdbc.queryForObject("SELECT responsible_id FROM rectifications WHERE id=?",String.class,closed));assertEquals(original.id(),jdbc.queryForObject("SELECT initiator_id FROM rectifications WHERE id=?",String.class,pending));assertEquals(original.id(),jdbc.queryForObject("SELECT submitted_by FROM rectification_submissions WHERE rectification_id=?",String.class,review));assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM work_todos WHERE project_id=? AND assignee_user_id=? AND status='PENDING'",Integer.class,project,original.id()));assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM work_todos WHERE resource_id=? AND assignee_user_id=? AND status='PENDING'",Integer.class,pending,next.id()));assertEquals(403,send(pm,"GET","/rectifications/"+pending,null).statusCode());assertEquals(200,send(login(next),"GET","/rectifications/"+review,null).statusCode());String snapshot=jdbc.queryForObject("SELECT after_snapshot FROM project_audit_events WHERE project_id=? AND action='PROJECT_MANAGER_TRANSFERRED' ORDER BY id DESC LIMIT 1",String.class,project);assertTrue(snapshot.contains(pending));assertTrue(snapshot.contains(review));JsonObject manifest=JsonParser.parseString(snapshot).getAsJsonObject();assertTrue(manifest.get("businessItemsIntegrated").getAsBoolean());assertEquals(0,manifest.getAsJsonArray("pendingModules").size());assertEquals(0,manifest.getAsJsonArray("aftersaleIds").size());assertEquals(0,manifest.get("aftersaleCount").getAsInt());
    }
    @Test void permissionVersionDisableAndBindingRevocationRejectExistingSessions()throws Exception{
        for(String change:List.of("role","disabled","unbound")){Fixture manager=seed("PROJECT_MANAGER");Actor pm=login(manager);String project=project(manager);String id=id(create(pm,project));switch(change){case "role"->jdbc.update("UPDATE p0_users SET role='WORKER' WHERE id=?",manager.id());case "disabled"->jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?",manager.id());case "unbound"->jdbc.update("DELETE FROM p0_user_identities WHERE user_id=?",manager.id());}assertEquals(401,send(pm,"POST","/rectifications/"+id+"/submissions",submission(pm,project,1)).statusCode());assertEquals(0,count("rectification_submissions","rectification_id",id));}
    }
    @Test void promotedManagerCannotUseFormerDesignerMembershipOutsideManagedProjects()throws Exception{
        Fixture original=seed("PROJECT_MANAGER"),promoted=seed("DESIGNER");String former=project(original);member(former,promoted);Actor designer=login(promoted);assertEquals(200,send(designer,"GET","/projects/"+former,null).statusCode());
        jdbc.update("UPDATE p0_users SET role='PROJECT_MANAGER' WHERE id=?",promoted.id());String managed=project(promoted);Actor manager=login(new Fixture(promoted.id(),"PROJECT_MANAGER",promoted.provider(),promoted.external()));
        JsonObject directory=json(send(manager,"GET","/projects",null));assertEquals(1,directory.get("total").getAsInt());assertEquals(managed,id(directory.getAsJsonArray("items").get(0).getAsJsonObject()));
        for(String path:List.of("/projects/"+former,"/projects/"+former+"/statistics","/projects/"+former+"/rectifications","/projects/"+former+"/hidden-records"))assertEquals(403,send(manager,"GET",path,null).statusCode(),path);
        assertEquals(200,send(manager,"GET","/projects/"+managed,null).statusCode());assertEquals(201,send(manager,"POST","/projects/"+managed+"/rectifications",createInput(manager,managed)).statusCode());
    }
    @Test void historicalSubmissionsReviewsCommandsAndAuditsCannotBeEditedOrDeleted()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER")),id=id(create(admin,project));JsonObject submitted=json(send(admin,"POST","/rectifications/"+id+"/submissions",submission(admin,project,1)));send(admin,"POST","/rectifications/"+id+"/reviews",review(submitted,"APPROVE",null));for(String table:List.of("rectification_submissions","rectification_reviews","business_command_keys","business_audit_events")){String column="business_command_keys".equals(table)?"actor_id":"project_id",value="business_command_keys".equals(table)?admin.id():project;assertThrows(DataAccessException.class,()->jdbc.update("DELETE FROM "+table+" WHERE "+column+"=?",value),table);assertThrows(DataAccessException.class,()->jdbc.update("UPDATE "+table+" SET "+column+"=? WHERE "+column+"=?",value,value),table);}
    }
    @Test void assignedResponsibleMemberSubmitsAndManagerDoesNotOverrideResponsibility()throws Exception{
        Fixture manager=seed("PROJECT_MANAGER");String project=project(manager);Fixture worker=seed("WORKER");member(project,worker);
        Actor pm=login(manager),wa=login(worker),admin=login(seed("ADMIN"));
        Map<String,Object> input=createInput(pm,project);input.put("responsibleId",worker.id());
        var response=send(pm,"POST","/projects/"+project+"/rectifications",input);assertEquals(201,response.statusCode());
        JsonObject created=json(response);String id=id(created);
        assertEquals(worker.id(),created.get("responsibleId").getAsString());
        assertFalse(created.getAsJsonObject("capabilities").get("canSubmit").getAsBoolean());
        JsonObject workerView=json(send(wa,"GET","/rectifications/"+id,null));assertTrue(workerView.getAsJsonObject("capabilities").get("canSubmit").getAsBoolean());
        assertEquals(403,send(pm,"POST","/rectifications/"+id+"/submissions",submission(pm,project,1)).statusCode());
        JsonObject submitted=json(send(wa,"POST","/rectifications/"+id+"/submissions",submission(wa,project,1)));assertEquals("REVIEW",submitted.get("status").getAsString());assertEquals(worker.id(),submitted.get("responsibleId").getAsString());
        JsonObject rejected=json(send(admin,"POST","/rectifications/"+id+"/reviews",review(submitted,"REJECT","返工")));assertEquals("REWORK",rejected.get("status").getAsString());assertEquals(worker.id(),rejected.get("responsibleId").getAsString());
        JsonObject resubmitted=json(send(wa,"POST","/rectifications/"+id+"/submissions",submission(wa,project,rejected.get("version").getAsLong())));
        JsonObject approved=json(send(admin,"POST","/rectifications/"+id+"/reviews",review(resubmitted,"APPROVE",null)));assertEquals("CLOSED",approved.get("status").getAsString());assertEquals(worker.id(),approved.get("responsibleId").getAsString());
    }
    @Test void responsibleAssignmentRejectsNonMemberUnboundDisabledAndMalformed()throws Exception{
        Fixture manager=seed("PROJECT_MANAGER");String project=project(manager);Actor pm=login(manager);
        Fixture outsider=seed("WORKER"),unbound=seed("WORKER",null),disabled=seed("WORKER");member(project,unbound);member(project,disabled);
        jdbc.update("UPDATE p0_users SET status='DISABLED' WHERE id=?",disabled.id());
        for(Fixture invalid:List.of(outsider,unbound,disabled)){Map<String,Object> input=createInput(pm,project);input.put("responsibleId",invalid.id());assertEquals(400,send(pm,"POST","/projects/"+project+"/rectifications",input).statusCode(),invalid.role());}
        Map<String,Object> malformed=createInput(pm,project);malformed.put("responsibleId","not-a-uuid");assertEquals(400,send(pm,"POST","/projects/"+project+"/rectifications",malformed).statusCode());
        assertEquals(manager.id(),create(pm,project).get("responsibleId").getAsString());
    }
    @Test void managerTransferPreservesIndividuallyAssignedResponsibility()throws Exception{
        Fixture original=seed("PROJECT_MANAGER"),next=seed("PROJECT_MANAGER");Actor admin=login(seed("ADMIN")),pm=login(original);
        String project=project(original);Fixture worker=seed("WORKER");member(project,worker);
        Map<String,Object> input=createInput(pm,project);input.put("responsibleId",worker.id());
        String assigned=id(json(send(pm,"POST","/projects/"+project+"/rectifications",input))),defaulted=id(create(pm,project));
        assertEquals(200,send(admin,"POST","/projects/"+project+"/transfer",Map.of("managerId",next.id(),"reason","工程交接","expectedVersion",1)).statusCode());
        assertEquals(worker.id(),jdbc.queryForObject("SELECT responsible_id FROM rectifications WHERE id=?",String.class,assigned));
        assertEquals(next.id(),jdbc.queryForObject("SELECT responsible_id FROM rectifications WHERE id=?",String.class,defaulted));
    }
}
