package cn.meijia.buildcare;

import java.io.IOException;
import java.util.List;

/** 只允许内部服务提供权威源；不接收客户端路径、URL、原文件名或自报摘要。 */
public interface FileArchiveSources {
    record Derivative(String variant,long bytes,String sha256) {}
    List<Derivative> derivatives(String fileId)throws IOException;
    <T>T read(FileArchiveCoordinator.ArchiveObject object,WeDriveGateway.DownloadReader<T> reader)throws IOException;
}
