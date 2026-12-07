package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.google.gson.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.nio.ByteBuffer;
import java.io.ByteArrayOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

class TencentWeDriveGatewayTest {
    @TempDir Path directory;
    static FileSettings configured(){return new FileSettings(new MockEnvironment().withProperty("WEDRIVE_ENABLED","true").withProperty("WEDRIVE_SPACE_ID","fixture-space").withProperty("WEDRIVE_FOLDER_ID","fixture-folder").withProperty("WEDRIVE_DOWNLOAD_HOSTS","download.example.test"),OAuthStateStoreTest.settings());}
    static String body(HttpRequest request)throws Exception{ByteArrayOutputStream out=new ByteArrayOutputStream();CompletableFuture<Void> done=new CompletableFuture<>();request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>(){public void onSubscribe(Flow.Subscription s){s.request(Long.MAX_VALUE);}public void onNext(ByteBuffer b){byte[] bytes=new byte[b.remaining()];b.get(bytes);out.writeBytes(bytes);}public void onError(Throwable t){done.completeExceptionally(t);}public void onComplete(){done.complete(null);}});done.get(5,TimeUnit.SECONDS);return out.toString(StandardCharsets.UTF_8);}
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void realAdapterProtocolHasCumulativeManifestOrderedPartsAndFinish()throws Exception{
        Path source=directory.resolve("source");byte[] data=new byte[2097155];new Random(7).nextBytes(data);Files.write(source,data);HttpClient client=mock(HttpClient.class);List<HttpRequest> requests=new ArrayList<>();List<JsonObject> payloads=new ArrayList<>();
        when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(i->{HttpRequest r=i.getArgument(0);requests.add(r);String result;if(r.uri().getPath().endsWith("gettoken"))result="{\"errcode\":0,\"access_token\":\"fixture\",\"expires_in\":7200}";else{JsonObject b=JsonParser.parseString(body(r)).getAsJsonObject();payloads.add(b);result=r.uri().getPath().endsWith("file_upload_init")?"{\"errcode\":0,\"hit_exist\":false,\"upload_key\":\"fixture-key\"}":r.uri().getPath().endsWith("file_upload_finish")?"{\"errcode\":0,\"fileid\":\"fixture-file\"}":"{\"errcode\":0}";}return SafeWeDriveHttpTest.response(200,result.getBytes(StandardCharsets.UTF_8));});
        var gateway=new TencentWeDriveGateway(configured(),Clock.systemUTC(),client);assertTrue(gateway.configured());assertEquals("fixture-file",gateway.upload(source,"buildcare-test.png",data.length,FileStore.sha256(source)));assertEquals(5,requests.size());assertTrue(payloads.get(0).get("skip_push_card").getAsBoolean());assertEquals(2,payloads.get(0).getAsJsonArray("block_sha").size());assertEquals(WeDriveSha1.manifest(source).blocks().get(0),payloads.get(0).getAsJsonArray("block_sha").get(0).getAsString());assertEquals(1,payloads.get(1).get("index").getAsInt());assertEquals(2,payloads.get(2).get("index").getAsInt());assertArrayEquals(Arrays.copyOf(data,2097152),Base64.getDecoder().decode(payloads.get(1).get("file_base64_content").getAsString()));
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void instantUploadSkipsPartsAndUnknownWriteNeverRetries()throws Exception{
        Path p=directory.resolve("image");Files.write(p,new byte[]{1});for(boolean hit:List.of(true,false)){HttpClient client=mock(HttpClient.class);List<HttpRequest> requests=new ArrayList<>();when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(i->{HttpRequest r=i.getArgument(0);requests.add(r);if(r.uri().getPath().endsWith("gettoken"))return SafeWeDriveHttpTest.response(200,"{\"errcode\":0,\"access_token\":\"fixture\"}".getBytes());if(!hit)throw new HttpTimeoutException("sensitive");return SafeWeDriveHttpTest.response(200,"{\"errcode\":0,\"hit_exist\":true,\"fileid\":\"fixture-id\"}".getBytes());});var gateway=new TencentWeDriveGateway(configured(),Clock.systemUTC(),client);if(hit)assertEquals("fixture-id",gateway.upload(p,"safe.png",1,FileStore.sha256(p)));else assertThrows(SafeWeDriveHttp.Failure.class,()->gateway.upload(p,"safe.png",1,FileStore.sha256(p)));assertEquals(2,requests.size());}
    }
    @Test void disabledOrInvalidConfigFailsBeforeNetworkAndSourceDriftFailsBeforeWrite()throws Exception{
        HttpClient client=mock(HttpClient.class);FileSettings off=FileStoreTest.settings(directory);assertFalse(new TencentWeDriveGateway(off,Clock.systemUTC(),client).configured());assertThrows(ApiException.class,()->new TencentWeDriveGateway(off,Clock.systemUTC(),client).upload(directory.resolve("none"),"x",1,"x"));Path p=directory.resolve("drift");Files.write(p,new byte[]{1});assertThrows(SafeWeDriveHttp.Failure.class,()->new TencentWeDriveGateway(configured(),Clock.systemUTC(),client).upload(p,"x",1,FileStoreTest.hash(new byte[]{2})));verifyNoInteractions(client);
    }
    @Test void blankDedicatedSecretUsesExistingApplicationSecretWithoutEnablingWeDrive(){FileSettings settings=new FileSettings(new MockEnvironment().withProperty("WECOM_WEDRIVE_SECRET",""),OAuthStateStoreTest.settings());assertEquals(OAuthStateStoreTest.settings().wecom().secret(),settings.secret());assertFalse(settings.enabled());assertEquals("FileSettings[redacted]",settings.toString());}
}
