package cn.meijia.buildcare;

import java.io.IOException;
import java.util.Optional;

/** 回执只能来自可信内部NAS适配器；不能暴露为客户端自报成功的API。 */
public interface FileArchiveTarget {
    Optional<NasArchiveStore.ArchiveReceipt> recover(FileArchiveCoordinator.ArchiveObject object)throws IOException;
    NasArchiveStore.ArchiveReceipt archive(FileArchiveCoordinator.ArchiveObject object,FileArchiveSources source)throws IOException;
}
