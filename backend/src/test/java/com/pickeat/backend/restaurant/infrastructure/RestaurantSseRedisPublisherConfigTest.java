package com.pickeat.backend.restaurant.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

@DisplayName("SSE Redis 발행 클라이언트 설정")
class RestaurantSseRedisPublisherConfigTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RedisAutoConfiguration.class))
            .withUserConfiguration(RestaurantSseRedisPublisherConfig.class)
            .withPropertyValues("pickeat.redis.channel=pickeat:updated");

    @Test
    void 운영_프로파일에서는_발행_클라이언트가_등록된다() {
        // when & then
        contextRunner.withPropertyValues("spring.profiles.active=prod")
                .run(context -> assertThat(context).hasSingleBean(RestaurantSseRedisPublisher.class));
    }

    @Test
    void 부하테스트_프로파일에서는_발행_클라이언트가_등록되지_않는다() {
        // when & then
        contextRunner.withPropertyValues("spring.profiles.active=stress")
                .run(context -> assertThat(context).doesNotHaveBean(RestaurantSseRedisPublisher.class));
    }
}
