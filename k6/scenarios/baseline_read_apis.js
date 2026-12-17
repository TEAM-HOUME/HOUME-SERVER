import http from 'k6/http';
import { check, sleep, fail } from 'k6';
import exec from 'k6/execution';

// p95 기준선 측정용: 인증이 필요 없는 읽기 API 2개를 VU 1 -> 3 -> 5 단계로 약하게 호출한다.
// 대상 서버(dev)가 1 vCPU / 가용 메모리 약 200MB라서 일부러 낮은 부하만 쓴다.
// 이미지 생성은 비용 때문에 새로 재지 않고 기존 k6 결과를 인용한다.
// 측정 전에 짧은 워밍업(결과 제외)을 돌려 캐시가 비어 있는 첫 호출이 p95를 부풀리지 않게 한다.
const BASE_URL = (__ENV.BASE_URL || 'https://dev.houme.kr').replace(/\/$/, '');
const STEP_DURATION = __ENV.STEP_DURATION || '2m';
const WARMUP_DURATION = __ENV.WARMUP_DURATION || '20s';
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
  { name: 'vu1', vus: 1 },
  { name: 'vu3', vus: 3 },
  { name: 'vu5', vus: 5 },
];

// 지원 형식은 '30s', '2m' 뿐이다. 그 외 값은 시작 시간 계산이 틀어지므로 실행 전에 거부한다.
function seconds(d) {
  const m = /^(\d+)(s|m)$/.exec(d);
  if (!m) fail(`지원하지 않는 duration 입니다: ${d} (예: 30s, 2m)`);
  return Number(m[1]) * (m[2] === 'm' ? 60 : 1);
}
const stepSec = seconds(STEP_DURATION);
const warmupSec = seconds(WARMUP_DURATION);
const GRACE_SEC = 30; // gracefulStop 과 동일. 진행 중 요청이 끝날 때까지 기다린 뒤 다음 단계를 시작해 VU 가 겹치지 않게 한다.
const GAP_SEC = 5;

const scenarios = {
  warmup: { executor: 'constant-vus', vus: 1, duration: WARMUP_DURATION, gracefulStop: `${GRACE_SEC}s` },
};
STEPS.forEach((s, i) => {
  scenarios[s.name] = {
    executor: 'constant-vus',
    vus: s.vus,
    duration: STEP_DURATION,
    startTime: `${warmupSec + GRACE_SEC + GAP_SEC + i * (stepSec + GRACE_SEC + GAP_SEC)}s`, // 앞 구간의 유예 종료 후 시작
    gracefulStop: `${GRACE_SEC}s`,
  };
});

// 안전장치: 측정 구간에서 에러율 5% 초과 또는 p95 5초 초과 시 자동 중단 (워밍업은 제외)
const thresholds = {
  'http_req_failed{phase:measure}': [{ threshold: 'rate<0.05', abortOnFail: true, delayAbortEval: '20s' }],
  'http_req_duration{phase:measure}': [{ threshold: 'p(95)<5000', abortOnFail: true, delayAbortEval: '20s' }],
  // 워밍업에서 절반 넘게 실패하면 서버 상태가 비정상이므로 측정 전에 중단
  'http_req_failed{phase:warmup}': [{ threshold: 'rate<0.5', abortOnFail: true, delayAbortEval: '10s' }],
};
// 결과표용 서브메트릭 (통과 기준이 아니라 값을 만들기 위한 항목)
STEPS.forEach((s) => {
  Object.keys(APIS).forEach((api) => {
    thresholds[`http_req_duration{api:${api},step:${s.name}}`] = ['max>=0'];
    thresholds[`http_reqs{api:${api},step:${s.name}}`] = ['count>=0'];
    thresholds[`http_req_failed{api:${api},step:${s.name}}`] = ['rate>=0'];
  });
});

export const options = { scenarios, thresholds, summaryTrendStats: ['avg', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'] };

export default function () {
  const step = exec.scenario.name;
  const phase = step === 'warmup' ? 'warmup' : 'measure';
  const names = Object.keys(APIS);
  const api = names[exec.scenario.iterationInTest % names.length];
  const res = http.get(`${BASE_URL}${APIS[api]}`, {
    tags: { api, step, phase },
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
      const c = data.metrics[`http_reqs{api:${api},step:${s.name}}`];
      const e = data.metrics[`http_req_failed{api:${api},step:${s.name}}`];
      if (!m) return;
      const v = m.values;
      rows.push({
        api, step: s.name, vus: s.vus, count: c ? c.values.count : null, errorRate: e ? e.values.rate : null,
        avg: v.avg, p50: v.med, p90: v['p(90)'], p95: v['p(95)'], p99: v['p(99)'], max: v.max,
      });
    });
  });
  const f = data.metrics['http_req_failed{phase:measure}'];
  const failed = f ? f.values.rate : null;
  const out = { baseUrl: BASE_URL, stepDuration: STEP_DURATION, warmupDuration: WARMUP_DURATION, errorRate: failed, rows };
  const line = (r) =>
    `${r.api.padEnd(20)} ${r.step.padEnd(4)} n=${String(r.count).padEnd(4)} p50=${r.p50.toFixed(0)}ms p95=${r.p95.toFixed(0)}ms p99=${r.p99.toFixed(0)}ms max=${r.max.toFixed(0)}ms err=${r.errorRate === null ? 'n/a' : (r.errorRate * 100).toFixed(1) + '%'}`;
  const text = [
    '--- 기준선 요약 (단위 ms, 클라이언트 측정, 워밍업 제외) ---',
    ...rows.map(line),
    '표본이 작아 p99는 사실상 max에 가깝습니다. n(호출 수)을 함께 보고 해석하세요.',
    `에러율: ${failed === null ? 'n/a' : (failed * 100).toFixed(2) + '%'}`,
  ].join('\n') + '\n';
  return { stdout: text, [__ENV.OUT || 'baseline_result.json']: JSON.stringify(out, null, 2) };
}
