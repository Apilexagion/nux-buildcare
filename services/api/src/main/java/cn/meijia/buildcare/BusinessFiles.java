package cn.meijia.buildcare;

import java.util.List;

/** 业务只使用内部文件ID；关联必须位于业务事务内，不能把暂存当作安全持久化。 */
public interface BusinessFiles {
    record FileView(String id, String fileName, String mediaType, long bytes, String sha256,
            String state, String originalUrl, String thumbnailUrl, String previewUrl) {}
    List<FileView> associate(AuthService.AuthContext context, String projectId, String resourceType,
            String resourceId, String purpose, List<String> fileIds);
    /** 超管修订保留同一业务既有证据；实现必须重新核验真实身份和精确关联。 */
    default List<FileView> retain(AuthService.AuthContext context, String projectId, String resourceType,
            String resourceId, String purpose, List<String> fileIds) {
        throw new ApiException(403, "FILE_RETAIN_FORBIDDEN", "当前文件实现不允许保留既有证据");
    }
    List<FileView> describe(AuthService.AuthContext context, List<String> fileIds);
}
