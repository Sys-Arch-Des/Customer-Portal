package vn.rmit.roomscanner.cp.notification.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@EnableScheduling   // EmailDelivery
@EnableConfigurationProperties(EmailSettings.class)
public class EmailConfig {
}