package com.pickeat.backend.restaurant.application;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.mock;

import com.pickeat.backend.global.exception.ExternalApiException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

@DisplayName("식당 갱신 이벤트 핸들러")
class RestaurantUpdatedEventHandlerTest {

    private static final String PICKEAT_CODE = "0b6ec1a0-4a4e-4e5a-9c1c-2c4a1f7c9d11";

    private final SseServerClient sseServerClient = mock(SseServerClient.class);
    private final RestaurantUpdatedEventHandler restaurantUpdatedEventHandler = new RestaurantUpdatedEventHandler(
            sseServerClient);

    @Nested
    class 식당_갱신_이벤트_처리_케이스 {

        @Test
        void 이벤트에_담긴_픽잇_코드로_알림을_전송한다() {
            // when
            restaurantUpdatedEventHandler.on(new RestaurantUpdatedEvent(PICKEAT_CODE));

            // then
            then(sseServerClient).should().notifyRestaurantUpdated(PICKEAT_CODE);
        }

        @Test
        void 알림_전송에_실패해도_예외를_밖으로_던지지_않는다() {
            // given
            willThrow(new ExternalApiException("sse-server-error", "sse", HttpStatus.INTERNAL_SERVER_ERROR))
                    .given(sseServerClient).notifyRestaurantUpdated(PICKEAT_CODE);

            // when & then
            assertThatCode(() -> restaurantUpdatedEventHandler.on(new RestaurantUpdatedEvent(PICKEAT_CODE)))
                    .doesNotThrowAnyException();
        }
    }
}
