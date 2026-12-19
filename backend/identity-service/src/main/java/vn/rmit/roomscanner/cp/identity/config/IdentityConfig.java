package vn.rmit.roomscanner.cp.identity.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.LoginAttemptRepository;
import vn.rmit.roomscanner.cp.identity.repository.LoginRepository;
import vn.rmit.roomscanner.cp.identity.repository.RoutingCacheRepository;
import vn.rmit.roomscanner.cp.identity.service.AccessTokens;
import vn.rmit.roomscanner.cp.identity.service.RouteRecovery;

@Configuration
@EnableScheduling   // MigrationSweep (M2-22)
@EnableConfigurationProperties({IdentitySettings.class, SessionSettings.class, GoogleSettings.class,
        CloudinarySettings.class})
public class IdentityConfig {
    @Bean
    PasswordEncoder passwordEncoder(){
        return new BCryptPasswordEncoder();
    }

}
