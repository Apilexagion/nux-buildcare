package cn.meijia.buildcare;

import com.google.gson.*;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 单收件人固定官方端点。网络写入无论何处失败均视为结果不确定，不自动再POST。 */
@Component
final class TencentNotificationGateway implements NotificationGateway {
    private final NotificationSettings settings;
    private final HttpClient http;
    private final Clock clock;
    private String token;
    private Instant expiresAt=Instant.EPOCH;
    @Autowired TencentNotificationGateway(NotificationSettings settings,P0Settings p0,Clock clock) {
        this(settings,clock,TencentOAuthGateway.createClient(p0));
    }
    TencentNotificationGateway(NotificationSettings settings,Clock clock,HttpClient http) { this.settings=settings;this.clock=clock;this.http=http; }
    @Override public Prepared prepare() {
        settings.validateEnabled();
        if(!settings.enabled())throw new PreparationFailure();
        String accessToken=accessToken();
        return delivery->send(accessToken,delivery);
    }
    private synchronized String accessToken() {
        if(token!=null&&expiresAt.isAfter(clock.instant()))return token;
        try {
            HttpRequest request=HttpRequest.newBuilder(URI.create("https://qyapi.weixin.qq.com/cgi-bin/gettoken?corpid="+TencentOAuthGateway.encode(settings.corpId())+"&corpsecret="+TencentOAuthGateway.encode(settings.secret())))
                    .timeout(Duration.ofSeconds(10)).header("Accept","application/json").GET().build();
            JsonObject json=exchange(request);
            Integer error=integer(json,"errcode");
            if(json.has("errcode")&&(error==null||error!=0))throw new PreparationFailure();
            String value=string(json,"access_token");Integer seconds=integer(json,"expires_in");
            if(value==null||value.isBlank()||value.length()>4096||controls(value)||seconds==null||seconds<1||seconds>7200)throw new PreparationFailure();
            token=value;expiresAt=clock.instant().plusSeconds(Math.max(1,seconds-Math.min(120,seconds/2)));
            return value;
        } catch(InterruptedException failure) { Thread.currentThread().interrupt();throw new PreparationFailure(); }
        catch(IOException|RuntimeException failure) { throw new PreparationFailure(); }
    }
    private Outcome send(String accessToken,Delivery delivery) {
        if(delivery==null||delivery.externalUserId()==null||!delivery.externalUserId().matches("[A-Za-z0-9_.@-]{1,256}")||"@all".equalsIgnoreCase(delivery.externalUserId())
                ||delivery.summary()==null||delivery.summary().length()>500||controls(delivery.summary())||!safePath(delivery.path()))
            return Outcome.failed("DELIVERY_PAYLOAD_INVALID");
        JsonObject card=new JsonObject();card.addProperty("title","工程整改与售后");card.addProperty("description",delivery.summary());
        card.addProperty("url",settings.origin()+delivery.path());card.addProperty("btntxt","登录查看");
        JsonObject payload=new JsonObject();payload.addProperty("touser",delivery.externalUserId());payload.addProperty("msgtype","textcard");
        payload.addProperty("agentid",Long.parseLong(settings.agentId()));payload.add("textcard",card);
        payload.addProperty("enable_duplicate_check",1);payload.addProperty("duplicate_check_interval",14400);
        try {
            HttpRequest request=HttpRequest.newBuilder(URI.create("https://qyapi.weixin.qq.com/cgi-bin/message/send?access_token="+TencentOAuthGateway.encode(accessToken)))
                    .timeout(Duration.ofSeconds(10)).header("Accept","application/json").header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toString(),StandardCharsets.UTF_8)).build();
            JsonObject json=exchange(request);Integer error=integer(json,"errcode");
            if(error==null)return Outcome.unknown("PLATFORM_RESPONSE_INVALID");
            if(error==45009)return Outcome.limited();
            if(error!=0){if(error==40014||error==42001)invalidateToken();return Outcome.failed("PLATFORM_REJECTED");}
            for(String key:new String[]{"invaliduser","invalidparty","invalidtag","unlicenseduser"}) {
                if(json.has(key)&&!json.get(key).isJsonNull()) {
                    String invalid=string(json,key);
                    if(invalid==null)return Outcome.unknown("PLATFORM_RESPONSE_INVALID");
                    if(!invalid.isBlank())return Outcome.failed("RECIPIENT_REJECTED");
                }
            }
            String messageId=string(json,"msgid");
            if(messageId==null||messageId.isBlank()||messageId.length()>256||controls(messageId))return Outcome.unknown("PLATFORM_ACK_MISSING");
            return Outcome.sent(messageId);
        }catch(InterruptedException failure){Thread.currentThread().interrupt();return Outcome.unknown("SEND_INTERRUPTED");}
        catch(IOException|RuntimeException failure){return Outcome.unknown("SEND_OUTCOME_UNKNOWN");}
    }
    private JsonObject exchange(HttpRequest request)throws IOException,InterruptedException {
        return SafeWeDriveHttp.exchange(http,request,(response,body)->{
            if(response.statusCode()!=200)throw new IOException("UPSTREAM_HTTP_STATUS");
            byte[] bytes=body.readNBytes(65537);
            if(bytes.length>65536)throw new IOException("UPSTREAM_BODY_LIMIT");
            JsonElement root=JsonParser.parseString(new String(bytes,StandardCharsets.UTF_8));
            if(!root.isJsonObject())throw new IOException("UPSTREAM_RESPONSE_INVALID");
            return root.getAsJsonObject();
        });
    }
    private synchronized void invalidateToken(){token=null;expiresAt=Instant.EPOCH;}
    static boolean safePath(String path) { return path!=null&&(path.equals("/todos")||path.matches("/(?:projects|rectifications|aftersales|aftersale-review-center|hidden-records)/[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")); }
    private static boolean controls(String value){return value.chars().anyMatch(c->c<32||c==127);}
    private static String string(JsonObject value,String key){JsonElement e=value.get(key);return e!=null&&e.isJsonPrimitive()&&e.getAsJsonPrimitive().isString()?e.getAsString():null;}
    private static Integer integer(JsonObject value,String key){try{JsonElement e=value.get(key);if(e==null||!e.isJsonPrimitive()||!e.getAsJsonPrimitive().isNumber()||!e.toString().matches("-?[0-9]{1,10}"))return null;return e.getAsBigDecimal().intValueExact();}catch(RuntimeException failure){return null;}}
}
