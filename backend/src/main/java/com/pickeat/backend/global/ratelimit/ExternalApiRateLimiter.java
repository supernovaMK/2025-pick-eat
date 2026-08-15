package com.pickeat.backend.global.ratelimit;

public interface ExternalApiRateLimiter {

    /**
     * 호출 권한(토큰) 하나를 확보한다.
     * 즉시 확보하지 못하면 설정된 최대 대기 시간까지 기다린 뒤 성공 여부를 돌려준다.
     *
     * @return 확보했으면 true, 최대 대기 시간 안에 확보하지 못했으면 false
     */
    boolean tryAcquire();
}
