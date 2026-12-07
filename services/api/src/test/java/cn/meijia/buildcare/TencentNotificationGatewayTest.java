package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.google.gson.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** 只使用HTTP客户端替身，不访问腾讯、不发送真实消息。 */
class TencentNotificationGatewayTest {
    static P0Settings p0(){return new P0Settings("development","https://gczg.mmjai.cn",300,"127.0.0.1",32199,new P0Settings.Wecom("test-corp","1000025","fixture-secret",""),new P0Settings.Wechat("test-app","fixture-secret"),new P0Settings.Wedrive(""));}
    static NotificationSettings settings(){return new NotificationSettings(new MockEnvironment().withProperty("NOTIFICATIONS_ENABLED","true"),p0());}
    static final String ID="11111111-1111-4111-8111-111111111111";
    static NotificationGateway.Delivery delivery(){return new NotificationGateway.Delivery("fixture.user","您有待处理的整改事项，请登录查看。","/rectifications/"+ID);}
    @SuppressWarnings({"unchecked","rawtypes"})
    static HttpClient client(String sendBody,List<HttpRequest> calls)throws Exception {
        HttpClient client=mock(HttpClient.class);
        when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(call->{HttpRequest request=call.getArgument(0);calls.add(request);String body=request.uri().getPath().endsWith("gettoken")?"{\"access_token\":\"fixture-token\",\"expires_in\":7200}":sendBody;return SafeWeDriveHttpTest.response(200,body.getBytes(StandardCharsets.UTF_8));});return client;
    }
    @Test void defaultsAreClosedAndEnabledConfigurationHasNoArbitraryOriginOrDirectEgress() {
        NotificationSettings off=new NotificationSettings(new MockEnvironment(),p0());assertFalse(off.enabled());assertFalse(off.dailyEnabled());
        assertEquals(5,off.batchSize());assertEquals(3,off.maxAttempts());assertEquals("NotificationSettings[redacted]",off.toString());
        P0Settings other=new P0Settings("development","https://other.example.test",300,"127.0.0.1",32199,p0().wecom(),p0().wechat(),p0().wedrive());
        assertThrows(IllegalStateException.class,()->new NotificationSettings(new MockEnvironment().withProperty("NOTIFICATIONS_ENABLED","true"),other).validateEnabled());
        P0Settings direct=new P0Settings("development","https://gczg.mmjai.cn",300,"",0,p0().wecom(),p0().wechat(),p0().wedrive());
        assertThrows(IllegalStateException.class,()->new NotificationSettings(new MockEnvironment().withProperty("NOTIFICATIONS_ENABLED","true"),direct).validateEnabled());
        assertThrows(IllegalStateException.class,()->new NotificationSettings(new MockEnvironment().withProperty("NOTIFICATIONS_BATCH_SIZE","21"),p0()).batchSize());
    }
    @Test void fixedOfficialEndpointSingleUserMinimalCardAndTokenCache()throws Exception {
        List<HttpRequest> calls=new ArrayList<>();var gateway=new TencentNotificationGateway(settings(),Clock.systemUTC(),client("{\"errcode\":0,\"msgid\":\"fixture-msg-1\",\"invaliduser\":\"\"}",calls));
        assertEquals(NotificationGateway.Kind.SENT,gateway.prepare().send(delivery()).kind());assertEquals(NotificationGateway.Kind.SENT,gateway.prepare().send(delivery()).kind());
        assertEquals(3,calls.size());assertEquals("https://qyapi.weixin.qq.com/cgi-bin/gettoken",calls.get(0).uri().toString().split("\\?")[0]);
        HttpRequest send=calls.get(1);assertEquals("https",send.uri().getScheme());assertEquals("qyapi.weixin.qq.com",send.uri().getHost());assertEquals("/cgi-bin/message/send",send.uri().getPath());assertEquals("POST",send.method());assertEquals(Duration.ofSeconds(10),send.timeout().orElseThrow());
        JsonObject payload=JsonParser.parseString(TencentWeDriveGatewayTest.body(send)).getAsJsonObject();assertEquals("fixture.user",payload.get("touser").getAsString());assertFalse(payload.has("toparty"));assertFalse(payload.has("totag"));assertEquals(1000025,payload.get("agentid").getAsLong());
        String body=payload.toString();assertTrue(body.contains("https://gczg.mmjai.cn/rectifications/"+ID));assertFalse(body.contains("fixture-secret"));assertFalse(body.contains("fixture-token"));assertFalse(body.contains("preview"));assertEquals(1,payload.get("enable_duplicate_check").getAsInt());
        assertEquals("NotificationDelivery[redacted]",delivery().toString());
    }
    @Test void sentRequiresIntegerZeroAcknowledgementAndNoRejectedRecipient()throws Exception {
        for(String body:List.of("{}","[]","{\"errcode\":\"0\",\"msgid\":\"x\"}","{\"errcode\":4294967296,\"msgid\":\"x\"}","{\"errcode\":0}","{\"errcode\":0,\"msgid\":\"\"}","{\"errcode\":0,\"msgid\":4}","{\"errcode\":0,\"msgid\":\"ok\",\"invaliduser\":[]}")) {
            var gateway=new TencentNotificationGateway(settings(),Clock.systemUTC(),client(body,new ArrayList<>()));assertEquals(NotificationGateway.Kind.UNKNOWN,gateway.prepare().send(delivery()).kind(),"无可靠ACK不能标为SENT");
        }
        for(String key:List.of("invaliduser","invalidparty","invalidtag","unlicenseduser")){
            var gateway=new TencentNotificationGateway(settings(),Clock.systemUTC(),client("{\"errcode\":0,\"msgid\":\"ok\",\""+key+"\":\"fixture.user\"}",new ArrayList<>()));assertEquals(NotificationGateway.Kind.FAILED,gateway.prepare().send(delivery()).kind());
        }
    }
    @Test void onlyExplicitPlatformFrequencyRejectionsCanRetry()throws Exception {
        for(int code:List.of(45009)){var gateway=new TencentNotificationGateway(settings(),Clock.systemUTC(),client("{\"errcode\":"+code+"}",new ArrayList<>()));assertEquals(NotificationGateway.Kind.RATE_LIMITED,gateway.prepare().send(delivery()).kind());}
        for(int code:List.of(40003,40014,42001,45011,99999)){var gateway=new TencentNotificationGateway(settings(),Clock.systemUTC(),client("{\"errcode\":"+code+"}",new ArrayList<>()));assertEquals(NotificationGateway.Kind.FAILED,gateway.prepare().send(delivery()).kind());}
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void timeoutOrNon200NeverRepeatsWriteAndNeverClaimsSuccess()throws Exception {
        for(boolean timeout:List.of(true,false)){
            List<HttpRequest> calls=new ArrayList<>();HttpClient client=mock(HttpClient.class);
            when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(i->{HttpRequest r=i.getArgument(0);calls.add(r);if(r.uri().getPath().endsWith("gettoken"))return SafeWeDriveHttpTest.response(200,"{\"access_token\":\"fixture-token\",\"expires_in\":7200}".getBytes());if(timeout)throw new HttpTimeoutException("fixture-secret-must-not-leak");return SafeWeDriveHttpTest.response(429,"{\"errcode\":45009}".getBytes());});
            var result=new TencentNotificationGateway(settings(),Clock.systemUTC(),client).prepare().send(delivery());assertEquals(NotificationGateway.Kind.UNKNOWN,result.kind());assertFalse(result.toString().contains("fixture-secret"));assertEquals(2,calls.size());
        }
    }
    @Test void invalidUserBroadcastAndArbitraryUrlFailBeforeMessagePost()throws Exception {
        List<HttpRequest> calls=new ArrayList<>();var sender=new TencentNotificationGateway(settings(),Clock.systemUTC(),client("{\"errcode\":0,\"msgid\":\"ok\"}",calls)).prepare();
        for(String user:List.of("@all","fixture|other","fixture\nother","fixture;other"," "))assertEquals(NotificationGateway.Kind.FAILED,sender.send(new NotificationGateway.Delivery(user,"summary","/todos")).kind());
        for(String path:List.of("https://other.test/","//other.test/x","/todos?token=x","/rectifications/../users","/projects/"+ID+"#token"))assertEquals(NotificationGateway.Kind.FAILED,sender.send(new NotificationGateway.Delivery("fixture","summary",path)).kind());
        assertEquals(1,calls.size());
    }
    @Test void malformedTokenNeverReachesMessageEndpoint()throws Exception {
        HttpClient client=mock(HttpClient.class);assertThrows(NotificationGateway.PreparationFailure.class,()->new TencentNotificationGateway(new NotificationSettings(new MockEnvironment(),p0()),Clock.systemUTC(),client).prepare());verifyNoInteractions(client);
    }
    @Test void existingTransportUsesTlsHostnameValidationProxyAndNoRedirects(){HttpClient client=TencentOAuthGateway.createClient(p0());assertEquals(HttpClient.Redirect.NEVER,client.followRedirects());assertEquals("HTTPS",client.sslParameters().getEndpointIdentificationAlgorithm());assertTrue(client.proxy().isPresent());assertEquals("127.0.0.1",((InetSocketAddress)client.proxy().orElseThrow().select(URI.create("https://qyapi.weixin.qq.com")).get(0).address()).getHostString());}
}
