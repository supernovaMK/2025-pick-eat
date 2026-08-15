package com.pickeat.backend.global.ratelimit;

import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.distributed.ExpirationAfterWriteStrategy;
import io.github.bucket4j.distributed.proxy.ProxyManager;
import io.github.bucket4j.distributed.proxy.optimization.Optimizations;
import io.github.bucket4j.redis.lettuce.Bucket4jLettuce;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.lettuce.core.api.StatefulRedisConnection;
import io.lettuce.core.codec.ByteArrayCodec;
import io.lettuce.core.codec.RedisCodec;
import io.lettuce.core.codec.StringCodec;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Profile;

@Profile({"local", "dev", "prod"})
@Configuration
public class KakaoSearchRateLimiterConfig {

    private static final String BUCKET_KEY_PREFIX = "pickeat:ratelimit:kakao-search";
    private static final String DAILY_QUOTA_LIMIT_ID = "daily-quota";
    private static final String BURST_GUARD_LIMIT_ID = "burst-guard";

    /**
     * Bucket4j의 Lettuce 연동은 값 직렬화를 직접 하므로 byte[] 코덱 커넥션이 필요하다.
     * StringRedisTemplate이 쓰는 Spring 커넥션과 코덱이 달라 별도 커넥션을 연다.
     * <p>
     * 세 빈 모두 @Lazy다. 스프링은 주입 지점이 @Lazy여도 싱글턴 빈 자체는 기동 시점에 미리 만들기 때문에,
     * 빈 정의에 @Lazy를 걸지 않으면 Redis 커넥션이 부팅 중에 열리고 Redis 장애가 곧 기동 실패가 된다.
     * 런타임 정책이 fail-open이므로 부팅만 더 엄격할 이유가 없다.
     */
    @Lazy
    @Bean(destroyMethod = "shutdown")
    public RedisClient rateLimitRedisClient(
            @Value("${spring.data.redis.host}") String host,
            @Value("${spring.data.redis.port}") int port
    ) {
        return RedisClient.create(RedisURI.builder()
                .withHost(host)
                .withPort(port)
                .build());
    }

    @Lazy
    @Bean(destroyMethod = "close")
    public StatefulRedisConnection<String, byte[]> rateLimitRedisConnection(RedisClient rateLimitRedisClient) {
        return rateLimitRedisClient.connect(RedisCodec.of(StringCodec.UTF8, ByteArrayCodec.INSTANCE));
    }

    @Lazy
    @Bean
    public ExternalApiRateLimiter kakaoSearchRateLimiter(
            StatefulRedisConnection<String, byte[]> rateLimitRedisConnection,
            KakaoSearchRateLimitProperties properties
    ) {
        ProxyManager<String> proxyManager = Bucket4jLettuce.casBasedBuilder(rateLimitRedisConnection)
                .expirationAfterWrite(ExpirationAfterWriteStrategy
                        .basedOnTimeForRefillingBucketUpToMax(properties.expireAfter()))
                .build();

        // 버킷은 한 번만 만들어 재사용한다. 호출마다 새로 만들면 아래 배칭 최적화가 아무 효과도 내지 못한다.
        //
        // 배칭이 없으면 같은 키에 대한 동시 요청이 각자 Redis에 CAS를 걸고, 실패하면 재시도한다.
        // 팬아웃으로 한 요청이 카테고리 수만큼 동시에 토큰을 요청하기 때문에 이 경합이 급격히 심해져,
        // 토큰이 남아돌아도 확보 자체에 수십 초가 걸리는 상태가 된다(부하 테스트에서 평균 11.4초까지 관측).
        // 배칭은 같은 JVM 안의 동시 요청을 하나의 Redis 왕복으로 합쳐 이 경합을 없앤다.
        // 인스턴스 간 총량 제한은 여전히 Redis가 보장한다.
        Bucket bucket = proxyManager.builder()
                .withOptimization(Optimizations.batching())
                .build(bucketKey(properties), () -> bucketConfiguration(properties));

        return new RedisTokenBucketRateLimiter(bucket, properties.maxWait());
    }

    /**
     * 설정값을 키에 포함시킨다.
     * Bucket4j는 키에 해당하는 버킷이 이미 있으면 저장된 설정을 그대로 쓰고 새 설정을 무시한다.
     * 키가 고정이면 한도를 바꿔 배포해도 기존 버킷의 TTL(expireAfter)이 지나기 전까지 예전 한도로 동작한다.
     * 키에 한도를 박아 두면 한도를 바꾼 순간 다른 버킷을 쓰게 되어 설정이 즉시 반영된다.
     */
    private String bucketKey(KakaoSearchRateLimitProperties properties) {
        return "%s:q%d:b%d".formatted(BUCKET_KEY_PREFIX, properties.dailyQuota(), properties.burstCapacity());
    }

    /**
     * 성격이 다른 두 제약을 각각의 대역폭으로 모델링한다.
     * 하나의 버킷에 걸린 두 대역폭은 AND로 동작하므로, 둘 중 어느 쪽이든 걸리면 토큰을 내주지 않는다.
     */
    private BucketConfiguration bucketConfiguration(KakaoSearchRateLimitProperties properties) {
        return BucketConfiguration.builder()
                // 카카오가 공식 문서에 밝힌 유일한 제약(키워드로 장소 검색 100,000건/일).
                // 하루 한 번 전량이 채워지는 쿼터이므로 greedy가 아닌 intervally로 채운다.
                .addLimit(limit -> limit.capacity(properties.dailyQuota())
                        .refillIntervally(properties.dailyQuota(), Duration.ofDays(1))
                        .id(DAILY_QUOTA_LIMIT_ID))
                // 초당 제한은 카카오가 공개하지 않으므로 우리가 정한 안전 상한이다.
                // 병렬 팬아웃 한 번이 카테고리 수만큼 토큰을 한꺼번에 쓰므로,
                // 용량이 카테고리 수보다 작으면 요청 한 건이 스스로를 스로틀하게 된다.
                .addLimit(limit -> limit.capacity(properties.burstCapacity())
                        .refillGreedy(properties.burstCapacity(), Duration.ofSeconds(1))
                        .id(BURST_GUARD_LIMIT_ID))
                .build();
    }
}
