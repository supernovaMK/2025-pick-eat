package com.pickeat.backend.restaurant.infrastructure;

import com.pickeat.backend.global.exception.ExternalApiConnectionException;
import com.pickeat.backend.global.exception.ExternalApiException;
import com.pickeat.backend.global.exception.ExternalApiRateLimitException;
import io.github.resilience4j.common.circuitbreaker.configuration.CircuitBreakerConfigCustomizer;
import io.github.resilience4j.common.retry.configuration.RetryConfigCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ResiliencePolicyConfig {

    @Bean
    public RetryConfigCustomizer kakaoSearchRetryCustomizer() {
        return RetryConfigCustomizer.of("kakaoSearch", builder -> builder
                .retryOnException(ex -> {
                    if (ex instanceof ExternalApiConnectionException) {
                        return true;
                    }
                    if (ex instanceof ExternalApiException e) {
                        int sc = e.getStatusCode();
                        return sc >= 500 && sc < 600;
                    }
                    return false;
                })
        );
    }

    /**
     * 자체 호출량 제한은 카카오의 장애가 아니라 우리가 의도적으로 건 제동이다.
     * 실패로 집계하면 실패율 임계치(10%)를 우리 스로틀링이 직접 밀어 올려,
     * 회로가 열린 채로 wait-duration 동안 모든 트래픽이 유료인 2차 플랫폼으로 넘어간다.
     * 예외는 그대로 전파되므로 폴백 메서드는 정상적으로 동작한다.
     */
    @Bean
    public CircuitBreakerConfigCustomizer kakaoSearchCircuitBreakerCustomizer() {
        return CircuitBreakerConfigCustomizer.of("kakaoSearch", builder -> builder
                .ignoreExceptions(ExternalApiRateLimitException.class)
        );
    }
}
