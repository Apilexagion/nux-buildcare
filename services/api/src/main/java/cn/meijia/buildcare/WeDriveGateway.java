package cn.meijia.buildcare;

import java.nio.file.Path;

/** 测试通过替身验证协议，真实实现从不以本地落盘替代微盘成功。 */
public interface WeDriveGateway {
    boolean configured();
    String upload(Path source,String remoteName,long bytes,String sha256);
    void verify(String remoteId,long bytes,String sha256);
}
