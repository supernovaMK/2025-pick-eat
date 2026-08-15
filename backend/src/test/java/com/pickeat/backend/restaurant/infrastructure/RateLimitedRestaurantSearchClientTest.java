package com.pickeat.backend.restaurant.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pickeat.backend.fake.restaurant.FakeRestaurantSearchClientGateway;
import com.pickeat.backend.global.exception.ExternalApiRateLimitException;
import com.pickeat.backend.global.ratelimit.ExternalApiRateLimiter;
import com.pickeat.backend.restaurant.application.dto.request.RestaurantSearchRequest;
import com.pickeat.backend.restaurant.domain.RestaurantCategory;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("호출량 제한 데코레이터")
class RateLimitedRestaurantSearchClientTest {

    private static final RestaurantSearchRequest REQUEST =
            new RestaurantSearchRequest(RestaurantCategory.KOREAN, 127.0, 37.0, 500, 10);

    @Test
    void 토큰을_확보하면_실제_클라이언트로_위임한다() {
        // given
        FakeRestaurantSearchClientGateway delegate = new FakeRestaurantSearchClientGateway();
        RateLimitedRestaurantSearchClient client = createClient(delegate, () -> true);

        // when
        client.getRestaurants(REQUEST);

        // then
        assertThat(delegate.called()).isEqualTo(1);
    }

    @Test
    void 토큰을_확보하지_못하면_외부_API를_호출하지_않는다() {
        // given
        FakeRestaurantSearchClientGateway delegate = new FakeRestaurantSearchClientGateway();
        RateLimitedRestaurantSearchClient client = createClient(delegate, () -> false);

        // when
        assertThatThrownBy(() -> client.getRestaurants(REQUEST))
                .isInstanceOf(ExternalApiRateLimitException.class);

        // then
        assertThat(delegate.called()).isZero();
    }

    @Test
    void 호출량_제한을_적용할_수_없으면_호출을_그대로_통과시킨다() {
        // given
        // Redis 장애로 제한 적용 자체가 불가능한 상황. 여기서 막으면 저장소 장애가 곧 검색 전면 중단이 된다.
        FakeRestaurantSearchClientGateway delegate = new FakeRestaurantSearchClientGateway();
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RateLimitedRestaurantSearchClient client = new RateLimitedRestaurantSearchClient(delegate, () -> {
            throw new IllegalStateException("Redis 연결 실패");
        }, meterRegistry);

        // when
        client.getRestaurants(REQUEST);

        // then
        assertThat(delegate.called()).isEqualTo(1);
        assertThat(meterRegistry.get("restaurant_search_rate_limit_unavailable_total").counter().count())
                .isEqualTo(1.0);
    }

    @Test
    void 거절된_호출은_지표로_집계된다() {
        // given
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        RateLimitedRestaurantSearchClient client = new RateLimitedRestaurantSearchClient(
                new FakeRestaurantSearchClientGateway(), () -> false, meterRegistry);

        // when
        assertThatThrownBy(() -> client.getRestaurants(REQUEST))
                .isInstanceOf(ExternalApiRateLimitException.class);

        // then
        double rejected = meterRegistry.get("restaurant_search_rate_limit_rejected_total")
                .tag("platform", "kakao")
                .counter()
                .count();
        assertThat(rejected).isEqualTo(1.0);
    }

    private RateLimitedRestaurantSearchClient createClient(
            FakeRestaurantSearchClientGateway delegate,
            ExternalApiRateLimiter rateLimiter
    ) {
        return new RateLimitedRestaurantSearchClient(delegate, rateLimiter, new SimpleMeterRegistry());
    }
}
