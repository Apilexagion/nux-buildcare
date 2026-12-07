package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.google.gson.JsonObject;
import java.io.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** 仅隔离下载候选；无真实网络/凭证，不复跑旧P3测试。 */
@Timeout(8)
class WeDriveDownloadTest {
    static final byte[] DATA={1,2,3,4};
    static final List<String> HOSTS=List.of("download.example.test");
    static JsonObject credentials(){return SafeWeDriveHttpTest.credentials("https://download.example.test/object?signature=fixture-secret","auth","fixture-cookie");}
    static String hash(){return FileStoreTest.hash(DATA);}
    static class Tracked extends ByteArrayInputStream {int closes;Tracked(byte[] data){super(data);}@Override public void close()throws IOException{closes++;super.close();}}
    @SuppressWarnings({"unchecked","rawtypes"})
    static HttpClient returning(int status,InputStream body)throws Exception {
        HttpClient client=mock(HttpClient.class);HttpResponse response=mock(HttpResponse.class);when(response.statusCode()).thenReturn(status);when(response.body()).thenReturn(body);when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenReturn(response);return client;
    }
    static SafeWeDriveHttp http(byte[] data)throws Exception{return new SafeWeDriveHttp(returning(200,new Tracked(data)));}
    @Test void returnsOnlyAfterSynchronousEofAndDigestValidation()throws Exception {
        Tracked raw=new Tracked(DATA);HttpClient client=returning(200,raw);SafeWeDriveHttp http=new SafeWeDriveHttp(client);
        assertArrayEquals(DATA,http.download(credentials(),HOSTS,DATA.length,hash(),InputStream::readAllBytes));assertEquals(1,raw.closes);
        var request=org.mockito.ArgumentCaptor.forClass(HttpRequest.class);verify(client).send(request.capture(),any(HttpResponse.BodyHandler.class));
        assertEquals("https",request.getValue().uri().getScheme());assertEquals("download.example.test",request.getValue().uri().getHost());assertEquals(Duration.ofSeconds(180),request.getValue().timeout().orElseThrow());assertEquals("auth=fixture-cookie",request.getValue().headers().firstValue("Cookie").orElseThrow());
    }
    @Test void singleByteAndSkipStillParticipateInIntegrity()throws Exception {
        assertEquals(4,(int)http(DATA).<Integer>download(credentials(),HOSTS,4,hash(),body->{assertEquals(1,body.read());assertEquals(2,body.skip(2));assertEquals(4,body.read());assertEquals(-1,body.read());assertFalse(body.markSupported());assertThrows(IOException.class,body::reset);return 4;}));
    }
    @Test void earlyReturnAndExactlySizedReadWithoutEofCannotSucceed()throws Exception {
        for(boolean exact:new boolean[]{true,false}){
            SafeWeDriveHttp.Failure ex=assertThrows(SafeWeDriveHttp.Failure.class,()->http(DATA).download(credentials(),HOSTS,4,hash(),body->{if(exact)body.readNBytes(4);return "not-verified";}));assertEquals("WEDRIVE_DOWNLOAD_NOT_CONSUMED",ex.code);
        }
    }
    @Test void shortOversizeAndWrongHashNeverReturnCallbackValue()throws Exception {
        for(byte[] data:List.of(new byte[]{1,2,3},new byte[]{1,2,3,4,5},new byte[]{9,9,9,9})){
            SafeWeDriveHttp.Failure ex=assertThrows(SafeWeDriveHttp.Failure.class,()->http(data).download(credentials(),HOSTS,4,hash(),body->{body.readAllBytes();return "bad";}));assertEquals("WEDRIVE_READBACK_MISMATCH",ex.code);
        }
    }
    @Test void callbackCannotSwallowIntegrityFailureThenClaimSuccess()throws Exception {
        SafeWeDriveHttp.Failure ex=assertThrows(SafeWeDriveHttp.Failure.class,()->http(new byte[]{9,9,9,9}).download(credentials(),HOSTS,4,hash(),body->{try{body.readAllBytes();}catch(SafeWeDriveHttp.Failure ignored){}return "bad";}));assertEquals("WEDRIVE_DOWNLOAD_NOT_CONSUMED",ex.code);
    }
    @Test void allCallbackFailuresAreSanitizedAndCloseResponseOnce()throws Exception {
        for(boolean io:new boolean[]{true,false}){
            Tracked raw=new Tracked(DATA);SafeWeDriveHttp http=new SafeWeDriveHttp(returning(200,raw));
            SafeWeDriveHttp.Failure ex=assertThrows(SafeWeDriveHttp.Failure.class,()->http.download(credentials(),HOSTS,4,hash(),body->{if(io)throw new IOException("fixture-secret-url-path");throw new IllegalArgumentException("fixture-secret-cookie");}));
            assertEquals("WEDRIVE_DOWNLOAD_CALLBACK_FAILED",ex.code);assertNull(ex.getCause());assertEquals(0,ex.getSuppressed().length);assertEquals(1,raw.closes);
        }
    }
    @Test void escapedStreamIsRevokedAfterSuccessfulCallback()throws Exception {
        InputStream escaped=http(DATA).download(credentials(),HOSTS,4,hash(),body->{body.readAllBytes();return body;});assertThrows(IOException.class,escaped::read);assertEquals("WeDriveDownload[redacted]",escaped.toString());
    }
    @Test void escapedStreamIsRevokedAfterFailedCallback()throws Exception {
        AtomicReference<InputStream> escaped=new AtomicReference<>();assertThrows(SafeWeDriveHttp.Failure.class,()->http(DATA).download(credentials(),HOSTS,4,hash(),body->{escaped.set(body);throw new IOException("fixture");}));assertThrows(IOException.class,escaped.get()::read);
    }
    @Test void callbackCannotDelegateLiveStreamToAnotherThread()throws Exception {
        assertEquals(4,(int)http(DATA).<Integer>download(credentials(),HOSTS,4,hash(),body->{ExecutorService executor=Executors.newSingleThreadExecutor();try{assertEquals("WEDRIVE_DOWNLOAD_STREAM_CLOSED",executor.submit(()->assertThrows(IOException.class,body::read).getMessage()).get(2,TimeUnit.SECONDS));}catch(ExecutionException|InterruptedException|TimeoutException ex){throw new IOException("FIXTURE_FAILED");}finally{executor.shutdownNow();}return body.readAllBytes().length;}));
    }
    @Test void earlyCloseRejectsButConsumerOwnedTryWithResourcesAfterEofWorks()throws Exception {
        assertThrows(SafeWeDriveHttp.Failure.class,()->http(DATA).download(credentials(),HOSTS,4,hash(),body->{body.close();return "not-verified";}));
        assertEquals(4,(int)http(DATA).<Integer>download(credentials(),HOSTS,4,hash(),body->{try(body){return body.readAllBytes().length;}}));
    }
    @Test void non200AndRedirectNeverInvokeConsumerOrRetry()throws Exception {
        for(int status:List.of(302,403,500)){
            HttpClient client=returning(status,new Tracked(DATA));AtomicInteger calls=new AtomicInteger();assertThrows(SafeWeDriveHttp.Failure.class,()->new SafeWeDriveHttp(client).download(credentials(),HOSTS,4,hash(),body->{calls.incrementAndGet();return body.readAllBytes();}));assertEquals(0,calls.get());verify(client,times(1)).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
        }
    }
    @Test void invalidExpectationHostOrCookieFailsBeforeAnyNetwork()throws Exception {
        HttpClient client=mock(HttpClient.class);SafeWeDriveHttp http=new SafeWeDriveHttp(client);
        for(long count:new long[]{-1,0,52428801})assertThrows(SafeWeDriveHttp.Failure.class,()->http.download(credentials(),HOSTS,count,hash(),InputStream::readAllBytes));
        for(String sha:new String[]{"", "A".repeat(64),"x".repeat(64)})assertThrows(SafeWeDriveHttp.Failure.class,()->http.download(credentials(),HOSTS,4,sha,InputStream::readAllBytes));
        assertThrows(SafeWeDriveHttp.Failure.class,()->http.download(credentials(),HOSTS,4,hash(),null));
        assertThrows(SafeWeDriveHttp.Failure.class,()->http.download(SafeWeDriveHttpTest.credentials("https://evil.example.test/file","auth","x"),HOSTS,4,hash(),InputStream::readAllBytes));
        assertThrows(SafeWeDriveHttp.Failure.class,()->http.download(SafeWeDriveHttpTest.credentials("https://download.example.test/file","auth","secret;x=y"),HOSTS,4,hash(),InputStream::readAllBytes));verifyNoInteractions(client);
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void platformAdapterKeepsFixedControlPlaneAndDoesNotExposeTemporaryCredentials()throws Exception {
        HttpClient client=mock(HttpClient.class);List<HttpRequest> requests=new ArrayList<>();
        when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(call->{HttpRequest request=call.getArgument(0);requests.add(request);String p=request.uri().getPath();if(p.endsWith("gettoken"))return SafeWeDriveHttpTest.response(200,"{\"errcode\":0,\"access_token\":\"fixture-token\"}".getBytes());if(p.endsWith("file_download")){assertEquals("fixture-id",com.google.gson.JsonParser.parseString(TencentWeDriveGatewayTest.body(request)).getAsJsonObject().get("fileid").getAsString());JsonObject response=credentials();response.addProperty("errcode",0);return SafeWeDriveHttpTest.response(200,response.toString().getBytes(StandardCharsets.UTF_8));}return SafeWeDriveHttpTest.response(200,DATA);});
        var gateway=new TencentWeDriveGateway(TencentWeDriveGatewayTest.configured(),Clock.systemUTC(),client);assertArrayEquals(DATA,gateway.download("fixture-id",4,hash(),InputStream::readAllBytes));assertEquals(3,requests.size());assertEquals(List.of("qyapi.weixin.qq.com","qyapi.weixin.qq.com","download.example.test"),requests.stream().map(r->r.uri().getHost()).toList());assertEquals("TencentWeDriveGateway[redacted]",gateway.toString());
    }
    @Test void unimplementedGatewayIsFailClosedAndNeverInvokesCallback() {
        WeDriveGateway gateway=new WeDriveGateway(){public boolean configured(){return true;}public String upload(Path p,String n,long b,String s){throw new AssertionError();}public void verify(String r,long b,String s){throw new AssertionError();}};
        ApiException ex=assertThrows(ApiException.class,()->gateway.download("id",4,hash(),body->{fail("默认实现不可回调成功");return null;}));assertEquals(503,ex.status());assertEquals("WEDRIVE_DOWNLOAD_UNAVAILABLE",ex.code());
    }
    @Test void adapterRejectsInvalidRemoteIdBeforeTokenOrDownload() {
        HttpClient client=mock(HttpClient.class);var gateway=new TencentWeDriveGateway(TencentWeDriveGatewayTest.configured(),Clock.systemUTC(),client);
        for(String id:List.of("", " ","a\nsecret","x".repeat(513)))assertThrows(SafeWeDriveHttp.Failure.class,()->gateway.download(id,4,hash(),InputStream::readAllBytes));verifyNoInteractions(client);
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void interruptedSendPreservesInterruptButSanitizesCauseAndDoesNotRetry()throws Exception {
        HttpClient client=mock(HttpClient.class);when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenThrow(new InterruptedException("fixture-secret-url"));try{SafeWeDriveHttp.Failure ex=assertThrows(SafeWeDriveHttp.Failure.class,()->new SafeWeDriveHttp(client).download(credentials(),HOSTS,4,hash(),InputStream::readAllBytes));assertEquals("WEDRIVE_INTERRUPTED",ex.code);assertNull(ex.getCause());assertTrue(Thread.currentThread().isInterrupted());}finally{Thread.interrupted();}verify(client,times(1)).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
    }
    @Test void partialReadFailureCannotReturnSuccessfulResult()throws Exception {
        InputStream broken=new InputStream(){int position;public int read()throws IOException{if(position==2)throw new IOException("fixture-secret-read");return DATA[position++];}};
        SafeWeDriveHttp.Failure ex=assertThrows(SafeWeDriveHttp.Failure.class,()->new SafeWeDriveHttp(returning(200,broken)).download(credentials(),HOSTS,4,hash(),InputStream::readAllBytes));assertEquals("WEDRIVE_DOWNLOAD_CALLBACK_FAILED",ex.code);assertNull(ex.getCause());
    }
}
