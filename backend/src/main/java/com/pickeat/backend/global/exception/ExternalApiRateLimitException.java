package com.pickeat.backend.global.exception;

import lombok.Getter;

/**
 * 외부 API 호출량을 우리가 스스로 제한해 요청을 흘려보내지 못했을 때 발생한다.
 * 외부 API가 직접 돌려준 429(ExternalApiException)와 원인이 다르므로 별도 예외로 둔다.
 */
@Getter
public class ExternalApiRateLimitException extends RuntimeException {

    private final String platformName;
    private final long waitedMillis;

    public ExternalApiRateLimitException(String platformName, long waitedMillis) {
        super("자체 호출량 제한으로 외부 API 요청이 거절되었습니다. platform=%s, waitedMillis=%d"
                .formatted(platformName, waitedMillis));
        this.platformName = platformName;
        this.waitedMillis = waitedMillis;
    }
}
