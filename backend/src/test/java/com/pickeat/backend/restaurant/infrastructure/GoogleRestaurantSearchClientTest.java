package com.pickeat.backend.restaurant.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pickeat.backend.restaurant.application.dto.request.RestaurantRequest;
import com.pickeat.backend.restaurant.application.dto.request.RestaurantSearchRequest;
import com.pickeat.backend.restaurant.domain.FoodCategory;
import com.pickeat.backend.restaurant.domain.RestaurantCategory;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

@DisplayName("구글 식당 검색 클라이언트")
class GoogleRestaurantSearchClientTest {

    private final RestClient.Builder testBuilder = RestClient.builder().baseUrl("https://places.googleapis.com");
    private final MockRestServiceServer mockServer = MockRestServiceServer.bindTo(testBuilder).build();
    private final GoogleRestaurantSearchClient googleRestaurantSearchClient = new GoogleRestaurantSearchClient(
            testBuilder.build(), new ObjectMapper());

    @Test
    void 응답에_음식_분류가_없어도_검색에_사용한_카테고리로_채운다() {
        // given
        // 구글 응답에는 음식 분류가 없다. 여기서 null이 새어 나가면 저장 단계에서 NPE가 나
        // 폴백이 동작한 모든 요청이 500이 된다.
        String mockResponse = """
                {
                  "places": [
                    {
                      "displayName": {"text": "폴백식당", "languageCode": "ko"},
                      "googleMapsUri": "https://maps.google.com/?cid=1",
                      "formattedAddress": "서울 강남구 테헤란로 1"
                    }
                  ]
                }
                """;
        mockServer.expect(method(HttpMethod.POST))
                .andRespond(withSuccess(mockResponse, MediaType.APPLICATION_JSON));

        // when
        List<RestaurantRequest> restaurants = googleRestaurantSearchClient.getRestaurants(
                new RestaurantSearchRequest(RestaurantCategory.KOREAN, 127.0, 37.0, 500, 10));

        // then
        assertThat(restaurants).hasSize(1);
        assertThat(restaurants.getFirst().category()).isEqualTo(FoodCategory.KOREAN);
        assertThat(restaurants.getFirst().roadAddressName()).isEqualTo("서울 강남구 테헤란로 1");
    }

    @Test
    void 매핑되는_음식_분류가_없는_카테고리는_기타로_채운다() {
        // given
        String mockResponse = """
                {
                  "places": [
                    {
                      "displayName": {"text": "폴백분식", "languageCode": "ko"},
                      "googleMapsUri": "https://maps.google.com/?cid=2"
                    }
                  ]
                }
                """;
        mockServer.expect(method(HttpMethod.POST))
                .andRespond(withSuccess(mockResponse, MediaType.APPLICATION_JSON));

        // when
        List<RestaurantRequest> restaurants = googleRestaurantSearchClient.getRestaurants(
                new RestaurantSearchRequest(RestaurantCategory.STREETFOOD, 127.0, 37.0, 500, 10));

        // then
        assertThat(restaurants.getFirst().category()).isEqualTo(FoodCategory.OTHERS);
        assertThat(restaurants.getFirst().roadAddressName()).isNotNull();
    }
}
