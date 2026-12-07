package cn.meijia.buildcare;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(P0Settings.class)
public class P0Application {
    public static void main(String[] args) { SpringApplication.run(P0Application.class, args); }
}
