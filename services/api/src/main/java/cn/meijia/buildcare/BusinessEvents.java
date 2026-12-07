package cn.meijia.buildcare;

import java.util.Map;

/** 和业务同事务记录事件及待办；记录成功不代表外部通知已发送。 */
public interface BusinessEvents {
    void publish(String eventType, String projectId, String resourceType, String resourceId,
            String actorId, String responsibleId, String initiatorId);
    Map<String, Object> transfer(String projectId, String oldManagerId, String newManagerId,
            String actorId, String reason);
}
