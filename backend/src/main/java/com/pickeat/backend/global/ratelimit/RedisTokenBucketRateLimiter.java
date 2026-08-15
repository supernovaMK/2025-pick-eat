package com.pickeat.backend.global.ratelimit;

import io.github.bucket4j.BlockingStrategy;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import java.time.Duration;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;

/**
 * 토큰 버킷 상태를 Redis에 두는 분산 RateLimiter.
 * 외부 API의 쿼터는 앱 키 단위로 매겨지므로, 서버 인스턴스마다 따로 세는 로컬 제한으로는 총 호출량을 지킬 수 없다.
 */
@Slf4j
public class RedisTokenBucketRateLimiter implements ExternalApiRateLimiter {

    private final ProxyManager<String> proxyManager;
    private final Supplier<BucketConfiguration> configuration;
    private final String bucketKey;
    private final Duration maxWait;

    public RedisTokenBucketRateLimiter(
            ProxyManager<String> proxyManager,
            Supplier<BucketConfiguration> configuration,
            String bucketKey,
            Duration maxWait
    ) {
        this.proxyManager = proxyManager;
        this.configuration = configuration;
        this.bucketKey = bucketKey;
        this.maxWait = maxWait;
    }

    /**
     * 토큰이 없으면 즉시 실패하지 않고 maxWait 만큼 기다린다.
     * 호출자는 가상 스레드이므로 대기 비용이 캐리어 스레드를 잡아먹지 않는다.
     * 짧은 순간 폭주는 대기로 흡수하고, 그래도 안 되는 경우에만 상위 폴백에 맡기기 위한 선택이다.
     * <p>
     * 저장소 장애는 여기서 삼키지 않는다. "토큰을 줄 수 없다"와 "줄 수 있는지 판단할 수 없다"는 다른 상태이고,
     * 후자에 대한 판단(fail-open 여부)은 호출을 실제로 내보내는 쪽의 정책이다.
     */
    @Override
    public boolean tryAcquire() {
        try {
            return proxyManager.getProxy(bucketKey, configuration)
                    .asBlocking()
                    .tryConsume(1, maxWait, BlockingStrategy.PARKING);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
