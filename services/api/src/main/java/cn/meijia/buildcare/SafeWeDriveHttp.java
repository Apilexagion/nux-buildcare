package cn.meijia.buildcare;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** 固定官方控制面、严格下载host/Cookie边界，不传播含凭据的URL或异常cause。 */
final class SafeWeDriveHttp {
    private static final ScheduledThreadPoolExecutor DEADLINES=deadlineExecutor();
    static final class Failure extends RuntimeException {
        final String code;
        Failure(String code){super(code,null,false,false);this.code=code;}
    }
    private final HttpClient client;
    SafeWeDriveHttp(HttpClient client){this.client=client;}
    private static ScheduledThreadPoolExecutor deadlineExecutor(){
        ScheduledThreadPoolExecutor executor=new ScheduledThreadPoolExecutor(1,task->{Thread thread=new Thread(task,"buildcare-wedrive-deadline");thread.setDaemon(true);return thread;});
        executor.setRemoveOnCancelPolicy(true);executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);executor.setKeepAliveTime(30,TimeUnit.SECONDS);executor.allowCoreThreadTimeOut(true);return executor;
    }
    @FunctionalInterface interface ResponseReader<T>{T read(HttpResponse<InputStream> response,InputStream body)throws IOException;}
    /** ofInputStream只等待响应头；独立绝对期限覆盖send及完整读体，不被慢滴流重置。 */
    static <T>T exchange(HttpClient client,HttpRequest request,ResponseReader<T> reader)throws IOException,InterruptedException{
        Duration budget=request.timeout().orElseThrow(()->new IllegalArgumentException("WEDRIVE_DEADLINE_REQUIRED"));
        try(BodyDeadline deadline=new BodyDeadline(budget)){
            HttpResponse<InputStream> response=client.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(InputStream body=response.body()){
                deadline.attach(body);
                try{T result=reader.read(response,body);deadline.check();return result;}
                catch(IOException ex){deadline.check();throw ex;}
            }
        }
    }
    private static final class BodyDeadline implements AutoCloseable{
        private final AtomicBoolean expired=new AtomicBoolean();
        private final AtomicReference<InputStream> body=new AtomicReference<>();
        private final long end;
        private final ScheduledFuture<?> alarm;
        BodyDeadline(Duration budget){long nanos=budget.toNanos();end=System.nanoTime()+nanos;alarm=DEADLINES.schedule(this::expire,nanos,TimeUnit.NANOSECONDS);}
        private void expire(){expired.set(true);InputStream current=body.get();if(current!=null)try{current.close();}catch(IOException ignored){}}
        void attach(InputStream stream)throws HttpTimeoutException{body.set(stream);check();}
        void check()throws HttpTimeoutException{if(expired.get()||System.nanoTime()-end>=0){expire();throw new HttpTimeoutException("WEDRIVE_RESPONSE_DEADLINE");}}
        @Override public void close(){alarm.cancel(false);body.set(null);}
    }
    JsonObject token(String corp,String secret){return request("https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid="+TencentOAuthGateway.encode(corp)+"&corpsecret="+TencentOAuthGateway.encode(secret),null,false);}
    JsonObject post(String operation,String token,JsonObject body){
        if(!List.of("file_upload_init","file_upload_part","file_upload_finish","file_download").contains(operation))throw new Failure("WEDRIVE_OPERATION_FORBIDDEN");
        return request("https://qyapi.weixin.qq.com/cgi-bin/wedrive/"+operation+"?access_token="+TencentOAuthGateway.encode(token),body,true);
    }
    private JsonObject request(String uri,JsonObject body,boolean requireCode){
        try{
            HttpRequest.Builder b=HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofSeconds(body==null?15:120)).header("Accept","application/json");
            if(body==null)b.GET();else b.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(body.toString(),StandardCharsets.UTF_8));
            return exchange(client,b.build(),(r,in)->{
                if(r.statusCode()!=200)throw new Failure("WEDRIVE_HTTP_FAILED");byte[] bytes=in.readNBytes(65537);if(bytes.length>65536)throw new Failure("WEDRIVE_RESPONSE_TOO_LARGE");
                JsonObject value=JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8)).getAsJsonObject();
                if(requireCode&&!value.has("errcode"))throw new Failure("WEDRIVE_INVALID_RESPONSE");
                if(value.has("errcode")&&(!value.get("errcode").isJsonPrimitive()||!value.getAsJsonPrimitive("errcode").isNumber()||!"0".equals(value.get("errcode").getAsString())))throw new Failure("WEDRIVE_PLATFORM_FAILED");
                return value;
            });
        }catch(InterruptedException ex){Thread.currentThread().interrupt();throw new Failure("WEDRIVE_INTERRUPTED");}
        catch(IOException|IllegalArgumentException|IllegalStateException|com.google.gson.JsonParseException|UnsupportedOperationException ex){throw new Failure("WEDRIVE_TRANSPORT_OR_RESPONSE_FAILED");}
    }
    static URI downloadUri(String raw,List<String> allowed){
        try{
            if(raw==null||raw.length()>8192)throw new IllegalArgumentException();URI u=URI.create(raw);String h=u.getHost();
            if(!"https".equalsIgnoreCase(u.getScheme())||h==null||u.getUserInfo()!=null||u.getFragment()!=null||(u.getPort()!=-1&&u.getPort()!=443)||!FileSettings.downloadHostValid(h.toLowerCase(Locale.ROOT))||!allowed.contains(h.toLowerCase(Locale.ROOT)))throw new IllegalArgumentException();
            return u;
        }catch(IllegalArgumentException ex){throw new Failure("WEDRIVE_DOWNLOAD_HOST_REJECTED");}
    }
    void verify(JsonObject credentials,List<String> hosts,long expected,String expectedSha){
        try{
            URI uri=downloadUri(text(credentials,"download_url",8192),hosts);String name=text(credentials,"cookie_name",128),cookie=text(credentials,"cookie_value",4096);
            if(!name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+")||cookie.chars().anyMatch(c->c<=32||c>=127||c==';'||c==','||c=='\"'||c=='\\'))throw new Failure("WEDRIVE_DOWNLOAD_COOKIE_REJECTED");
            HttpRequest request=HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(180)).header("Cookie",name+"="+cookie).GET().build();
            exchange(client,request,(response,in)->{
                if(response.statusCode()!=200)throw new Failure("WEDRIVE_DOWNLOAD_FAILED");MessageDigest hash=FileStore.digest();long total=0;byte[] b=new byte[65536];int n;
                while((n=in.read(b))!=-1){total+=n;if(total>expected)throw new Failure("WEDRIVE_READBACK_MISMATCH");hash.update(b,0,n);}
                if(total!=expected||!FileStore.hex(hash.digest()).equals(expectedSha))throw new Failure("WEDRIVE_READBACK_MISMATCH");
                return null;
            });
        }catch(InterruptedException ex){Thread.currentThread().interrupt();throw new Failure("WEDRIVE_INTERRUPTED");}
        catch(IOException|IllegalArgumentException|IllegalStateException|com.google.gson.JsonParseException|UnsupportedOperationException ex){throw new Failure("WEDRIVE_DOWNLOAD_FAILED");}
    }
    static String text(JsonObject value,String field,int max){
        if(!value.has(field)||!value.get(field).isJsonPrimitive()||!value.getAsJsonPrimitive(field).isString())throw new Failure("WEDRIVE_INVALID_RESPONSE");String s=value.get(field).getAsString();
        if(s.isBlank()||s.length()>max||s.chars().anyMatch(Character::isISOControl))throw new Failure("WEDRIVE_INVALID_RESPONSE");return s;
    }
}
