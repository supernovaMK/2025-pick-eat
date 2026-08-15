package com.pickeat.backend.restaurant.infrastructure;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;

import com.pickeat.backend.global.exception.ExternalApiException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

@DisplayName("SSE Redis 발행 클라이언트")
class RestaurantSseRedisPublisherTest {

    private static final String CHANNEL = "pickeat:updated";

    private final StringRedisTemplate stringRedisTemplate = mock(StringRedisTemplate.class);
    private final RestaurantSseRedisPublisher restaurantSseRedisPublisher = new RestaurantSseRedisPublisher(
            stringRedisTemplate, CHANNEL);

    @Nested
    class 식당_갱신_알림_케이스 {

        @Test
        void 픽잇_코드를_약속된_채널로_발행한다() {
            // when
            restaurantSseRedisPublisher.notifyRestaurantUpdated("ABCD1234");

            // then
            then(stringRedisTemplate).should().convertAndSend(CHANNEL, "ABCD1234");
        }

        @Test
        void 발행에_성공하면_예외를_던지지_않는다() {
            // given
            given(stringRedisTemplate.convertAndSend(anyString(), anyString())).willReturn(1L);

            // when & then
            assertThatCode(() -> restaurantSseRedisPublisher.notifyRestaurantUpdated("ABCD1234"))
                    .doesNotThrowAnyException();
        }

        @Test
        void Redis_연결에_실패하면_ExternalApiException을_던진다() {
            // given
            willThrow(new RedisConnectionFailureException("connection refused"))
                    .given(stringRedisTemplate).convertAndSend(anyString(), anyString());

            // when & then
            assertThatThrownBy(() -> restaurantSseRedisPublisher.notifyRestaurantUpdated("ABCD1234"))
                    .isInstanceOf(ExternalApiException.class);
        }
    }
}
