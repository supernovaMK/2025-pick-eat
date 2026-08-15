package com.pickeat.backend.global.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import io.github.bucket4j.BlockingBucket;
import io.github.bucket4j.BlockingStrategy;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.BucketProxy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import java.time.Duration;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Redis 기반 분산 RateLimiter")
class RedisTokenBucketRateLimiterTest {

    private static final String BUCKET_KEY = "test:bucket";
    private static final Duration MAX_WAIT = Duration.ofMillis(100);

    @SuppressWarnings("unchecked")
    private final ProxyManager<String> proxyManager = mock(ProxyManager.class);
    private final Supplier<BucketConfiguration> configuration = () -> BucketConfiguration.builder()
            .addLimit(limit -> limit.capacity(10).refillGreedy(10, Duration.ofSeconds(1)))
            .build();

    @Test
    void 토큰을_확보하면_호출을_허용한다() throws InterruptedException {
        // given
        givenBucketConsumeResult(true);
        RedisTokenBucketRateLimiter rateLimiter = createRateLimiter();

        // when
        boolean acquired = rateLimiter.tryAcquire();

        // then
        assertThat(acquired).isTrue();
    }

    @Test
    void 최대_대기_시간_안에_토큰을_확보하지_못하면_호출을_거절한다() throws InterruptedException {
        // given
        givenBucketConsumeResult(false);
        RedisTokenBucketRateLimiter rateLimiter = createRateLimiter();

        // when
        boolean acquired = rateLimiter.tryAcquire();

        // then
        assertThat(acquired).isFalse();
    }

    @Test
    void 저장소_접근에_실패하면_예외를_전파한다() {
        // given
        // "토큰을 줄 수 없다"와 "판단할 수 없다"는 다른 상태다.
        // 후자를 어떻게 다룰지는 호출을 내보내는 쪽의 정책이므로 여기서 삼키지 않는다.
        given(proxyManager.getProxy(anyString(), any()))
                .willThrow(new IllegalStateException("Redis 연결 실패"));
        RedisTokenBucketRateLimiter rateLimiter = createRateLimiter();

        // when & then
        assertThatThrownBy(rateLimiter::tryAcquire)
                .isInstanceOf(IllegalStateException.class);
    }

    private void givenBucketConsumeResult(boolean consumed) throws InterruptedException {
        BlockingBucket blockingBucket = mock(BlockingBucket.class);
        given(blockingBucket.tryConsume(1, MAX_WAIT, BlockingStrategy.PARKING)).willReturn(consumed);

        BucketProxy bucketProxy = mock(BucketProxy.class);
        given(bucketProxy.asBlocking()).willReturn(blockingBucket);

        given(proxyManager.getProxy(anyString(), any())).willReturn(bucketProxy);
    }

    private RedisTokenBucketRateLimiter createRateLimiter() {
        return new RedisTokenBucketRateLimiter(proxyManager, configuration, BUCKET_KEY, MAX_WAIT);
    }
}
