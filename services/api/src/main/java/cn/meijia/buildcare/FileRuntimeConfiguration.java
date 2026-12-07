package cn.meijia.buildcare;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@EnableScheduling
class FileRuntimeConfiguration {
    @Bean(name="fileScheduler",destroyMethod="shutdown") TaskScheduler fileScheduler(){ThreadPoolTaskScheduler scheduler=new ThreadPoolTaskScheduler();scheduler.setPoolSize(1);scheduler.setThreadNamePrefix("buildcare-files-");scheduler.setWaitForTasksToCompleteOnShutdown(false);return scheduler;}
}
