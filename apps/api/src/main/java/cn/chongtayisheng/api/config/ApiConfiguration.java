package cn.chongtayisheng.api.config;

import cn.chongtayisheng.common.id.UuidV7Generator;
import cn.chongtayisheng.memorial.application.MemorialApplicationService;
import cn.chongtayisheng.memorial.application.MemorialRepository;
import cn.chongtayisheng.api.auth.AuthProperties;
import cn.chongtayisheng.api.memorial.StorageProperties;
import cn.chongtayisheng.api.memorial.ShareProperties;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({AuthProperties.class, StorageProperties.class, ShareProperties.class})
public class ApiConfiguration {
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    UuidV7Generator idGenerator() {
        return new UuidV7Generator();
    }

    @Bean
    MemorialApplicationService memorialApplicationService(
            MemorialRepository repository,
            UuidV7Generator idGenerator,
            Clock clock) {
        return new MemorialApplicationService(repository, idGenerator, clock);
    }
}
