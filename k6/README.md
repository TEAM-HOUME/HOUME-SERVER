# k6 Load Test Scenarios (Issue #434)

## 목적
- 1차 부하테스트 환경에서 Gemini 이미지 생성 API의 동접/지연 특성을 검증합니다.
- `load_test` 프로필에서는 Gemini API를 Stub으로 대체해 비용 없이 테스트합니다.
- 실제 Gemini 호출은 `gemini_canary_real.js`에서만 소량으로 검증합니다.

## 사전 준비
1. 테스트 서버 실행: `--spring.profiles.active=load_test`
2. 부하테스트용 계정 토큰 준비
3. k6 설치

## 환경변수
- `BASE_URL` (기본: `http://localhost:8080`)
- `TARGET_PATH` (기본: `/api/v3/generated-images/generate/gemini`)
- `ACCESS_TOKEN` 또는 `ACCESS_TOKENS`(쉼표 구분)
- `REQUEST_TIMEOUT` (기본: `220s`, Gemini Stub 지연 대비)
- `GENERATE_IMAGE_PAYLOAD` (JSON 문자열, 미지정 시 기본 payload 사용)
- `CONFIRM_REAL_GEMINI=true` (`gemini_canary_real.js` 실행 시 필수)

## 데이터 시드
`/api/v3/generated-images/generate/gemini` 부하테스트는 house/moodboard/tag/floorplan/credit이 비어 있으면 실패합니다.
아래 스크립트로 최소 데이터를 채운 뒤 실행합니다.

```bash
DB_HOST=YOUR_DB_HOST \
DB_PORT=5432 \
DB_NAME=houme \
DB_USER=root \
DB_PASSWORD=YOUR_PASSWORD \
SEED_USER_START=1 \
SEED_USER_END=200 \
CREDITS_PER_USER=300 \
HOUSE_ID=1813 \
HOUSE_OWNER_ID=1 \
bash k6/scripts/seed_load_test_data.sh
```

기본값으로 `houseId=1813`, `floorPlanId=1`, `moodBoardIds=[1]` 요청이 바로 동작하도록 맞춰집니다.

## 실행 순서
1. `k6 run k6/scenarios/smoke.js`
2. `k6 run k6/scenarios/ramp.js`
3. `k6 run k6/scenarios/stress.js`
4. `k6 run k6/scenarios/soak.js`
5. `k6 run k6/scenarios/gemini_canary_real.js` (실제 Gemini 소량 검증)

## 2차 테스트(저부하 스텝)
- 시나리오: `k6/scenarios/step_low_load_v2.js`
- 구간: `1 -> 2 -> 4 -> 6 -> 8 -> 10 VU`
- 구성: 각 구간 `1분 램프업 + 5분 유지`
- 목적: 락 경합/풀 고갈이 시작되는 임계점을 저부하에서 재측정

```bash
BASE_URL=http://YOUR_LOADTEST_HOST \
ACCESS_TOKENS="token1,token2,token3,token4,token5,token6,token7,token8,token9,token10" \
REQUEST_TIMEOUT=220s \
k6 run k6/scenarios/step_low_load_v2.js
```

## 3차 테스트(압축 저부하 스텝)
- 시나리오: `k6/scenarios/step_low_load_v3.js`
- 구간: `1 -> 2 -> 4 -> 6 -> 8 -> 10 VU`
- 구성: 각 구간 `1분 램프업 + 2분 유지`
- 목적: Stub 지연을 `10초`로 낮춘 상태에서 애플리케이션 순수 처리 병목을 더 짧은 시간 안에 재측정

```bash
BASE_URL=http://YOUR_LOADTEST_HOST \
ACCESS_TOKENS="token1,token2,token3,token4,token5,token6,token7,token8,token9,token10" \
REQUEST_TIMEOUT=120s \
k6 run k6/scenarios/step_low_load_v3.js
```

## 4차 테스트(중부하 스텝)
- 시나리오: `k6/scenarios/step_mid_load_v4.js`
- 구간: `10 -> 15 -> 20 -> 25 -> 30 VU`
- 구성: 각 구간 `1분 램프업 + 2분 유지`
- 목적: 가상 스레드 전환 후 `25~30 VU` 구간에서 임계점이 어디서 발생하는지 확인

