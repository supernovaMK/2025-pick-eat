package com.pickeat.backend.restaurant.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pickeat.backend.global.exception.ExternalApiRateLimitException;
import com.pickeat.backend.restaurant.application.dto.request.LocationRestaurantRequest;
import com.pickeat.backend.restaurant.application.dto.request.RestaurantRequest;
import com.pickeat.backend.restaurant.application.dto.request.RestaurantSearchRequest;
import com.pickeat.backend.restaurant.domain.FoodCategory;
import com.pickeat.backend.restaurant.domain.RestaurantCategory;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("위치 기반 식당 검색")
class LocationRestaurantSearchServiceTest {

    private static final LocationRestaurantRequest REQUEST = new LocationRestaurantRequest(127.0, 37.0, 500);
    private static final int CATEGORY_COUNT = RestaurantCategory.values().length;

    @Test
    void 선언된_모든_카테고리를_한_번씩_검색한다() {
        // given
        RecordingSearchClient searchClient = new RecordingSearchClient();
        LocationRestaurantSearchService service = createService(searchClient);

        // when
        service.searchByLocation(REQUEST);

        // then
        assertThat(searchClient.searchedCategories())
                .containsExactlyInAnyOrder(RestaurantCategory.values());
    }

    @Test
    void 검색_결과는_카테고리_선언_순서대로_합쳐진다() {
        // given
        RecordingSearchClient searchClient = new RecordingSearchClient();
        LocationRestaurantSearchService service = createService(searchClient);

        // when
        List<RestaurantRequest> restaurants = service.searchByLocation(REQUEST);

        // then
        String[] expectedOrder = Arrays.stream(RestaurantCategory.values())
                .map(Enum::name)
                .toArray(String[]::new);
        assertThat(restaurants)
                .extracting(RestaurantRequest::name)
                .containsExactly(expectedOrder);
    }

    @Test
    void 카테고리별_호출이_동시에_진행된다() {
        // given
        // 카테고리 수만큼의 호출이 모두 도착해야 배리어가 열린다.
        // 순차 호출이라면 첫 번째 호출이 배리어에서 대기하다 타임아웃 되므로, 동시 실행을 시간에 의존하지 않고 검증할 수 있다.
        CyclicBarrier barrier = new CyclicBarrier(CATEGORY_COUNT);
        RecordingSearchClient searchClient = new RecordingSearchClient(request -> awaitAll(barrier));
        LocationRestaurantSearchService service = createService(searchClient);

        // when & then
        assertThatCode(() -> service.searchByLocation(REQUEST)).doesNotThrowAnyException();
    }

    @Test
    void 한_카테고리라도_실패하면_원래_예외가_그대로_전파된다() {
        // given
        RecordingSearchClient searchClient = new RecordingSearchClient(request -> {
            if (request.restaurantCategory() == RestaurantCategory.STREETFOOD) {
                throw new ExternalApiRateLimitException("kakao", 300);
            }
        });
        LocationRestaurantSearchService service = createService(searchClient);

        // when & then
        assertThatThrownBy(() -> service.searchByLocation(REQUEST))
                .isInstanceOf(ExternalApiRateLimitException.class);
    }

    private LocationRestaurantSearchService createService(RestaurantSearchClient searchClient) {
        return new LocationRestaurantSearchService(searchClient, new SimpleMeterRegistry());
    }

    private static void awaitAll(CyclicBarrier barrier) {
        try {
            barrier.await(3, TimeUnit.SECONDS);
        } catch (InterruptedException | BrokenBarrierException | TimeoutException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("카테고리별 호출이 동시에 진행되지 않았습니다.", e);
        }
    }

    private static class RecordingSearchClient implements RestaurantSearchClient {

        private final List<RestaurantCategory> searchedCategories = Collections.synchronizedList(new ArrayList<>());
        private final Consumer<RestaurantSearchRequest> onCall;

        RecordingSearchClient() {
            this(request -> {
            });
        }

        RecordingSearchClient(Consumer<RestaurantSearchRequest> onCall) {
            this.onCall = onCall;
        }

        @Override
        public List<RestaurantRequest> getRestaurants(RestaurantSearchRequest request) {
            onCall.accept(request);
            searchedCategories.add(request.restaurantCategory());
            return List.of(RestaurantRequest.fromLocation(
                    request.restaurantCategory().name(),
                    FoodCategory.OTHERS,
                    100,
                    "도로명 주소",
                    "식당 URL",
                    "태그"
            ));
        }

        List<RestaurantCategory> searchedCategories() {
            return List.copyOf(searchedCategories);
        }
    }
}
