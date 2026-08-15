#!/usr/bin/env bash
#
# 위치 기반 식당 검색 부하 테스트 실행기.
#
#   ./loadtest/run.sh <라벨> [시나리오]
#
# 시나리오는 latency(기본) 또는 load. 결과는 loadtest/results/<라벨>-<시나리오>.{json,txt}에 남는다.
# 앞서 docker compose -p pickeat-loadtest -f docker/docker-compose.loadtest.yml up -d 로 스택이 떠 있어야 한다.
#
# JAR 환경변수로 실행할 jar를 바꿀 수 있다. 개선 전후를 비교할 때 쓴다.
#   JAR=/path/to/baseline.jar ./loadtest/run.sh baseline latency
set -euo pipefail

LABEL="${1:?라벨을 지정하세요 (예: baseline, virtual-thread)}"
SCENARIO="${2:-latency}"

BACKEND_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$BACKEND_DIR"

JAR="${JAR:-$BACKEND_DIR/build/libs/backend-0.0.1-SNAPSHOT.jar}"
APP_PORT="${APP_PORT:-8090}"
MYSQL_PORT="${MYSQL_PORT:-3308}"
REDIS_PORT="${REDIS_PORT:-6380}"
MOCK_URL="${MOCK_URL:-http://localhost:8081}"
PICKEAT_CODE="11111111-1111-1111-1111-111111111111"

RESULTS_DIR="$BACKEND_DIR/loadtest/results"
mkdir -p "$RESULTS_DIR"
APP_LOG="$RESULTS_DIR/$LABEL-$SCENARIO.app.log"

echo "==> 목 서버 확인 (죽은 목 서버는 전량 폴백을 유발해 측정을 조용히 망친다)"
curl -fs "$MOCK_URL/v2/local/search/keyword.json?query=x&size=10" > /dev/null \
  || { echo "목 서버에 접근할 수 없습니다: $MOCK_URL"; exit 1; }

echo "==> DB 초기화 (앞선 실행이 남긴 식당 행을 지운다. 테이블 크기가 인서트 시간에 섞이지 않게 한다)"
docker exec -i loadtest-mysql mysql -uroot -proot pickeat_db < loadtest/seed.sql 2>/dev/null

echo "==> 토큰 버킷 초기화 (앞선 실행이 쓰고 남긴 토큰이 다음 측정에 섞이지 않게 한다)"
docker exec loadtest-redis redis-cli --no-raw DEL $(docker exec loadtest-redis redis-cli KEYS 'pickeat:ratelimit:*' | tr '\n' ' ') > /dev/null 2>&1 || true

echo "==> 애플리케이션 기동: $JAR"
java -jar "$JAR" \
  --server.port="$APP_PORT" \
  --spring.profiles.active=local \
  --spring.datasource.url="jdbc:mysql://localhost:$MYSQL_PORT/pickeat_db?rewriteBatchedStatements=true" \
  --spring.flyway.url="jdbc:mysql://localhost:$MYSQL_PORT/pickeat_db" \
  --spring.data.redis.port="$REDIS_PORT" \
  --external.kakao.map.baseUrl="$MOCK_URL" \
  --external.google.map.baseUrl="$MOCK_URL" \
  --spring.jpa.show-sql=false \
  --logging.level.root=WARN \
  --management.endpoints.web.exposure.include=health,metrics,prometheus \
  ${EXTRA_ARGS:-} \
  > "$APP_LOG" 2>&1 &
APP_PID=$!
trap 'kill $APP_PID 2>/dev/null || true' EXIT

echo -n "==> 헬스체크 대기"
for _ in $(seq 1 60); do
  if curl -fs "http://localhost:$APP_PORT/actuator/health" > /dev/null 2>&1; then break; fi
  echo -n "."
  sleep 1
done
echo " up"

echo "==> 워밍업 (JIT/커넥션 초기화 비용이 측정에 섞이지 않게 한다)"
for _ in $(seq 1 20); do
  curl -s -o /dev/null -X POST \
    "http://localhost:$APP_PORT/api/v2/pickeats/$PICKEAT_CODE/restaurants/location" \
    -H 'Content-Type: application/json' -d '{"x":127.03,"y":37.49,"radius":500}'
done

echo "==> 워밍업이 남긴 행 정리"
docker exec -i loadtest-mysql mysql -uroot -proot pickeat_db < loadtest/seed.sql 2>/dev/null

echo "==> k6 실행: 시나리오=$SCENARIO"
# 임계치를 넘겨 k6가 비정상 종료해도 지표는 남겨야 하므로 종료 코드를 삼킨다.
k6 run \
  --env "BASE_URL=http://localhost:$APP_PORT" \
  --env "PICKEAT_CODE=$PICKEAT_CODE" \
  --env "SCENARIO=$SCENARIO" \
  --summary-export "$RESULTS_DIR/$LABEL-$SCENARIO.json" \
  loadtest/k6/location-search.js 2>&1 | tee "$RESULTS_DIR/$LABEL-$SCENARIO.txt" || true

echo "==> 애플리케이션 지표 저장"
curl -s "http://localhost:$APP_PORT/actuator/prometheus" \
  | grep -E "restaurant_search|resilience4j_circuitbreaker_state|hikaricp_connections_(pending|timeout)|http_server_requests_seconds" \
  > "$RESULTS_DIR/$LABEL-$SCENARIO.metrics.txt" || true

echo "==> 결과: $RESULTS_DIR/$LABEL-$SCENARIO.*"
