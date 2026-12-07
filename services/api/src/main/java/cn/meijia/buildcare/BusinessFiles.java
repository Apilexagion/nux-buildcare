package cn.meijia.buildcare;

import java.util.List;

/** 业务只使用内部文件ID；关联必须位于业务事务内，不能把暂存当作安全持久化。 */
public interface BusinessFiles {
    record FileView(String id, String fileName, String mediaType, long bytes, String sha256,
            String state, String originalUrl, String thumbnailUrl, String previewUrl) {}
    List<FileView> associate(AuthService.AuthContext context, String projectId, String resourceType,
            String resourceId, String purpose, List<String> fileIds);
    List<FileView> describe(AuthService.AuthContext context, List<String> fileIds);
}