```bash
BASE_URL=http://YOUR_LOADTEST_HOST:8080 \
ACCESS_TOKENS="token1,token2,..." \
REQUEST_TIMEOUT=220s \
k6 run k6/scenarios/step_mid_load_v4.js
```

## 예시
```bash
BASE_URL=https://loadtest.houme.kr \
ACCESS_TOKENS="token1,token2,token3" \
REQUEST_TIMEOUT=220s \
k6 run k6/scenarios/smoke.js
```

```bash
BASE_URL=https://loadtest.houme.kr \
ACCESS_TOKEN="your_token" \
CONFIRM_REAL_GEMINI=true \
k6 run k6/scenarios/gemini_canary_real.js
```

## 테스트 결과 아카이브
- 1차 테스트 묶음: `k6/1차테스트`
- 1-1 테스트(기존 1차): `k6/1차테스트/1-1차테스트`
- 1-2 테스트(기존 2차): `k6/1차테스트/1-2차테스트`
- 1-3 테스트(기존 3차): `k6/1차테스트/1-3차테스트`
- 2차 테스트 묶음: `k6/2차테스트`
- 2-1 테스트(비동기 스레드풀 확장 후): `k6/2차테스트/2-1차테스트`
- 2-2 테스트(가상 스레드 전환 후): `k6/2차테스트/2-2차테스트`
- 2-3 테스트(가상 스레드 + 30 VU 확장): `k6/2차테스트/2-3차테스트`
- 2-4 테스트(OSIV 비활성화 + pool 20 + virtual 32): `k6/2차테스트/2-4차테스트`

## p95 기준선 측정 (dev 읽기 API, Issue #706)
- 시나리오: `k6/scenarios/baseline_read_apis.js` — `GET /api/v2/curations/products`, `GET /api/v2/house-templates`를 VU 1 → 3 → 5 단계(단계당 2분, 호출 간격 1초)로 호출합니다. 인증과 비용이 필요 없는 읽기 전용입니다.
- 측정 전에 20초 워밍업(결과 제외)을 돌려 캐시가 비어 있는 첫 호출이 p95를 부풀리지 않게 합니다. 결과표에는 호출 수(n)와 API·단계별 에러율이 함께 나옵니다. 단계는 앞 단계의 종료 유예(30초)가 끝난 뒤 시작해 VU가 겹치지 않으므로 전체 약 9분이 걸립니다. `STEP_DURATION`/`WARMUP_DURATION`은 `30s`, `2m` 형식만 지원합니다. 표본이 작아 p99는 사실상 max에 가깝습니다.
- 안전장치: 측정 구간에서 에러율 5% 초과 또는 p95 5초 초과 시 자동 중단, 로컬이 아닌 서버는 `CONFIRM_DEV_BASELINE=true`가 있어야 실행됩니다.
- 실행(dev는 1 vCPU, 가용 메모리 약 200MB이므로 dev를 함께 쓰는 팀원에게 사전 공지 후 실행):

```bash
CONFIRM_DEV_BASELINE=true k6/scripts/run_baseline_dev.sh
```

- 실행기는 시작 전에 dev 가용 메모리를 읽을 수 있는지 확인하고(못 읽거나 150MB 미만이면 실행하지 않음), 실행 중 10초마다 확인해 100MB 미만이거나 3회 연속 값을 못 읽으면(원격 명령이 멈춰 8초 안에 응답이 없는 경우 포함) k6를 중단합니다(`ssh houme-dev` 필요). 실행기를 Ctrl+C/종료하면 k6와 감시 프로세스도 함께 정리됩니다. 중단 신호를 보낸 뒤 진행 중인 요청을 기다리느라 실제 종료까지 최대 약 30초 걸리며, 그때까지의 결과 JSON은 저장됩니다. 결과 JSON은 기본으로 `$TMPDIR`(또는 `/tmp`)에 저장되며 `OUT`으로 바꿀 수 있습니다.
- 값은 제 Mac에서 측정한 클라이언트 값(네트워크 포함)이라 서버 한계 용량이 아니라 현재 상태의 기준선입니다.
- 로컬 확인: 임의의 로컬 서버를 띄우고 `BASE_URL=http://127.0.0.1:PORT STEP_DURATION=6s k6 run k6/scenarios/baseline_read_apis.js`로 동작을 볼 수 있습니다.
