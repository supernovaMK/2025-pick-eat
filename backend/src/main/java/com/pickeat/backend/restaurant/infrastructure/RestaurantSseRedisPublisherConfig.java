package com.pickeat.backend.restaurant.infrastructure;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;

@Profile({"local", "dev", "prod"})
@Configuration
public class RestaurantSseRedisPublisherConfig {

    @Bean
    public RestaurantSseRedisPublisher restaurantSseServerClient(
            StringRedisTemplate stringRedisTemplate,
            @Value("${pickeat.redis.channel}") String channel
    ) {
        return new RestaurantSseRedisPublisher(stringRedisTemplate, channel);
    }
}
