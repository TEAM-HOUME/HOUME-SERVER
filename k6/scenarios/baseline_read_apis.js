import http from 'k6/http';
import { check, sleep, fail } from 'k6';
import exec from 'k6/execution';

// p95 기준선 측정용: 인증이 필요 없는 읽기 API 2개를 VU 1 -> 3 -> 5 단계로 약하게 호출한다.
// 대상 서버(dev)가 1 vCPU / 가용 메모리 약 200MB라서 일부러 낮은 부하만 쓴다.
// 이미지 생성은 비용 때문에 새로 재지 않고 기존 k6 결과를 인용한다.
const BASE_URL = (__ENV.BASE_URL || 'https://dev.houme.kr').replace(/\/$/, '');
const STEP_DURATION = __ENV.STEP_DURATION || '2m';
const IS_LOCAL = /^https?:\/\/(127\.0\.0\.1|localhost)(:|\/|$)/.test(BASE_URL);

// 실수로 다른 서버에 쏘지 않도록 로컬이 아니면 확인 플래그를 요구한다.
if (!IS_LOCAL && (__ENV.CONFIRM_DEV_BASELINE || '').toLowerCase() !== 'true') {
  fail('로컬이 아닌 서버에 부하를 보내려면 CONFIRM_DEV_BASELINE=true 를 설정하세요.');
}

const APIS = {
  curations_products: '/api/v2/curations/products',
  house_templates: '/api/v2/house-templates',
};
const STEPS = [
  { name: 'vu1', vus: 1, startTime: '0s' },
  { name: 'vu3', vus: 3, startTime: null },
  { name: 'vu5', vus: 5, startTime: null },
];

function seconds(d) {
  const m = /^(\d+)(s|m)$/.exec(d);
  return m ? Number(m[1]) * (m[2] === 'm' ? 60 : 1) : 120;
}
const stepSec = seconds(STEP_DURATION);

const scenarios = {};
STEPS.forEach((s, i) => {
  scenarios[s.name] = {
    executor: 'constant-vus',
    vus: s.vus,
    duration: STEP_DURATION,
    startTime: `${i * (stepSec + 10)}s`, // 단계 사이 10초 간격
    gracefulStop: '30s',
  };
});

// 안전장치: 에러율 5% 초과 또는 전체 p95 5초 초과 시 자동 중단
const thresholds = {
  http_req_failed: [{ threshold: 'rate<0.05', abortOnFail: true, delayAbortEval: '20s' }],
  http_req_duration: [{ threshold: 'p(95)<5000', abortOnFail: true, delayAbortEval: '20s' }],
};
// 결과표용 서브메트릭 (통과 기준이 아니라 값을 만들기 위한 항목)
STEPS.forEach((s) => {
  Object.keys(APIS).forEach((api) => {
    thresholds[`http_req_duration{api:${api},step:${s.name}}`] = ['max>=0'];
  });
});

export const options = { scenarios, thresholds, summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'] };

export default function () {
  const step = exec.scenario.name;
  const names = Object.keys(APIS);
  const api = names[exec.scenario.iterationInTest % names.length];
  const res = http.get(`${BASE_URL}${APIS[api]}`, {
    tags: { api, step },
    headers: { 'User-Agent': 'houme-k6-baseline' },
    timeout: '30s',
  });
  check(res, { 'status 200': (r) => r.status === 200 });
  sleep(1);
}

export function handleSummary(data) {
  const rows = [];
  STEPS.forEach((s) => {
    Object.keys(APIS).forEach((api) => {
      const m = data.metrics[`http_req_duration{api:${api},step:${s.name}}`];
      if (!m) return;
      const v = m.values;
      rows.push({ api, step: s.name, vus: s.vus, count: null, avg: v.avg, p50: v.med, p90: v['p(90)'], p95: v['p(95)'], p99: v['p(99)'], max: v.max });
    });
  });
  const failed = data.metrics.http_req_failed ? data.metrics.http_req_failed.values.rate : null;
  const out = { baseUrl: BASE_URL, stepDuration: STEP_DURATION, errorRate: failed, rows };
  const line = (r) => `${r.api.padEnd(20)} ${r.step.padEnd(4)} p50=${r.p50.toFixed(0)}ms p95=${r.p95.toFixed(0)}ms p99=${r.p99.toFixed(0)}ms max=${r.max.toFixed(0)}ms`;
  const text = ['--- 기준선 요약 (단위 ms, 클라이언트 측정) ---', ...rows.map(line), `에러율: ${failed === null ? 'n/a' : (failed * 100).toFixed(2) + '%'}`].join('\n') + '\n';
  return { stdout: text, [__ENV.OUT || 'baseline_result.json']: JSON.stringify(out, null, 2) };
}
