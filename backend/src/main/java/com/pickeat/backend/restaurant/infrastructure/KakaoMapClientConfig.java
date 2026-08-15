package com.pickeat.backend.restaurant.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pickeat.backend.global.ratelimit.ExternalApiRateLimiter;
import com.pickeat.backend.restaurant.application.RestaurantSearchClient;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Profile({"local", "dev", "prod"})
@Configuration
@RequiredArgsConstructor
public class KakaoMapClientConfig {

    private final ObjectMapper objectMapper;

    /**
     * RateLimiter는 @Lazy로 주입받는다.
     * Redis 커넥션을 여는 시점이 부팅 시점이 되면, Redis 장애가 곧 애플리케이션 기동 실패가 된다.
     * 런타임에는 저장소 접근 실패를 fail-open으로 처리하기로 했으므로 부팅만 더 엄격할 이유가 없다.
     */
    @Bean
    public RestaurantSearchClient kakaoRestaurantSearchClient(
            KakaoMapApiProperties properties,
            @Lazy ExternalApiRateLimiter kakaoSearchRateLimiter,
            MeterRegistry meterRegistry
    ) {
        RestClient restClient = RestClient.builder()
                .requestFactory(requestFactory(properties))
                .baseUrl(properties.getBaseUrl())
                .defaultHeader("Authorization", "KakaoAK " + properties.getRestApiKey())
                .defaultHeader("Content-Type", "application/json")
                .build();

        return new RateLimitedRestaurantSearchClient(
                new KakaoRestaurantSearchClient(restClient, objectMapper),
                kakaoSearchRateLimiter,
                meterRegistry
        );
    }

    /**
     * 기존의 SimpleClientHttpRequestFactory(HttpURLConnection)는 응답 대기를 synchronized 구간 안에서 하기 때문에,
     * 호출자가 가상 스레드면 캐리어 스레드에 pin 된다(JDK 21). 카테고리를 동시에 호출해도 실제 병렬도가 코어 수로 묶인다.
     * java.net.http.HttpClient는 대기 중 스레드를 park 하므로 pin 되지 않는다.
     */
    private ClientHttpRequestFactory requestFactory(KakaoMapApiProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                // HTTP/1.1을 명시한다. java.net.http.HttpClient의 기본값은 HTTP/2인데,
                // HTTP/2는 한 커넥션에 모든 요청을 스트림으로 몰아넣어 서버의 max-concurrent-streams에 걸린다.
                // 카테고리를 동시에 부르는 팬아웃에서는 이 한계에 쉽게 도달해
                // "too many concurrent streams"로 호출이 무더기로 실패한다(부하 테스트에서 관측).
                // HTTP/1.1은 커넥션 풀로 동시 호출을 처리하므로 팬아웃에 더 잘 맞는다.
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(properties.getConnectTimeout()))
                .build();

        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(properties.getReadTimeout()));
        return factory;
    }
}
