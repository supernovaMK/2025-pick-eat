package com.pickeat.backend.restaurant.infrastructure;

import com.pickeat.backend.global.exception.ExternalApiException;
import com.pickeat.backend.restaurant.application.SseServerClient;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;

/**
 * 식당 갱신 사실을 Redis 채널에 알린다.
 * 모든 SSE 서버 인스턴스가 같은 채널을 구독하므로, SSE 서버의 주소나 대수를 알 필요가 없다.
 */
@RequiredArgsConstructor
public class RestaurantSseRedisPublisher implements SseServerClient {

    private static final String PLATFORM_NAME = "sse";

    private final StringRedisTemplate stringRedisTemplate;
    private final String channel;

    @Override
    public void notifyRestaurantUpdated(String pickeatCode) {
        try {
            stringRedisTemplate.convertAndSend(channel, pickeatCode);
        } catch (RedisConnectionFailureException e) {
            throw new ExternalApiException(e.getMessage(), PLATFORM_NAME, HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }
}
