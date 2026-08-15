import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const PICKEAT_CODE = __ENV.PICKEAT_CODE || '11111111-1111-1111-1111-111111111111';
const SCENARIO = __ENV.SCENARIO || 'latency';

const SCENARIOS = {
  // 대기 없이 한 요청이 얼마나 걸리는지 본다. 병렬화의 직접 효과가 여기서 드러난다.
  latency: {
    executor: 'constant-vus',
    vus: Number(__ENV.VUS || 5),
    duration: __ENV.DURATION || '30s',
  },
  // 부하를 올리며 처리량 한계를 본다. 워커 스레드가 외부 I/O에 묶여 있는지가 여기서 드러난다.
  //
  // 최대 20 req/s로 잡아 둔 이유: 요청 한 건이 목 서버를 8번 부르므로 20 req/s = 160 calls/s이고,
  // 이 환경의 WireMock은 약 200 calls/s에서 한계에 도달한다. 그 위로 올리면 목 서버가 먼저 무너져
  // 애플리케이션을 측정할 수 없게 된다.
  // 대신 톰캣 워커를 8개로 낮춰(운영은 32) 포화 지점을 목 서버 용량 안으로 끌어온다.
  load: {
    executor: 'ramping-arrival-rate',
    startRate: 5,
    timeUnit: '1s',
    preAllocatedVUs: 100,
    maxVUs: 400,
    stages: [
      { target: 10, duration: '20s' },
      { target: 20, duration: '20s' },
      { target: 20, duration: '30s' },
    ],
  },
};

export const options = {
  scenarios: { [SCENARIO]: SCENARIOS[SCENARIO] },
  thresholds: {
    http_req_failed: ['rate<0.01'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export default function () {
  const payload = JSON.stringify({ x: 127.03, y: 37.49, radius: 500 });

  const res = http.post(
    `${BASE_URL}/api/v2/pickeats/${PICKEAT_CODE}/restaurants/location`,
    payload,
    {
      headers: { 'Content-Type': 'application/json' },
      tags: { name: 'createRestaurantsByLocation' },
    },
  );

  check(res, {
    'status is 201': (r) => r.status === 201,
  });
}
