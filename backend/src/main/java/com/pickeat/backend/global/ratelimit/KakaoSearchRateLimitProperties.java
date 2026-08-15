package com.pickeat.backend.global.ratelimit;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.validation.annotation.Validated;

// 카카오 클라이언트와 RateLimiter가 살아 있는 프로파일에서만 바인딩한다.
// 테스트 프로파일은 검색 클라이언트를 Fake로 대체하므로 이 설정 자체가 필요 없다.
@Profile({"local", "dev", "prod"})
@Validated
@ConfigurationProperties(prefix = "pickeat.ratelimit.kakao-search")
public record KakaoSearchRateLimitProperties(

        @NotNull(message = "dailyQuota가 누락되었습니다.")
        @Positive(message = "dailyQuota는 양수여야 합니다.")
        Long dailyQuota,

        @NotNull(message = "burstCapacity가 누락되었습니다.")
        @Positive(message = "burstCapacity는 양수여야 합니다.")
        Long burstCapacity,

        @NotNull(message = "maxWait가 누락되었습니다.")
        Duration maxWait,

        @NotNull(message = "expireAfter가 누락되었습니다.")
        Duration expireAfter
) {

}
