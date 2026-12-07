package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import com.google.gson.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** Isolated real MySQL/session/HTTP measurements. OAuth and microdrive are explicit fixtures; no production/network acceptance. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({P0IntegrationIT.GatewayConfiguration.class,FileIntegrationIT.FixtureConfiguration.class})
@Timeout(180)
class ReadPerformanceIntegrationIT {
    @Autowired JdbcTemplate jdbc;@Autowired Environment env;@Autowired FileService files;@Autowired FileStore store;@Autowired FileImages images;@Autowired TransactionTemplate tx;@Autowired FileIntegrationIT.FixtureWeDrive drive;
    static final Gson JSON=new Gson();static final Path STORAGE=FileIntegrationIT.storage();FileIntegrationIT h;
    record RequestCase(FileIntegrationIT.Actor actor,String path,String group,int status,Long bytes,String sha,String expectedProject){}
    record Sample(String group,double milliseconds,int status,long bytes,boolean valid,String failure){}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){
        P0IntegrationIT.database(r);r.add("FILES_STORAGE_ROOT",()->STORAGE.toString());r.add("FILES_WORKER_ENABLED",()->"false");r.add("ARCHIVE_ENQUEUE_ENABLED",()->"false");r.add("NAS_ARCHIVE_ENABLED",()->"false");r.add("NAS_HISTORY_ENABLED",()->"false");
    }
    @BeforeEach void setup()throws Exception{
        assertEquals("nux_buildcare_test",jdbc.queryForObject("SELECT DATABASE()",String.class));h=new FileIntegrationIT();h.jdbc=jdbc;h.env=env;h.files=files;h.store=store;h.images=images;h.tx=tx;h.drive=drive;h.setup();
    }
    @Test void twentyRealSessionsReadActualProjectAndTodoApisUnderFiveHundredMsP95()throws Exception{
        List<RequestCase> list=new ArrayList<>(),detail=new ArrayList<>(),todos=new ArrayList<>();
        for(int n=0;n<20;n++){
            var actor=h.actor("PROJECT_MANAGER");String project=h.project(actor.id()),record=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO rectifications(id,project_id,title,area,requirement,responsible_id,initiator_id,before_file_ids) VALUES (?,?,'性能隔离整改','一层','只读负载夹具',?,?,JSON_ARRAY())",record,project,actor.id(),actor.id());
            jdbc.update("INSERT INTO work_todos(id,project_id,resource_type,resource_id,kind,assignee_user_id) VALUES (?,?,'RECTIFICATION',?,'WORK',?)",UUID.randomUUID().toString(),project,record,actor.id());
            list.add(new RequestCase(actor,"/projects?page=1&pageSize=20","PROJECT_LIST",200,null,null,project));detail.add(new RequestCase(actor,"/projects/"+project,"PROJECT_DETAIL",200,null,null,project));todos.add(new RequestCase(actor,"/todos?page=1&pageSize=20","TODOS",200,null,null,project));
        }
        assertEquals(20,list.stream().map(c->c.actor().id()).distinct().count());List<Sample> warmup=new ArrayList<>(),measured=new ArrayList<>();
        for(var cohort:List.of(list,detail,todos)){warmup.addAll(runCohort(cohort,2));measured.addAll(runCohort(cohort,10));}
        Map<String,Object> report=report("API_20_REAL_SESSIONS",20,warmup,measured,500.0);report.put("fixture",Map.of("projects",20,"pendingRectifications",20,"pendingTodos",20,"sessionLogin","real HTTP application sessions, OAuth upstream is explicit fixture","requestPattern","20 synchronous clients, barrier start per endpoint, 10 reads each, no think time","validation","each JSON response must include only the caller-authorized seeded project"));
        write("api-20-sessions.json",report);assertEquals(0L,invalid(warmup),"预热失败；测量文件保留，不算性能通过");assertEquals(0L,invalid(measured),"实际读取/授权/响应校验错误；详见无凭证测量文件");
        for(String group:List.of("PROJECT_LIST","PROJECT_DETAIL","TODOS")){double p95=percentile(measured.stream().filter(s->group.equals(s.group())).map(Sample::milliseconds).toList(),.95);assertTrue(p95<=500.0,group+" P95="+p95+"ms exceeds 500ms; measurement retained");}
    }
    @Test void projectListTwentySessionPoolStarvationRegressionOnly()throws Exception{
        List<RequestCase> cases=new ArrayList<>();
        for(int n=0;n<20;n++){
            var actor=h.actor("PROJECT_MANAGER");String project=h.project(actor.id()),record=UUID.randomUUID().toString();
            jdbc.update("INSERT INTO rectifications(id,project_id,title,area,requirement,responsible_id,initiator_id,before_file_ids) VALUES (?,?,'性能隔离整改','一层','只读负载夹具',?,?,JSON_ARRAY())",record,project,actor.id(),actor.id());
            jdbc.update("INSERT INTO work_todos(id,project_id,resource_type,resource_id,kind,assignee_user_id) VALUES (?,?,'RECTIFICATION',?,'WORK',?)",UUID.randomUUID().toString(),project,record,actor.id());
            cases.add(new RequestCase(actor,"/projects?page=1&pageSize=20","PROJECT_LIST",200,null,null,project));
        }
        assertEquals(20,cases.stream().map(c->c.actor().id()).distinct().count());List<Sample> warmup=runCohort(cases,2),measured=runCohort(cases,10);
        Map<String,Object> report=report("PROJECT_LIST_ONLY_20_SESSIONS_POST_FIX",20,warmup,measured,500.0);report.put("fixture",Map.of("projects",20,"pendingRectifications",20,"pendingTodos",20,"connectionPoolMax",5,"differenceFromFirstRun","only ProjectService.list maps Row objects before summary lookups; same SQL/auth/fixtures/pool/container quotas", "retainedEvidence","first-run project detail/todo/file source paths unchanged and not rerun"));
        write("api-project-list-post-fix.json",report);assertEquals(0L,invalid(warmup),"预热仍有错；保留结果");assertEquals(0L,invalid(measured),"列表读取仍有错；保留结果");assertTrue(percentile(measured.stream().map(Sample::milliseconds).toList(),.95)<=500.0,"列表P95仍超过500ms；保留结果");
    }
    @Test void tenRealSessionsReadExactFourMiBOriginalsAndEveryForeignRequestIsForbidden()throws Exception{
        byte[] original=fourMiBPng();assertEquals(4194304,original.length);assertNotNull(ImageIO.read(new ByteArrayInputStream(original)));String expectedSha=FileStoreTest.hash(original);
        var manager=h.actor("PROJECT_MANAGER");String project=h.project(manager.id());List<FileIntegrationIT.Actor> actors=new ArrayList<>();actors.add(manager);
        for(int n=1;n<10;n++){var worker=h.actor("WORKER");h.member(project,worker);actors.add(worker);}
        String file=h.id(h.create(manager,project,"HIDDEN",original));assertEquals(200,h.part(manager,file,1,Arrays.copyOf(original,FileService.PART_BYTES)).statusCode());assertEquals(200,h.part(manager,file,2,Arrays.copyOfRange(original,FileService.PART_BYTES,original.length)).statusCode());assertEquals(202,h.send(manager,"POST","/file-uploads/"+file+"/complete",null).statusCode());files.transfer(file);assertEquals("WEDRIVE_READY",h.state(file));String resource=h.hidden(project,manager.id(),file);h.associate(manager,project,resource,file);
        var foreignManager=h.actor("PROJECT_MANAGER");String foreignProject=h.project(foreignManager.id()),foreignFile=h.localReady(foreignManager,foreignProject,"HIDDEN");
        List<RequestCase> allowed=new ArrayList<>(),denied=new ArrayList<>();for(var actor:actors){allowed.add(new RequestCase(actor,"/files/"+file+"/content?variant=original","LOCAL_ORIGINAL_4MIB",200,4194304L,expectedSha,null));denied.add(new RequestCase(actor,"/files/"+foreignFile+"/content?variant=original","CROSS_PROJECT_403",403,null,null,null));}
        List<Sample> warmup=runCohort(allowed,1),measured=new ArrayList<>(runCohort(allowed,3));measured.addAll(runCohort(denied,1));
        Map<String,Object> report=report("LOCAL_FILES_10_REAL_SESSIONS_4MIB",10,warmup,measured,null);report.put("fixture",Map.of("originalBytes",4194304,"originalSha256",expectedSha,"successfulDownloads",30,"expectedForbidden",10,"validImage","deterministic valid PNG padded with legal private ancillary chunk to exact 4MiB; accepted by real upload/image decode","storage","ephemeral Linux container local filesystem; microdrive transfer is explicit fixture; archive/history disabled","measurement","response complete-body time excludes client-side post-response digest validation; each body independently checked"));
        write("files-10-sessions-4mib.json",report);assertEquals(0L,invalid(warmup));assertEquals(0L,invalid(measured));assertEquals(30,measured.stream().filter(s->s.status()==200&&s.bytes()==4194304L).count());assertEquals(10,measured.stream().filter(s->s.status()==403).count());
    }
    private List<Sample> runCohort(List<RequestCase> cases,int iterations)throws Exception{
        ExecutorService pool=Executors.newFixedThreadPool(cases.size());CountDownLatch ready=new CountDownLatch(cases.size()),start=new CountDownLatch(1);List<Future<List<Sample>>> futures=new ArrayList<>();
        try{
            for(var request:cases)futures.add(pool.submit(()->{ready.countDown();if(!start.await(20,TimeUnit.SECONDS))throw new IllegalStateException("PERF_START_GATE_TIMEOUT");List<Sample> samples=new ArrayList<>();for(int n=0;n<iterations;n++)samples.add(read(request));return samples;}));
            assertTrue(ready.await(20,TimeUnit.SECONDS));start.countDown();List<Sample> samples=new ArrayList<>();for(var future:futures)samples.addAll(future.get(120,TimeUnit.SECONDS));return samples;
        }finally{start.countDown();pool.shutdownNow();assertTrue(pool.awaitTermination(5,TimeUnit.SECONDS));}
    }
    private Sample read(RequestCase request){
        long started=System.nanoTime();int status=0;long bytes=0;double elapsed;boolean valid=false;String failure="NONE";
        try{
            var response=request.actor().browser().send(HttpRequest.newBuilder(URI.create(h.base+request.path())).timeout(Duration.ofSeconds(10)).GET().build(),HttpResponse.BodyHandlers.ofByteArray());elapsed=(System.nanoTime()-started)/1_000_000.0;status=response.statusCode();bytes=response.body().length;valid=status==request.status();
            if(request.bytes()!=null)valid&=bytes==request.bytes();if(request.sha()!=null)valid&=request.sha().equals(FileStoreTest.hash(response.body()));
            if(request.expectedProject()!=null){JsonObject json=JsonParser.parseString(new String(response.body(),StandardCharsets.UTF_8)).getAsJsonObject();if("PROJECT_DETAIL".equals(request.group()))valid&=request.expectedProject().equals(json.get("id").getAsString());else{JsonArray items=json.getAsJsonArray("items");valid&=items!=null&&items.size()==1;for(var item:items){String field="TODOS".equals(request.group())?"projectId":"id";valid&=request.expectedProject().equals(item.getAsJsonObject().get(field).getAsString());}}}
            if(status==403)valid&=!response.headers().firstValue("Content-Type").orElse("").startsWith("image/");if(!valid)failure="STATUS_OR_BODY_MISMATCH";
        }catch(Exception ex){if(ex instanceof InterruptedException)Thread.currentThread().interrupt();elapsed=(System.nanoTime()-started)/1_000_000.0;failure="HTTP_OR_VALIDATION_FAILURE";}
        return new Sample(request.group(),elapsed,status,bytes,valid,failure);
    }
    private Map<String,Object> report(String mode,int sessions,List<Sample> warmup,List<Sample> measured,Double budget){
        Map<String,Object> report=new LinkedHashMap<>();report.put("mode",mode);report.put("recordedAt",Instant.now().toString());report.put("sessionCount",sessions);report.put("sampleCount",measured.size());report.put("warmupSampleCount",warmup.size());report.put("warmupErrors",invalid(warmup));report.put("errors",invalid(measured));report.put("latencyDefinition","client monotonic start until full HTTP response body received; warmup excluded; nearest-rank percentiles");
        Map<String,Object> groups=new TreeMap<>();for(String group:measured.stream().map(Sample::group).distinct().toList()){var values=measured.stream().filter(s->group.equals(s.group())).toList();List<Double> times=values.stream().map(Sample::milliseconds).toList();Map<String,Object> summary=new LinkedHashMap<>();summary.put("samples",values.size());summary.put("errors",invalid(values));summary.put("p50Ms",percentile(times,.5));summary.put("p95Ms",percentile(times,.95));summary.put("maxMs",Collections.max(times));summary.put("thresholdApplicable",budget!=null);summary.put("p95BudgetMs",budget);summary.put("thresholdPassed",budget==null?null:percentile(times,.95)<=budget);groups.put(group,summary);}report.put("groups",groups);
        report.put("passed",invalid(warmup)==0&&invalid(measured)==0&&(budget==null||measured.stream().map(Sample::group).distinct().allMatch(g->percentile(measured.stream().filter(s->g.equals(s.group())).map(Sample::milliseconds).toList(),.95)<=budget)));report.put("hardware",hardware());report.put("measurements",measured);report.put("limitations",List.of("not production 20-user acceptance","not shaped 10Mbps or deployment RTT","not mobile first-screen or P6 acceptance","not real OAuth/WeDrive/NAS","API and HTTP clients share the same 2-CPU/1536MiB Maven JVM container; separate MySQL has 1CPU/1024MiB limit","warm local page cache and small explicitly seeded fixture dataset"));return report;
    }
    private static Map<String,Object> hardware(){Map<String,Object> result=new LinkedHashMap<>();result.put("os",System.getProperty("os.name"));result.put("architecture",System.getProperty("os.arch"));result.put("jvmVersion",System.getProperty("java.version"));result.put("jvmVendor",System.getProperty("java.vendor"));result.put("availableProcessors",Runtime.getRuntime().availableProcessors());result.put("heapMaxBytes",Runtime.getRuntime().maxMemory());result.put("cpuQuota",smallSystemFile("/sys/fs/cgroup/cpu.max"));result.put("memoryLimit",smallSystemFile("/sys/fs/cgroup/memory.max"));result.put("runnerIdentity",System.getenv("PERF_RUN_ID"));return result;}
    private static String smallSystemFile(String name){try{String value=Files.readString(Path.of(name));return value.length()<=128?value.strip():"UNAVAILABLE";}catch(IOException ex){return "UNAVAILABLE";}}
    private static double percentile(List<Double> values,double quantile){List<Double> ordered=new ArrayList<>(values);Collections.sort(ordered);return ordered.get(Math.max(0,(int)Math.ceil(ordered.size()*quantile)-1));}
    private static long invalid(List<Sample> samples){return samples.stream().filter(s->!s.valid()).count();}
    private static void write(String name,Map<String,Object> report)throws IOException{Path directory=Path.of("target","performance-results");Files.createDirectories(directory);Files.writeString(directory.resolve(name),JSON.toJson(report),StandardCharsets.UTF_8,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING);}
    private static byte[] fourMiBPng()throws IOException{
        BufferedImage image=new BufferedImage(1100,1000,BufferedImage.TYPE_INT_RGB);Random random=new Random(361L);for(int y=0;y<image.getHeight();y++)for(int x=0;x<image.getWidth();x++)image.setRGB(x,y,random.nextInt());ByteArrayOutputStream encoded=new ByteArrayOutputStream();assertTrue(ImageIO.write(image,"png",encoded));byte[] png=encoded.toByteArray();int padding=4194304-png.length-12;assertTrue(padding>0);byte[] type="npAd".getBytes(StandardCharsets.US_ASCII),extra=new byte[padding];random.nextBytes(extra);CRC32 crc=new CRC32();crc.update(type);crc.update(extra);ByteArrayOutputStream out=new ByteArrayOutputStream(4194304);out.write(png,0,png.length-12);out.write(ByteBuffer.allocate(4).putInt(padding).array());out.write(type);out.write(extra);out.write(ByteBuffer.allocate(4).putInt((int)crc.getValue()).array());out.write(png,png.length-12,12);return out.toByteArray();
    }
}
