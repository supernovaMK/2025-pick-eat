-- 부하 테스트용 픽잇 한 건. k6가 이 코드로 식당 생성 요청을 보낸다.
-- code 컬럼은 BINARY(16)이고 Hibernate가 UUID를 표준 바이트 순서로 저장하므로 UUID_TO_BIN(uuid, 0)과 같다.
DELETE FROM restaurant WHERE pickeat_id IN (SELECT id FROM pickeat WHERE name = 'loadtest');
DELETE FROM pickeat WHERE name = 'loadtest';

INSERT INTO pickeat (created_at, updated_at, code, is_active, name, room_id, deleted)
VALUES (NOW(6), NOW(6), UUID_TO_BIN('11111111-1111-1111-1111-111111111111'), b'1', 'loadtest', NULL, b'0');
