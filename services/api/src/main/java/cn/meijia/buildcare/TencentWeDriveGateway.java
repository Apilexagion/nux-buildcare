package cn.meijia.buildcare;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "NAS_PERSISTENCE_ENABLED", havingValue = "false", matchIfMissing = true)
public class TencentWeDriveGateway implements WeDriveGateway {
    private final FileSettings settings;private final Clock clock;private final SafeWeDriveHttp http;
    private String cachedToken;private Instant tokenExpiry=Instant.EPOCH;
    @Autowired public TencentWeDriveGateway(FileSettings settings,P0Settings p0,Clock clock){this(settings,clock,TencentOAuthGateway.createClient(p0));}
    TencentWeDriveGateway(FileSettings settings,Clock clock,HttpClient client){this.settings=settings;this.clock=clock;http=new SafeWeDriveHttp(client);}
    @Override public boolean configured(){return settings.enabled()&&P0Settings.present(settings.corpId())&&P0Settings.present(settings.secret())&&P0Settings.present(settings.spaceId())&&P0Settings.present(settings.folderId())&&settings.downloadHostsValid();}
    private void requireConfiguration(){if(!configured())throw new ApiException(503,"WEDRIVE_NOT_CONFIGURED","微盘尚未配置或启用，本地上传已保留但不能正式提交");}
    private synchronized String token(){
        if(cachedToken!=null&&tokenExpiry.isAfter(clock.instant()))return cachedToken;
        JsonObject r=http.token(settings.corpId(),settings.secret());String token=SafeWeDriveHttp.text(r,"access_token",4096);
        int seconds=r.has("expires_in")?r.get("expires_in").getAsInt():7200;if(seconds<1)throw new SafeWeDriveHttp.Failure("WEDRIVE_TOKEN_INVALID");
        cachedToken=token;tokenExpiry=clock.instant().plusSeconds(Math.max(1,Math.min(seconds,7200)-120));return cachedToken;
    }
    @Override public String upload(Path source,String name,long bytes,String sha256){
        requireConfiguration();
        try{
            WeDriveSha1.Manifest manifest=WeDriveSha1.manifest(source);if(manifest.bytes()!=bytes||!manifest.sha256().equals(sha256))throw new SafeWeDriveHttp.Failure("FILE_SOURCE_CHANGED");
            JsonObject init=new JsonObject();init.addProperty("spaceid",settings.spaceId());init.addProperty("fatherid",settings.folderId());init.addProperty("file_name",name);init.addProperty("size",bytes);init.addProperty("skip_push_card",true);
            JsonArray hashes=new JsonArray();manifest.blocks().forEach(hashes::add);init.add("block_sha",hashes);
            JsonObject result=http.post("file_upload_init",token(),init);
            if(!result.has("hit_exist")||!result.get("hit_exist").isJsonPrimitive()||!result.getAsJsonPrimitive("hit_exist").isBoolean())throw new SafeWeDriveHttp.Failure("WEDRIVE_INVALID_RESPONSE");
            String id;
            if(result.get("hit_exist").getAsBoolean())id=SafeWeDriveHttp.text(result,"fileid",512);
            else{
                String key=SafeWeDriveHttp.text(result,"upload_key",4096);
                try(InputStream in=Files.newInputStream(source,LinkOption.NOFOLLOW_LINKS)){
                    for(int i=0;i<manifest.blocks().size();i++){int expected=(int)Math.min(WeDriveSha1.BLOCK,bytes-(long)i*WeDriveSha1.BLOCK);byte[] block=in.readNBytes(expected);if(block.length!=expected)throw new SafeWeDriveHttp.Failure("FILE_SOURCE_CHANGED");
                        JsonObject part=new JsonObject();part.addProperty("upload_key",key);part.addProperty("index",i+1);part.addProperty("file_base64_content",Base64.getEncoder().encodeToString(block));http.post("file_upload_part",token(),part);}
                    if(in.read()!=-1)throw new SafeWeDriveHttp.Failure("FILE_SOURCE_CHANGED");
                }
                JsonObject finish=new JsonObject();finish.addProperty("upload_key",key);id=SafeWeDriveHttp.text(http.post("file_upload_finish",token(),finish),"fileid",512);
            }
            if(Files.size(source)!=bytes||!FileStore.sha256(source).equals(sha256))throw new SafeWeDriveHttp.Failure("FILE_SOURCE_CHANGED");return id;
        }catch(IOException ex){throw new SafeWeDriveHttp.Failure("FILE_SOURCE_UNAVAILABLE");}
    }
    @Override public void verify(String remoteId,long bytes,String sha256){requireConfiguration();JsonObject request=new JsonObject();request.addProperty("fileid",remoteId);http.verify(http.post("file_download",token(),request),settings.downloadHosts(),bytes,sha256);}
    @Override public <T>T download(String remoteId,long bytes,String sha256,DownloadReader<T> reader){
        requireConfiguration();SafeWeDriveHttp.downloadExpectation(bytes,sha256,reader);
        if(remoteId==null||remoteId.isBlank()||remoteId.length()>512||remoteId.chars().anyMatch(Character::isISOControl))throw new SafeWeDriveHttp.Failure("WEDRIVE_REMOTE_ID_INVALID");
        JsonObject request=new JsonObject();request.addProperty("fileid",remoteId);
        return http.download(http.post("file_download",token(),request),settings.downloadHosts(),bytes,sha256,reader);
    }
    @Override public String toString(){return "TencentWeDriveGateway[redacted]";}
}
