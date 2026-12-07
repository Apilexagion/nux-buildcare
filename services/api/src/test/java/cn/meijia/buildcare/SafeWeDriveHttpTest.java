package cn.meijia.buildcare;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.google.gson.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;

class SafeWeDriveHttpTest {
    @SuppressWarnings({"unchecked","rawtypes"})
    static HttpResponse<InputStream> response(int status,byte[] bytes){HttpResponse response=mock(HttpResponse.class);when(response.statusCode()).thenReturn(status);when(response.body()).thenReturn(new ByteArrayInputStream(bytes));return response;}
    static JsonObject credentials(String url,String name,String value){JsonObject o=new JsonObject();o.addProperty("download_url",url);o.addProperty("cookie_name",name);o.addProperty("cookie_value",value);return o;}
    @Test void exactHostHttpsPortAndCookieBoundariesRejectBeforeRequest()throws Exception{
        HttpClient client=mock(HttpClient.class);SafeWeDriveHttp http=new SafeWeDriveHttp(client);List<String> hosts=List.of("download.example.test");
        for(String url:List.of("http://download.example.test/a","https://download.example.test.evil/a","https://download.example.test:444/a","https://user@download.example.test/a","https://127.0.0.1/a","https://download.example.test/a#x","https://bad..example.test/a","file:///tmp/a"))assertThrows(SafeWeDriveHttp.Failure.class,()->SafeWeDriveHttp.downloadUri(url,hosts),url);
        assertEquals(URI.create("https://download.example.test/a?q=opaque"),SafeWeDriveHttp.downloadUri("https://download.example.test/a?q=opaque",hosts));
        assertThrows(SafeWeDriveHttp.Failure.class,()->http.verify(credentials("https://download.example.test/a","token","secret;other=x"),hosts,1,"x"));assertThrows(SafeWeDriveHttp.Failure.class,()->http.verify(credentials("https://download.example.test/a","bad\r\nname","x"),hosts,1,"x"));verifyNoInteractions(client);
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void controlPlaneUsesOnlyFixedOperationsAndSanitizesPlatformErrors()throws Exception{
        HttpClient client=mock(HttpClient.class);when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(i->response(200,"{\"errcode\":40001,\"errmsg\":\"secret-must-not-escape\"}".getBytes(StandardCharsets.UTF_8)));
        SafeWeDriveHttp http=new SafeWeDriveHttp(client);assertThrows(SafeWeDriveHttp.Failure.class,()->http.post("../../evil","secret",new JsonObject()));SafeWeDriveHttp.Failure ex=assertThrows(SafeWeDriveHttp.Failure.class,()->http.post("file_download","fixture-token",new JsonObject()));assertEquals("WEDRIVE_PLATFORM_FAILED",ex.getMessage());assertNull(ex.getCause());
        var captor=org.mockito.ArgumentCaptor.forClass(HttpRequest.class);verify(client).send(captor.capture(),any(HttpResponse.BodyHandler.class));assertEquals("qyapi.weixin.qq.com",captor.getValue().uri().getHost());assertEquals("/cgi-bin/wedrive/file_download",captor.getValue().uri().getPath());assertEquals("POST",captor.getValue().method());
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void boundedJsonAndMalformedTypesFailClosed()throws Exception{
        for(byte[] bytes:List.of(new byte[65537],"[]".getBytes(),"{\"errcode\":\"0\"}".getBytes(),"{\"errcode\":0.1}".getBytes(),"{\"errcode\":0,\"fileid\":7}".getBytes())){
            HttpClient client=mock(HttpClient.class);when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(i->response(200,bytes));SafeWeDriveHttp http=new SafeWeDriveHttp(client);
            assertThrows(SafeWeDriveHttp.Failure.class,()->SafeWeDriveHttp.text(http.post("file_upload_finish","x",new JsonObject()),"fileid",512));
        }
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void actualReadbackRequiresSizeAndShaAndNeverFollowsRedirect()throws Exception{
        byte[] data={1,2,3};JsonObject credentials=credentials("https://download.example.test/file","auth","fixture");List<String> hosts=List.of("download.example.test");
        for(int status:List.of(200,302)){HttpClient client=mock(HttpClient.class);when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenAnswer(i->response(status,data));SafeWeDriveHttp http=new SafeWeDriveHttp(client);
            if(status==200){http.verify(credentials,hosts,3,FileStoreTest.hash(data));assertThrows(SafeWeDriveHttp.Failure.class,()->http.verify(credentials,hosts,2,FileStoreTest.hash(data)));assertThrows(SafeWeDriveHttp.Failure.class,()->http.verify(credentials,hosts,3,FileStoreTest.hash(new byte[3])));}else assertThrows(SafeWeDriveHttp.Failure.class,()->http.verify(credentials,hosts,3,FileStoreTest.hash(data)));
            verify(client,atLeastOnce()).send(argThat((HttpRequest r)->r.uri().getHost().equals("download.example.test")&&r.headers().firstValue("Cookie").orElse("").equals("auth=fixture")),any(HttpResponse.BodyHandler.class));
        }
    }
    @SuppressWarnings({"unchecked","rawtypes"})
    @Test void timeoutDoesNotLeakRequestOrTriggerImplicitRetry()throws Exception{
        HttpClient client=mock(HttpClient.class);when(client.send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class))).thenThrow(new HttpTimeoutException("secret-url-cookie"));SafeWeDriveHttp.Failure ex=assertThrows(SafeWeDriveHttp.Failure.class,()->new SafeWeDriveHttp(client).post("file_upload_part","secret",new JsonObject()));assertFalse(ex.getMessage().contains("secret"));assertNull(ex.getCause());verify(client,times(1)).send(any(HttpRequest.class),any(HttpResponse.BodyHandler.class));
    }
    @Test void configuredHostsMustBeLiteralDnsNames(){for(String host:List.of("*.example.test","https://example.test","example.test:443","127.0.0.1","bad..test","a-.example",".example.test"))assertFalse(FileSettings.downloadHostValid(host),host);assertTrue(FileSettings.downloadHostValid("download.example.test"));}
}
