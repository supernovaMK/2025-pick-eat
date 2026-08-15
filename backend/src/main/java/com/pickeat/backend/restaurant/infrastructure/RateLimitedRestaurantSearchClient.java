package com.pickeat.backend.restaurant.infrastructure;

import com.pickeat.backend.global.exception.ExternalApiRateLimitException;
import com.pickeat.backend.global.ratelimit.ExternalApiRateLimiter;
import com.pickeat.backend.restaurant.application.RestaurantSearchClient;
import com.pickeat.backend.restaurant.application.dto.request.RestaurantRequest;
import com.pickeat.backend.restaurant.application.dto.request.RestaurantSearchRequest;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

/**
 * 실제 호출 직전에 호출량 제한을 적용하는 데코레이터.
 * 병렬 팬아웃으로 순간 호출량이 카테고리 수만큼 뛰기 때문에, 호출 지점 자체를 감싸야 한다.
 */
@Slf4j
public class RateLimitedRestaurantSearchClient implements RestaurantSearchClient {

    private static final String PLATFORM_NAME = "kakao";

    private final RestaurantSearchClient delegate;
    private final ExternalApiRateLimiter rateLimiter;
    private final Timer acquireTimer;
    private final Counter rejectedCounter;
    private final Counter unavailableCounter;

    public RateLimitedRestaurantSearchClient(
            RestaurantSearchClient delegate,
            ExternalApiRateLimiter rateLimiter,
            MeterRegistry meterRegistry
    ) {
        this.delegate = delegate;
        this.rateLimiter = rateLimiter;
        this.acquireTimer = Timer.builder("restaurant_search_rate_limit_acquire_duration")
                .description("호출 토큰을 확보하기까지 대기한 시간")
                .tag("platform", PLATFORM_NAME)
                .register(meterRegistry);
        this.rejectedCounter = Counter.builder("restaurant_search_rate_limit_rejected_total")
                .description("자체 호출량 제한으로 거절된 호출 수")
                .tag("platform", PLATFORM_NAME)
                .register(meterRegistry);
        this.unavailableCounter = Counter.builder("restaurant_search_rate_limit_unavailable_total")
                .description("호출량 제한을 적용하지 못하고 통과시킨 호출 수")
                .tag("platform", PLATFORM_NAME)
                .register(meterRegistry);
    }

    @Override
    public List<RestaurantRequest> getRestaurants(RestaurantSearchRequest request) {
        long startNanos = System.nanoTime();
        boolean acquired = tryAcquire();
        long waitedNanos = System.nanoTime() - startNanos;
        acquireTimer.record(waitedNanos, TimeUnit.NANOSECONDS);

        if (!acquired) {
            rejectedCounter.increment();
            throw new ExternalApiRateLimitException(PLATFORM_NAME, TimeUnit.NANOSECONDS.toMillis(waitedNanos));
        }

        return delegate.getRestaurants(request);
    }

    /**
     * RateLimiter 자체를 쓸 수 없으면(저장소 장애, 커넥션 초기화 실패 등) 호출을 통과시킨다.
     * 여기서 막으면 Redis 장애가 그대로 식당 검색 전면 중단이 된다.
     * 외부 API가 직접 돌려주는 429와 그 뒤의 폴백이 마지막 방어선으로 남아 있으므로 통과시키는 쪽이 낫다.
     * 제한에 걸려 거절된 경우와 구분해야 하므로 지표를 따로 센다.
     */
    private boolean tryAcquire() {
        try {
            return rateLimiter.tryAcquire();
        } catch (RuntimeException e) {
            unavailableCounter.increment();
            log.warn("호출량 제한을 적용할 수 없어 호출을 그대로 내보냅니다. platform={}", PLATFORM_NAME, e);
            return true;
        }
    }
}
