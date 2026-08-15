package com.pickeat.backend.restaurant.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pickeat.backend.global.ratelimit.ExternalApiRateLimiter;
import com.pickeat.backend.global.ratelimit.KakaoSearchRateLimitProperties;
import com.pickeat.backend.global.ratelimit.KakaoSearchRateLimiterConfig;
import com.pickeat.backend.restaurant.application.RestaurantSearchClient;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;

/**
 * RateLimiter가 쓰는 Redis 커넥션이 부팅 시점에 열리지 않는지 검증한다.
 * 여기서 커넥션을 열어버리면 Redis 장애가 곧 애플리케이션 기동 실패가 되어,
 * 런타임의 fail-open 정책과 앞뒤가 맞지 않게 된다.
 */
@SpringBootTest(
        classes = {
                KakaoMapClientConfig.class,
                KakaoSearchRateLimiterConfig.class,
                KakaoMapClientConfigTest.TestBeans.class
        },
        properties = {
                "external.kakao.map.baseUrl=https://dapi.kakao.com",
                "external.kakao.map.restApiKey=test-key",
                "external.kakao.map.readTimeout=10000",
                "external.kakao.map.connectTimeout=3000",
                "pickeat.ratelimit.kakao-search.daily-quota=100000",
                "pickeat.ratelimit.kakao-search.burst-capacity=40",
                "pickeat.ratelimit.kakao-search.max-wait=300ms",
                "pickeat.ratelimit.kakao-search.expire-after=2d",
                // 아무도 듣고 있지 않은 포트. 커넥션을 열려고 하면 즉시 실패한다.
                "spring.data.redis.host=127.0.0.1",
                "spring.data.redis.port=1"
        }
)
@ActiveProfiles("local")
@DisplayName("카카오 검색 클라이언트 설정")
class KakaoMapClientConfigTest {

    @Autowired
    private RestaurantSearchClient kakaoRestaurantSearchClient;

    // 필드로 주입받으면 그 자체가 지연 초기화를 깨뜨리므로, 필요한 시점에 컨텍스트에서 직접 꺼낸다.
    @Autowired
    private ApplicationContext applicationContext;

    @Test
    void Redis에_연결할_수_없어도_검색_클라이언트가_생성된다() {
        assertThat(kakaoRestaurantSearchClient).isInstanceOf(RateLimitedRestaurantSearchClient.class);
    }

    @Test
    void Redis_연결_실패는_지연_초기화_시점에_RuntimeException으로_드러난다() {
        // 데코레이터는 RuntimeException을 잡아 fail-open 한다.
        // 지연 초기화 실패가 Error나 checked 예외로 새어 나오면 그 정책이 동작하지 않으므로 예외 종류를 고정해 둔다.
        assertThatThrownBy(() -> applicationContext.getBean(ExternalApiRateLimiter.class))
                .isInstanceOf(RuntimeException.class);
    }

    @TestConfiguration
    @EnableConfigurationProperties({KakaoMapApiProperties.class, KakaoSearchRateLimitProperties.class})
    static class TestBeans {

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }

        @Bean
        MeterRegistry meterRegistry() {
            return new SimpleMeterRegistry();
        }
    }
}
