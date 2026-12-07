package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 只在测试源码中提供文件安全持久化替身；不构成真实微盘或NAS验收。 */
abstract class RectificationTestSupport {
    @Autowired JdbcTemplate jdbc; @Autowired Environment environment; @Autowired TestFiles testFiles;
    static final Gson JSON=new Gson(); String base;
    record Fixture(String id,String role,String provider,String external) {}
    record Actor(HttpClient client,String id,String csrf) {}
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry){P0IntegrationIT.database(registry);}
    @BeforeEach void reset(){assertEquals("nux_buildcare_test",jdbc.queryForObject("SELECT DATABASE()",String.class));jdbc.update("DELETE FROM project_members");jdbc.update("DELETE FROM projects");jdbc.update("DELETE FROM p0_identity_invites");jdbc.update("DELETE FROM p0_user_identities");jdbc.update("DELETE FROM p0_users");testFiles.clear();base="http://localhost:"+environment.getProperty("local.server.port")+"/api/v1";}
    @TestConfiguration(proxyBeanMethods=false) static class FilesConfiguration{@Bean @Primary TestFiles businessFileTestFixture(){return new TestFiles();}}
    static class TestFiles implements BusinessFiles {
        record FixtureFile(String owner,String project,String purpose,boolean ready){}
        final Map<String,FixtureFile> fixtures=new ConcurrentHashMap<>(); volatile boolean failAssociation;
        void clear(){fixtures.clear();failAssociation=false;}
        String add(String owner,String project,String purpose,boolean ready){String id=UUID.randomUUID().toString();fixtures.put(id,new FixtureFile(owner,project,purpose,ready));return id;}
        public List<FileView> associate(AuthService.AuthContext context,String project,String type,String resource,String purpose,List<String> ids){
            if(failAssociation)throw new ApiException(503,"FILE_STORAGE_UNAVAILABLE","测试模拟安全持久化故障");
            for(String id:ids){FixtureFile f=fixtures.get(id);if(f==null||!f.owner().equals(context.user().id())||!f.project().equals(project)||!f.purpose().equals(purpose))throw new ApiException(403,"FILE_SCOPE_FORBIDDEN","照片范围不匹配");if(!f.ready())throw new ApiException(409,"FILE_NOT_DURABLE","照片尚未安全持久化");}
            return describe(context,ids);
        }
        public List<FileView> describe(AuthService.AuthContext context,List<String> ids){return ids.stream().map(id->new FileView(id,"测试照片.jpg","image/jpeg",64,"0".repeat(64),"WEDRIVE_READY","/api/v1/files/"+id+"/original","/api/v1/files/"+id+"/thumbnail","/api/v1/files/"+id+"/preview")).toList();}
    }
    Fixture seed(String role){return seed(role,"wecom");}
    Fixture seed(String role,String provider){String id=UUID.randomUUID().toString(),external="business-fixture-"+UUID.randomUUID();jdbc.update("INSERT INTO p0_users(id,display_name,role,status,preferred_provider) VALUES (?,'业务测试人员',?,'ACTIVE',?)",id,role,provider==null?"wechat":provider);if(provider!=null)jdbc.update("INSERT INTO p0_user_identities(id,user_id,provider,tenant_key,external_id) VALUES (?,?,?,?,?)",UUID.randomUUID().toString(),id,provider,"wecom".equals(provider)?"test-corp":"test-app",external);return new Fixture(id,role,provider,external);}
    String project(Fixture manager){String id=UUID.randomUUID().toString();jdbc.update("INSERT INTO projects(id,name,manager_id) VALUES (?,'隔离业务项目',?)",id,manager.id());jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)",id,manager.id());return id;}
    void member(String project,Fixture person){jdbc.update("INSERT INTO project_members(project_id,user_id) VALUES (?,?)",project,person.id());}
    String file(Actor actor,String project,String purpose){return testFiles.add(actor.id(),project,purpose,true);}
    Map<String,Object> createInput(Actor actor,String project){return new HashMap<>(Map.of("title","顶棚开裂","area","一楼","requirement","修补并复核","beforeFileIds",List.of(file(actor,project,"RECTIFICATION_BEFORE")),"idempotencyKey",key()));}
    JsonObject create(Actor actor,String project)throws Exception{HttpResponse<String> response=send(actor,"POST","/projects/"+project+"/rectifications",createInput(actor,project));assertEquals(201,response.statusCode(),"整改创建失败，响应不打印");return json(response);}
    Map<String,Object> submission(Actor actor,String project,long version){return Map.of("afterFileIds",List.of(file(actor,project,"RECTIFICATION_AFTER")),"expectedVersion",version,"idempotencyKey",key());}
    Map<String,Object> review(JsonObject detail,String decision,String note){Map<String,Object> input=new HashMap<>();input.put("submissionId",detail.get("latestSubmissionId").getAsString());input.put("decision",decision);input.put("note",note);input.put("expectedVersion",detail.get("version").getAsLong());input.put("idempotencyKey",key());return input;}
    Actor login(Fixture fixture)throws Exception{HttpClient client=browser();String provider=fixture.provider()==null?"wechat":fixture.provider();JsonObject authorization=json(send(client,"GET","/auth/"+provider+"/authorize",null,null));String state=null;for(String parameter:URI.create(authorization.get("authorizationUrl").getAsString()).getRawQuery().split("&"))if(parameter.startsWith("state="))state=URLDecoder.decode(parameter.substring(6),StandardCharsets.UTF_8);assertNotNull(state);assertEquals(302,send(client,"GET","/auth/"+provider+"/callback?code="+fixture.external()+"&state="+state,null,null).statusCode());JsonObject me=json(send(client,"GET","/me",null,null));return new Actor(client,me.has("userId")?me.get("userId").getAsString():null,me.get("csrfToken").getAsString());}
    HttpClient browser(){return HttpClient.newBuilder().cookieHandler(new CookieManager(null,CookiePolicy.ACCEPT_ALL)).connectTimeout(Duration.ofSeconds(3)).followRedirects(HttpClient.Redirect.NEVER).build();}
    HttpResponse<String> send(Actor actor,String method,String path,Object body)throws Exception{return send(actor.client(),method,path,body,actor.csrf());}
    HttpResponse<String> send(HttpClient client,String method,String path,Object body,String csrf)throws Exception{var request=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(15));if(csrf!=null)request.header("X-CSRF-Token",csrf);if(body!=null)request.header("Content-Type","application/json");return client.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(JSON.toJson(body))).build(),HttpResponse.BodyHandlers.ofString());}
    String key(){return UUID.randomUUID().toString();} String id(JsonObject value){return value.get("id").getAsString();} JsonObject json(HttpResponse<String> value){return JsonParser.parseString(value.body()).getAsJsonObject();}
    void code(int expected,String code,HttpResponse<String> response){assertEquals(expected,response.statusCode(),"状态不符；响应不包含在断言中");assertEquals(code,json(response).get("code").getAsString());}
    long count(String table,String column,String value){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE "+column+"=?",Long.class,value);}
}
