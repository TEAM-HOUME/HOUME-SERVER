#!/bin/bash
# dev 기준선 측정 실행기. 가용 메모리를 10초마다 확인해서 100MB 미만이면 k6를 중단한다.
# 사용: CONFIRM_DEV_BASELINE=true k6/scripts/run_baseline_dev.sh   (dev를 함께 쓰는 팀원에게 사전 공지 후 실행)
# 전제: ssh 별칭 houme-dev 로 접속 가능해야 한다 (메모리 감시용).
set -u
[ "${CONFIRM_DEV_BASELINE:-}" = "true" ] || { echo "CONFIRM_DEV_BASELINE=true 를 설정하세요"; exit 1; }
DIR=$(cd "$(dirname "$0")" && pwd)
SCENARIO="$DIR/../scenarios/baseline_read_apis.js"
export CONFIRM_DEV_BASELINE=true
# 결과 JSON은 레포에 섞이지 않도록 기본 위치를 임시 디렉터리로 둔다 (OUT 환경변수로 변경 가능)
export OUT="${OUT:-${TMPDIR:-/tmp}/baseline_result_$(date +%Y%m%d_%H%M).json}"

k6 run "$SCENARIO" &
K6_PID=$!

( while kill -0 $K6_PID 2>/dev/null; do
    AVAIL=$(ssh -o ConnectTimeout=5 houme-dev "free -m | awk 'NR==2{print \$7}'" 2>/dev/null)
    echo "[guard] dev available memory: ${AVAIL:-?}MB"
    if [ -n "${AVAIL:-}" ] && [ "$AVAIL" -lt 100 ]; then
      echo "[guard] 가용 메모리 100MB 미만 → k6 중단"; kill -INT $K6_PID; break
    fi
    sleep 10
  done ) &
GUARD_PID=$!

wait $K6_PID; RC=$?
kill $GUARD_PID 2>/dev/null
echo "k6 종료 코드: $RC / 결과 파일: $OUT"
exit $RC
