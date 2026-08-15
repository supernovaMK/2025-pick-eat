package com.pickeat.backend.restaurant.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.pickeat.backend.global.config.AsyncConfig;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * {@code @Async}는 프록시 기반이라 설정이 어긋나면 예외 없이 동기 실행으로 되돌아간다.
 * 커밋 스레드 분리가 이 기능의 핵심이므로, 실제로 별도 실행기에서 도는지 검증한다.
 */
@DisplayName("식당 갱신 이벤트 핸들러 비동기 실행")
class RestaurantUpdatedEventHandlerAsyncTest {

    private static final String PICKEAT_CODE = "0b6ec1a0-4a4e-4e5a-9c1c-2c4a1f7c9d11";

    @Test
    void 알림_전송은_호출_스레드가_아닌_전용_실행기에서_수행된다() throws InterruptedException {
        // given
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<String> executedThreadName = new AtomicReference<>();
        SseServerClient recordingClient = pickeatCode -> {
            executedThreadName.set(Thread.currentThread().getName());
            latch.countDown();
        };

        new ApplicationContextRunner()
                .withUserConfiguration(AsyncConfig.class, RestaurantUpdatedEventHandler.class)
                .withBean(SseServerClient.class, () -> recordingClient)
                .run(context -> {
                    RestaurantUpdatedEventHandler handler = context.getBean(RestaurantUpdatedEventHandler.class);
                    String callerThreadName = Thread.currentThread().getName();

                    // when
                    handler.on(new RestaurantUpdatedEvent(PICKEAT_CODE));

                    // then
                    assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
                    assertThat(executedThreadName.get())
                            .startsWith("sse-notify-")
                            .isNotEqualTo(callerThreadName);
                });
    }
}
