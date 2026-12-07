package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.JsonObject;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({P0IntegrationIT.GatewayConfiguration.class,RectificationTestSupport.FilesConfiguration.class})
class HiddenRecordIntegrationIT extends RectificationTestSupport {
    Map<String,Object> hidden(Actor actor,String project){return new HashMap<>(Map.of("description","封板前隐蔽管线","fileIds",List.of(file(actor,project,"HIDDEN")),"idempotencyKey",key()));}
    JsonObject upload(Actor actor,String project)throws Exception{var response=send(actor,"POST","/projects/"+project+"/hidden-records",hidden(actor,project));assertEquals(201,response.statusCode(),"隐蔽创建失败，响应不打印");return json(response).getAsJsonArray("items").get(0).getAsJsonObject();}
    @Test void exactUploadAndReadMatrixIncludesWorkerButNeverReviewer()throws Exception{
        Fixture manager=seed("PROJECT_MANAGER");String project=project(manager);assertEquals(401,send(browser(),"GET","/projects/"+project+"/hidden-records",null,null).statusCode());
        for(String role:List.of("SUPER_ADMIN","ADMIN","PROJECT_MANAGER","DESIGNER","WORKER","CUSTOMER","AFTERSALES_REVIEWER")){
            Fixture f="PROJECT_MANAGER".equals(role)?manager:seed(role);if(Set.of("DESIGNER","WORKER","CUSTOMER").contains(role))member(project,f);Actor actor=login(f);
            assertEquals("AFTERSALES_REVIEWER".equals(role)?403:200,send(actor,"GET","/projects/"+project+"/hidden-records",null).statusCode(),role);
            assertEquals(Set.of("SUPER_ADMIN","ADMIN","PROJECT_MANAGER","WORKER").contains(role)?201:403,send(actor,"POST","/projects/"+project+"/hidden-records",hidden(actor,project)).statusCode(),role);
        }
        Actor outsider=login(seed("WORKER"));assertEquals(403,send(outsider,"POST","/projects/"+project+"/hidden-records",hidden(outsider,project)).statusCode());
    }
    @Test void workersCannotEditEvenOwnDescriptionAndManagerOnlyEditsOwnUploads()throws Exception{
        Fixture manager=seed("PROJECT_MANAGER"),worker=seed("WORKER");String project=project(manager);member(project,worker);Actor pm=login(manager),work=login(worker),admin=login(seed("ADMIN"));JsonObject workerRecord=upload(work,project),own=upload(pm,project);
        assertFalse(workerRecord.getAsJsonObject("capabilities").get("canEdit").getAsBoolean());assertEquals(403,send(work,"PATCH","/hidden-records/"+id(workerRecord),Map.of("description","工人试改","expectedVersion",1)).statusCode());assertEquals(403,send(pm,"PATCH","/hidden-records/"+id(workerRecord),Map.of("description","经理试改别人","expectedVersion",1)).statusCode());
        assertEquals(200,send(pm,"PATCH","/hidden-records/"+id(own),Map.of("description","经理改本人","expectedVersion",1)).statusCode());assertEquals(200,send(admin,"PATCH","/hidden-records/"+id(workerRecord),Map.of("description","管理校正","expectedVersion",1)).statusCode());
    }
    @Test void areaDescriptionAndEveryVersionArePreservedAndStaleWritesReject()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER"));JsonObject created=upload(admin,project);String id=id(created);assertEquals(1,created.getAsJsonArray("versions").size());assertEquals(1,created.get("version").getAsInt());
        JsonObject changed=json(send(admin,"PATCH","/hidden-records/"+id,Map.of("area","二楼","description","补充说明","expectedVersion",1)));assertEquals(2,changed.get("version").getAsInt());assertEquals(2,changed.getAsJsonArray("versions").size());assertEquals("封板前隐蔽管线",changed.getAsJsonArray("versions").get(0).getAsJsonObject().get("description").getAsString());assertEquals("补充说明",changed.getAsJsonArray("versions").get(1).getAsJsonObject().get("description").getAsString());
        code(409,"VERSION_CONFLICT",send(admin,"PATCH","/hidden-records/"+id,Map.of("description","覆盖尝试","expectedVersion",1)));assertThrows(DataAccessException.class,()->jdbc.update("DELETE FROM hidden_record_versions WHERE hidden_record_id=?",id));assertThrows(DataAccessException.class,()->jdbc.update("UPDATE hidden_record_versions SET description='篡改' WHERE hidden_record_id=?",id));
        assertEquals(403,send(admin.client(),"PATCH","/hidden-records/"+id,Map.of("description","无CSRF","expectedVersion",2),null).statusCode());
    }
    @Test void batchUploadCountsPhotosAndIdempotencyNeverDuplicatesRows()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER"));Map<String,Object> input=hidden(admin,project);input.put("fileIds",List.of(file(admin,project,"HIDDEN"),file(admin,project,"HIDDEN"),file(admin,project,"HIDDEN")));input.put("capturedAt","2026-12-06T10:20:30Z");JsonObject first=json(send(admin,"POST","/projects/"+project+"/hidden-records",input));assertEquals(3,first.getAsJsonArray("items").size());assertEquals(first,json(send(admin,"POST","/projects/"+project+"/hidden-records",input)));assertEquals(3,count("hidden_records","project_id",project));assertEquals(3,json(send(admin,"GET","/projects/"+project+"/statistics",null)).getAsJsonObject("hidden").get("photos").getAsInt());assertEquals(2,json(send(admin,"GET","/projects/"+project+"/hidden-records?pageSize=2",null)).getAsJsonArray("items").size());assertEquals(3,json(send(admin,"GET","/projects/"+project+"/hidden-records?pageSize=2",null)).get("total").getAsInt());
    }
    @Test void oneUnsafePhotoRollsBackEntireBatchAndNoEventsOrVersionsRemain()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER"));Map<String,Object> input=hidden(admin,project);input.put("fileIds",List.of(file(admin,project,"HIDDEN"),testFiles.add(admin.id(),project,"HIDDEN",false)));code(409,"FILE_NOT_DURABLE",send(admin,"POST","/projects/"+project+"/hidden-records",input));for(String table:List.of("hidden_records","hidden_record_versions","business_events","business_audit_events"))assertEquals(0,count(table,"project_id",project),table);assertEquals(0,count("business_command_keys","actor_id",admin.id()));
    }
    @Test void descriptionLimitsDuplicatePhotosAndCapturedAtAreValidated()throws Exception{
        Actor admin=login(seed("ADMIN"));String project=project(seed("PROJECT_MANAGER"));for(var bad:Map.<String,Object>of("description"," ","area","x".repeat(101),"capturedAt","yesterday").entrySet()){Map<String,Object> input=hidden(admin,project);input.put(bad.getKey(),bad.getValue());assertEquals(400,send(admin,"POST","/projects/"+project+"/hidden-records",input).statusCode());}
        String file=file(admin,project,"HIDDEN");Map<String,Object> input=hidden(admin,project);input.put("fileIds",List.of(file,file));assertEquals(400,send(admin,"POST","/projects/"+project+"/hidden-records",input).statusCode());assertEquals(400,send(admin,"GET","/projects/"+project+"/hidden-records?page=0",null).statusCode());assertEquals(0,count("hidden_records","project_id",project));
    }
    @Test void managerTransferRevokesOldManagerEditAndKeepsOriginalUploaderAndHistory()throws Exception{
        Fixture original=seed("PROJECT_MANAGER"),next=seed("PROJECT_MANAGER");Actor admin=login(seed("ADMIN")),pm=login(original);String project=project(original);JsonObject created=upload(pm,project);String id=id(created);assertEquals(200,send(admin,"POST","/projects/"+project+"/transfer",Map.of("managerId",next.id(),"reason","隐蔽交接","expectedVersion",1)).statusCode());assertEquals(403,send(pm,"PATCH","/hidden-records/"+id,Map.of("description","旧经理试改","expectedVersion",1)).statusCode());Actor fresh=login(next);JsonObject view=json(send(fresh,"GET","/hidden-records/"+id,null));assertFalse(view.getAsJsonObject("capabilities").get("canEdit").getAsBoolean());assertEquals(original.id(),view.get("uploaderId").getAsString());assertEquals(1,view.getAsJsonArray("versions").size());assertEquals(403,send(fresh,"PATCH","/hidden-records/"+id,Map.of("description","新经理试改旧记录","expectedVersion",1)).statusCode());
    }
    @Test void softDeletedRecordsDoNotAppearOrInflateStatisticsAndScopeNeverLeaks()throws Exception{
        Fixture manager=seed("PROJECT_MANAGER");String project=project(manager);Actor admin=login(seed("ADMIN"));JsonObject created=upload(admin,project);String id=id(created);assertEquals(403,send(login(seed("CUSTOMER")),"GET","/hidden-records/"+id,null).statusCode());assertEquals(0,json(send(admin,"GET","/projects/"+project+"/hidden-records?q=%25_%27",null)).get("total").getAsInt());jdbc.update("UPDATE hidden_records SET deleted_at=NOW() WHERE id=?",id);assertEquals(404,send(admin,"GET","/hidden-records/"+id,null).statusCode());assertEquals(0,json(send(admin,"GET","/projects/"+project+"/statistics",null)).getAsJsonObject("hidden").get("photos").getAsInt());
    }
}
