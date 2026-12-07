package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.*;
import java.lang.reflect.Field;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** 仅回环HTTP夹具；不放宽正式HTTPS/下载host/Cookie边界。 */
@Timeout(8)
class SafeWeDriveHttpDeadlineTest {
    private static final Duration BUDGET=Duration.ofMillis(400);
    private static final byte[] BODY="{\"errcode\":0}".getBytes(StandardCharsets.US_ASCII);
    private static final HttpClient CLIENT=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).version(HttpClient.Version.HTTP_1_1).build();
    private static ThreadFactory daemon(String name){return work->{Thread thread=new Thread(work,name);thread.setDaemon(true);return thread;};}
    private static long elapsed(long start){return TimeUnit.NANOSECONDS.toMillis(System.nanoTime()-start);}
    private static HttpRequest request(URI uri){return HttpRequest.newBuilder(uri).timeout(BUDGET).GET().build();}
    private static int consume(InputStream body,boolean boundedJson)throws IOException{
        if(boundedJson){byte[] bytes=body.readNBytes(65537);if(bytes.length>65536)throw new IOException("RESPONSE_TOO_LARGE");return bytes.length;}
        byte[] buffer=new byte[65536];int n,total=0;while((n=body.read(buffer))!=-1){total+=n;if(total>BODY.length)throw new IOException("READBACK_MISMATCH");}return total;
    }
    private static int read(URI uri,boolean json)throws Exception{return SafeWeDriveHttp.exchange(CLIENT,request(uri),(response,body)->{assertEquals(200,response.statusCode());return consume(body,json);});}
    private static final class Server implements AutoCloseable {
        private final ServerSocket listener=new ServerSocket();
        private final CountDownLatch release=new CountDownLatch(1);
        private final ExecutorService worker=Executors.newSingleThreadExecutor(daemon("wedrive-test-server"));
        private final String mode;private volatile Socket connection;final AtomicInteger sent=new AtomicInteger();
        Server(String mode)throws IOException{this.mode=mode;listener.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"),0));worker.submit(this::serve);}
        URI uri(){return URI.create("http://127.0.0.1:"+listener.getLocalPort()+"/fixture");}
        private void serve(){try(Socket socket=listener.accept()){
            connection=socket;socket.setSoTimeout(2000);InputStream in=socket.getInputStream();int matched=0,c;byte[] end={'\r','\n','\r','\n'};
            while(matched<4&&(c=in.read())!=-1)matched=c==end[matched]?matched+1:(c=='\r'?1:0);
            if(mode.equals("headers")){release.await(3,TimeUnit.SECONDS);return;}
            int length=mode.equals("oversize")?65537:BODY.length;OutputStream out=socket.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Length: "+length+"\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));out.flush();
            if(mode.equals("ok")){out.write(BODY);out.flush();return;}
            if(mode.equals("oversize")){out.write(new byte[length]);out.flush();return;}
            if(mode.equals("partial")){out.write(BODY,0,1);out.flush();sent.incrementAndGet();}
            if(mode.equals("drip")){for(byte b:BODY){out.write(b);out.flush();sent.incrementAndGet();if(release.await(80,TimeUnit.MILLISECONDS))return;}return;}
            release.await(3,TimeUnit.SECONDS);
        }catch(IOException ignored){}catch(InterruptedException ex){Thread.currentThread().interrupt();}}
        @Override public void close()throws Exception{release.countDown();if(connection!=null)connection.close();listener.close();worker.shutdownNow();assertTrue(worker.awaitTermination(1,TimeUnit.SECONDS),"夹具线程应结束");}
    }
    private void deadlineCase(String mode)throws Exception{
        for(boolean json:new boolean[]{true,false})try(Server server=new Server(mode)){
            long start=System.nanoTime();assertThrows(HttpTimeoutException.class,()->read(server.uri(),json));long ms=elapsed(start);
            assertTrue(ms>=250&&ms<2000,"绝对期限应在预算附近结束，actual="+ms);
            if(mode.equals("partial"))assertEquals(1,server.sent.get());
            if(mode.equals("drip"))assertTrue(server.sent.get()>=2&&server.sent.get()<BODY.length,"持续有字节也不能重置绝对期限");
        }
    }
    @Test void responseHeadersWithoutBodyCannotHoldEitherReader()throws Exception{deadlineCase("stall");}
    @Test void partialResponseCannotHoldEitherReader()throws Exception{deadlineCase("partial");}
    @Test void slowDripDoesNotResetAbsoluteDeadline()throws Exception{deadlineCase("drip");}
    @Test void timeoutBeforeHeadersStillWorks()throws Exception{try(Server server=new Server("headers")){long start=System.nanoTime();assertThrows(HttpTimeoutException.class,()->read(server.uri(),true));assertTrue(elapsed(start)<2000);}}
    @Test void normalBodiesRemainReadableByBothPaths()throws Exception{for(boolean json:new boolean[]{true,false})try(Server server=new Server("ok")){assertEquals(BODY.length,read(server.uri(),json));}}
    @Test void boundedJsonStillRejects65537Bytes()throws Exception{try(Server server=new Server("oversize")){IOException failure=assertThrows(IOException.class,()->read(server.uri(),true));assertEquals("RESPONSE_TOO_LARGE",failure.getMessage());}}

    private static final class TrackedInput extends ByteArrayInputStream {
        final AtomicInteger closes=new AtomicInteger();TrackedInput(){super(BODY);}
        @Override public void close()throws IOException{closes.incrementAndGet();super.close();}
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    private static HttpClient returning(TrackedInput input)throws Exception{HttpClient client=mock(HttpClient.class);HttpResponse response=mock(HttpResponse.class);when(response.statusCode()).thenReturn(200);when(response.body()).thenReturn(input);when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenReturn(response);return client;}
    private static ScheduledThreadPoolExecutor deadlines()throws Exception{Field field=SafeWeDriveHttp.class.getDeclaredField("DEADLINES");field.setAccessible(true);return (ScheduledThreadPoolExecutor)field.get(null);}
    @Test void bodyAlwaysClosesAndAlarmIsCancelledForSuccessAndReaderErrors()throws Exception{
        for(String outcome:List.of("success","io","runtime")){
            TrackedInput input=new TrackedInput();HttpClient client=returning(input);HttpRequest request=request(URI.create("https://fixture.invalid/"));
            SafeWeDriveHttp.ResponseReader<Integer> reader=(response,body)->{if(outcome.equals("io"))throw new IOException("fixture");if(outcome.equals("runtime"))throw new SafeWeDriveHttp.Failure("FIXTURE_FAILURE");return body.read();};
            if(outcome.equals("success"))assertEquals((int)BODY[0],SafeWeDriveHttp.exchange(client,request,reader));
            else if(outcome.equals("io"))assertThrows(IOException.class,()->SafeWeDriveHttp.exchange(client,request,reader));
            else assertThrows(SafeWeDriveHttp.Failure.class,()->SafeWeDriveHttp.exchange(client,request,reader));
            assertEquals(1,input.closes.get());assertEquals(0,deadlines().getQueue().size());
        }
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void sendFailureCancelsAlarmWithoutRetry()throws Exception{
        for(Exception failure:List.of(new IOException("fixture-url-cookie"),new InterruptedException("fixture-url-cookie"))){
            HttpClient client=mock(HttpClient.class);when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenThrow(failure);
            assertThrows(failure.getClass(),()->SafeWeDriveHttp.exchange(client,request(URI.create("https://fixture.invalid/")),(response,body)->body.read()));
            verify(client,times(1)).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));assertEquals(0,deadlines().getQueue().size());
        }
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void expiredBeforeBodyAttachClosesLateStream()throws Exception{
        TrackedInput input=new TrackedInput();HttpClient client=returning(input);when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(call->{Thread.sleep(100);HttpResponse response=mock(HttpResponse.class);when(response.body()).thenReturn(input);return response;});
        HttpRequest request=HttpRequest.newBuilder(URI.create("https://fixture.invalid/")).timeout(Duration.ofMillis(30)).GET().build();
        assertThrows(HttpTimeoutException.class,()->SafeWeDriveHttp.exchange(client,request,(response,body)->body.read()));assertTrue(input.closes.get()>=1);assertEquals(0,deadlines().getQueue().size());
    }
    @Test void manyRequestsUseOneDaemonAndLeaveNoCancelledAlarmQueue()throws Exception{
        List<TrackedInput> inputs=new ArrayList<>();for(int i=0;i<40;i++){TrackedInput input=new TrackedInput();inputs.add(input);int actual=SafeWeDriveHttp.exchange(returning(input),request(URI.create("https://fixture.invalid/")),(response,body)->body.read());assertEquals((int)BODY[0],actual);}
        assertTrue(deadlines().getRemoveOnCancelPolicy());assertEquals(1,deadlines().getCorePoolSize());assertTrue(deadlines().getPoolSize()<=1);assertEquals(0,deadlines().getQueue().size());
        for(Thread thread:Thread.getAllStackTraces().keySet())if(thread.getName().equals("buildcare-wedrive-deadline"))assertTrue(thread.isDaemon());
        Thread.sleep(450);for(TrackedInput input:inputs)assertEquals(1,input.closes.get(),"成功后已取消的alarm不应再关闭流");
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void productionTimeoutBudgetsRemain15And120And180Seconds()throws Exception{
        HttpClient client=mock(HttpClient.class);List<HttpRequest> requests=new ArrayList<>();when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(call->{HttpRequest request=call.getArgument(0);requests.add(request);byte[] body=request.uri().getPath().equals("/fixture")?new byte[]{1,2,3}:"{\"errcode\":0,\"access_token\":\"fixture\"}".getBytes(StandardCharsets.UTF_8);return SafeWeDriveHttpTest.response(200,body);});
        SafeWeDriveHttp http=new SafeWeDriveHttp(client);http.token("fixture","fixture");http.post("file_download","fixture",new com.google.gson.JsonObject());http.verify(SafeWeDriveHttpTest.credentials("https://download.example.test/fixture","auth","fixture"),List.of("download.example.test"),3,FileStoreTest.hash(new byte[]{1,2,3}));
        assertEquals(List.of(Duration.ofSeconds(15),Duration.ofSeconds(120),Duration.ofSeconds(180)),requests.stream().map(request->request.timeout().orElseThrow()).toList());assertEquals(0,deadlines().getQueue().size());
    }
}
