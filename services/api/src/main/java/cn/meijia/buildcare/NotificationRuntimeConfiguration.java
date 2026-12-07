package cn.meijia.buildcare;

import org.springframework.context.annotation.*;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
class NotificationRuntimeConfiguration {
    NotificationRuntimeConfiguration(NotificationSettings settings){settings.validateEnabled();}
    @Bean(name="notificationScheduler",destroyMethod="shutdown") TaskScheduler notificationScheduler(){ThreadPoolTaskScheduler value=new ThreadPoolTaskScheduler();value.setPoolSize(1);value.setThreadNamePrefix("buildcare-notifications-");value.setWaitForTasksToCompleteOnShutdown(false);return value;}
}
