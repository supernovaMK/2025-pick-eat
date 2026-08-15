package com.pickeat.backend.restaurant.application;

import com.pickeat.backend.global.exception.BusinessException;
import com.pickeat.backend.global.exception.ErrorCode;
import com.pickeat.backend.restaurant.application.dto.request.LocationRestaurantRequest;
import com.pickeat.backend.restaurant.application.dto.request.RestaurantRequest;
import com.pickeat.backend.restaurant.application.dto.request.RestaurantSearchRequest;
import com.pickeat.backend.restaurant.domain.RestaurantCategory;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

@Service
public class LocationRestaurantSearchService {

    private static final int RESTAURANT_SEARCH_SIZE = 10;

    private final RestaurantSearchClient restaurantSearchClient;
    private final Timer searchTimer;

    public LocationRestaurantSearchService(RestaurantSearchClient restaurantSearchClient,
                                           MeterRegistry meterRegistry) {
        this.restaurantSearchClient = restaurantSearchClient;
        this.searchTimer = Timer.builder("restaurant_search_location_duration")
                .description("위치 기반 식당 검색 전체 소요 시간")
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(meterRegistry);
    }

    public List<RestaurantRequest> searchByLocation(LocationRestaurantRequest request) {
        return searchTimer.record(() -> searchAllCategories(request));
    }

    /**
     * 카테고리 수만큼 외부 API를 호출한다.
     * 호출끼리 의존 관계가 없고 시간의 대부분이 I/O 대기이므로, 카테고리마다 가상 스레드를 띄워 동시에 기다린다.
     * 가상 스레드는 톰캣 워커를 점유하지 않으므로 요청당 팬아웃 수만큼 플랫폼 스레드를 늘릴 필요가 없다.
     */
    private List<RestaurantRequest> searchAllCategories(LocationRestaurantRequest request) {
        List<Callable<List<RestaurantRequest>>> tasks = Arrays.stream(RestaurantCategory.values())
                .map(category -> toSearchTask(category, request))
                .toList();

        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            return collectInOrder(executor.invokeAll(tasks));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, "식당 검색이 중단되었습니다.");
        }
    }

    private Callable<List<RestaurantRequest>> toSearchTask(RestaurantCategory category,
                                                           LocationRestaurantRequest request) {
        // 가상 스레드는 호출자의 MDC를 물려받지 않는다.
        // 그대로 두면 외부 API 호출 구간의 구조화 로그에서 추적 필드가 통째로 비어 장애 분석이 불가능해진다.
        Map<String, String> callerContext = MDC.getCopyOfContextMap();

        return () -> {
            if (callerContext != null) {
                MDC.setContextMap(callerContext);
            }
            try {
                return restaurantSearchClient.getRestaurants(new RestaurantSearchRequest(
                        category, request.x(), request.y(), request.radius(), RESTAURANT_SEARCH_SIZE));
            } finally {
                MDC.clear();
            }
        };
    }

    /**
     * invokeAll은 제출 순서대로 Future를 돌려주므로, 결과 순서는 순차 호출이던 때와 동일하게 카테고리 선언 순서를 따른다.
     */
    private List<RestaurantRequest> collectInOrder(List<Future<List<RestaurantRequest>>> futures)
            throws InterruptedException {
        List<RestaurantRequest> restaurants = new ArrayList<>();
        for (Future<List<RestaurantRequest>> future : futures) {
            try {
                restaurants.addAll(future.get());
            } catch (ExecutionException e) {
                throw toRuntimeException(e);
            }
        }
        return restaurants;
    }

    /**
     * 한 카테고리라도 실패하면 검색 전체를 실패로 다룬다(순차 호출일 때와 같은 의미).
     * 개별 카테고리의 실패는 이미 게이트웨이에서 재시도와 2차 플랫폼 폴백까지 거친 결과다.
     */
    private RuntimeException toRuntimeException(ExecutionException e) {
        Throwable cause = e.getCause();
        if (cause instanceof RuntimeException runtimeException) {
            return runtimeException;
        }
        return new BusinessException(ErrorCode.INTERNAL_SERVER_ERROR, cause.getMessage());
    }
}
