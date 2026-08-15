# SSE 알림 파이프라인 성능 측정

`좋아요` 실시간 반영 구조를 폴링에서 SSE로, 다시 내부 HTTP 호출에서 Redis Pub/Sub으로
바꾸면서 수행한 측정의 재현 절차와 결과를 기록한다.

측정 대상은 두 레포에 걸쳐 있다.

- 백엔드: 이 레포
- SSE 서버: [pickeat-sse](https://github.com/pickeat-org/pickeat-sse)

## 사전 준비

```bash
# MySQL
docker compose -f backend/docker/docker-compose.local.yml up -d mysqldb

# Redis (측정 전용, 6380 사용)
docker run -d --name pickeat-redis-test -p 6380:6379 redis:7-alpine
```

비교를 위해 변경 전후 두 버전이 모두 필요하다. `git worktree`로 이전 커밋을 따로 체크아웃해
각각 `bootJar`로 빌드한다.

측정 데이터는 API로 만든다. 식당 등록 API는 외부 검색 API를 타므로 SQL로 직접 넣는다.

```bash
# 1. 픽잇 생성 -> id, code 확보
curl -s -X POST localhost:8100/api/v1/pickeats \
  -H 'Content-Type: application/json' -d '{"name":"측정용픽잇"}'

# 2. 참가자 생성 -> 토큰 확보
curl -s -X POST localhost:8100/api/v1/participants \
  -H 'Content-Type: application/json' -d '{"nickname":"측정이","pickeatId":1}'

# 3. 식당 3000건 삽입
docker exec docker-mysqldb-1 mysql -uroot -proot pickeat_db -e "
SET SESSION cte_max_recursion_depth = 10000;
INSERT INTO restaurant (created_at, updated_at, distance, food_category, is_excluded,
                        like_count, name, road_address_name, pickeat_id, deleted)
WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n < 3000)
SELECT NOW(6), NOW(6), 100, 'KOREAN', 0, 0, CONCAT('식당', n), '서울시', 1, 0 FROM seq;"
```

좋아요 API는 `Pickeat-Participant-Token: Bearer <토큰>` 헤더를 쓰고 경로는 `/api/v2`다.

## 스크립트

| 파일 | 용도 |
| --- | --- |
| `scripts/slow_targets.py` | 알림 대상을 느리게 만든다. `mock-sse`는 구버전이 호출하는 내부 HTTP API를, `redis-proxy`는 Redis 앞단을 지연시킨다 |
| `scripts/bench_like.py` | 좋아요 API에 동시 요청을 넣고 응답 시간 분포를 낸다. `--probe-path`로 부하 중 다른 API 상태도 함께 관찰한다 |
| `scripts/measure_burst.py` | 갱신 신호가 몰릴 때 클라이언트가 실제로 받는 이벤트 수를 센다. 수신 이벤트 1건 = 재조회 요청 1건 |
| `scripts/measure_fanout.py` | 팬아웃 지연 측정 (**결론 못 냄**, 아래 참고) |
| `scripts/measure_slow_consumer.py` | 느린 소비자 주입 (**재현 실패**, 아래 참고) |

## 결과 1 — 알림 경로 지연이 좋아요 API로 전파되는지

양쪽 모두 알림 대상에 3초 지연을 주입한 동일 조건.

```bash
python3 scripts/slow_targets.py mock-sse --port 9999 --delay 3.0        # 구버전용
python3 scripts/slow_targets.py redis-proxy --port 6390 --delay 3.0     # 신버전용

python3 scripts/bench_like.py --port 8101 --token "$TOKEN" \
  --start-id 1000 --count 50 --concurrency 20 --label "구버전"
```

| 동시성 20 / 50건 | 변경 전 | 변경 후 |
| --- | --- | --- |
| p50 | 6,203 ms | **81 ms** |
| p99 | 6,448 ms | **327 ms** |
| 처리량 | 3.2 req/s | **112 req/s** |

| 동시성 60 / 60건 | 변경 전 | 변경 후 |
| --- | --- | --- |
| p50 | 11,390 ms | **400 ms** |
| p99 | 19,307 ms | **551 ms** |
| 처리량 | 3.1 req/s | **107 req/s** |

변경 후 수치는 알림 대상이 정상일 때(p50 108 ms)와 차이가 없다. 알림 경로에서 분리됐다는 뜻이다.

부하 중 MySQL `Threads_connected`는 11이었다. 커넥션 풀 10개가 모두 점유된 상태로,
구버전에서 응답이 지연 3초보다 긴 6초대로 나온 것은 풀 대기가 한 겹 더 얹혔기 때문이다.

**주의할 점**: 이 조건에서 변경 후 버전은 알림을 전달하지 못한다. Redis 타임아웃 1초가
주입 지연 3초보다 짧아 publish가 타임아웃되고, 실패는 로그로만 남는다.
사용자 응답을 지키는 대신 알림을 포기하는 트레이드오프다.

## 결과 2 — 신호가 몰릴 때의 재조회 증폭

```bash
python3 scripts/measure_burst.py --port 8090 --clients 10 --burst 100 --label "적용 전"
```

구독자 10명 기준. 클라이언트가 받은 이벤트 수 = 유발되는 재조회 요청 수.

| 시나리오 | 발행 | 합침 전 | 합침 후 |
| --- | --- | --- | --- |
| 즉시 버스트 100회 | 100 | 1,000건 | **10~20건** |
| 0.6초간 30회 | 30 | 300건 | **70건** |
| 2초간 30회 | 30 | 300건 | **200건** |
| 0.5초 간격 10회 | 10 | 100건 | **100건** |

효과는 신호가 몰린 정도에 비례한다. 마지막 줄처럼 신호가 드문 구간에서는 감소가 없고
손실도 없다. 평상시에는 flush 주기(100 ms)만큼의 지연 외에 동작이 달라지지 않는다.

## 측정하지 못한 것

**가상 스레드 팬아웃의 효과는 수치로 증명하지 못했다.**

`measure_fanout.py`로 클라이언트 1000개를 붙여 스프레드를 쟀으나, 변경 전후 차이가
실행 간 편차(16~127 ms)에 묻혔다. 로컬 루프백에서 빠르게 읽는 클라이언트만 있으면
30바이트짜리 write가 애초에 블록되지 않아 순차와 병렬이 같기 때문이다.
측정 클라이언트가 단일 스레드 asyncio라 소켓 1000개를 순서대로 읽는 것도 영향을 준다.

`measure_slow_consumer.py`로 수신 버퍼를 줄이고 읽지 않는 클라이언트를 앞에 붙여
전송을 막으려 했으나, 3000회 발행(약 90 KB)으로는 버퍼가 차지 않았다. 발행 횟수를
30000회로 올리자 ephemeral 포트가 고갈됐다.

가상 스레드의 이득은 write가 실제로 블록될 때만 나타나므로, 증명하려면 트래픽 셰이핑
(`dnctl`/`pfctl`, sudo 필요)이나 대역폭을 조이는 중계 프록시가 필요하다.
현재 이 항목에 대해 말할 수 있는 것은 구조 변경까지이고, 성능 수치는 없다.
