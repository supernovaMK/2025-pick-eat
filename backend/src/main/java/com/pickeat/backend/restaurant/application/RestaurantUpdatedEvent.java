package com.pickeat.backend.restaurant.application;

/**
 * 리스너가 비동기 스레드에서 실행되므로, 알림에 필요한 값을 이벤트가 모두 담는다.
 * 리스너에서 다시 조회하면 트랜잭션 밖 스레드에서 DB 커넥션을 새로 획득하게 된다.
 */
public record RestaurantUpdatedEvent(String pickeatCode) {

}
