package com.pickeat.backend.restaurant.application;

import com.pickeat.backend.global.config.AsyncConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Slf4j
@Component
@RequiredArgsConstructor
public class RestaurantUpdatedEventHandler {

    private final SseServerClient sseServerClient;

    /**
     * 알림 실패가 좋아요 실패로 이어지면 안 되므로 예외를 밖으로 던지지 않는다.
     * 커밋 스레드에서 분리되어 있어 실패해도 사용자 응답과 DB 커넥션 반납에 영향을 주지 않는다.
     */
    @Async(AsyncConfig.SSE_NOTIFICATION_EXECUTOR)
    @TransactionalEventListener
    public void on(RestaurantUpdatedEvent restaurantUpdatedEvent) {
        try {
            sseServerClient.notifyRestaurantUpdated(restaurantUpdatedEvent.pickeatCode());
        } catch (Exception e) {
            log.warn("식당 갱신 알림 전송 실패 - pickeatCode={}", restaurantUpdatedEvent.pickeatCode(), e);
        }
    }
}
