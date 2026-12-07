package cn.meijia.buildcare;

import java.nio.file.Path;
import java.io.IOException;
import java.io.InputStream;

/** 测试通过替身验证协议，真实实现从不以本地落盘替代微盘成功。 */
public interface WeDriveGateway {
    @FunctionalInterface interface DownloadReader<T> { T read(InputStream body)throws IOException; }
    boolean configured();
    String upload(Path source,String remoteName,long bytes,String sha256);
    void verify(String remoteId,long bytes,String sha256);
    /** 仅在回调生命周期内有效，必须同步读到EOF；默认失败，不提供直连或本地成功回退。 */
    default <T>T download(String remoteId,long bytes,String sha256,DownloadReader<T> reader){
        throw new ApiException(503,"WEDRIVE_DOWNLOAD_UNAVAILABLE","当前微盘实现未提供受控原件下载");
    }
}
