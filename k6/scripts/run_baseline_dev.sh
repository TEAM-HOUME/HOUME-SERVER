#!/bin/bash
# dev 기준선 측정 실행기. dev 가용 메모리를 주기적으로 확인해서 부족하거나 값을 못 읽으면 k6를 중단한다.
# 사용: CONFIRM_DEV_BASELINE=true k6/scripts/run_baseline_dev.sh   (dev를 함께 쓰는 팀원에게 사전 공지 후 실행)
# 전제: ssh 별칭 houme-dev 로 접속 가능해야 한다 (메모리 감시용).
# 환경변수: MIN_AVAIL_MB(중단 기준, 기본 100), START_MIN_MB(시작 기준, 기본 150),
#           GUARD_INTERVAL_SEC(확인 간격, 기본 10), MAX_READ_FAILS(연속 읽기 실패 허용 횟수, 기본 3)
set -u
[ "${CONFIRM_DEV_BASELINE:-}" = "true" ] || { echo "CONFIRM_DEV_BASELINE=true 를 설정하세요"; exit 1; }
DIR=$(cd "$(dirname "$0")" && pwd)
SCENARIO="$DIR/../scenarios/baseline_read_apis.js"
MIN_AVAIL_MB=${MIN_AVAIL_MB:-100}
START_MIN_MB=${START_MIN_MB:-150}
GUARD_INTERVAL_SEC=${GUARD_INTERVAL_SEC:-10}
MAX_READ_FAILS=${MAX_READ_FAILS:-3}
export CONFIRM_DEV_BASELINE=true
# 결과 JSON은 레포에 섞이지 않도록 기본 위치를 임시 디렉터리로 둔다 (OUT 환경변수로 변경 가능)
export OUT="${OUT:-${TMPDIR:-/tmp}/baseline_result_$(date +%Y%m%d_%H%M).json}"

# 연결뿐 아니라 원격 명령이 멈춰도 SSH_TIMEOUT_SEC 안에 실패로 처리한다 (macOS 에는 timeout 이 없어 perl alarm 사용)
SSH_TIMEOUT_SEC=${SSH_TIMEOUT_SEC:-8}
avail_mb() { perl -e 'alarm shift; exec @ARGV' "$SSH_TIMEOUT_SEC" ssh -o ConnectTimeout=5 -o BatchMode=yes -o ServerAliveInterval=2 -o ServerAliveCountMax=2 houme-dev "free -m | awk 'NR==2{print \$7}'" 2>/dev/null; }
is_num() { [[ "${1:-}" =~ ^[0-9]+$ ]]; }

# 시작 전에 감시가 실제로 동작하는지 확인한다. 값을 못 읽으면 감시 없이 부하를 보내지 않는다.
FIRST=$(avail_mb)
if ! is_num "$FIRST"; then
  echo "[guard] 시작 전 dev 메모리를 읽지 못했습니다(ssh houme-dev 확인). 감시 없이는 실행하지 않습니다."; exit 1
fi
if [ "$FIRST" -lt "$START_MIN_MB" ]; then
  echo "[guard] dev 가용 메모리 ${FIRST}MB < 시작 기준 ${START_MIN_MB}MB. 실행하지 않습니다."; exit 1
fi
echo "[guard] 시작 전 dev 가용 메모리: ${FIRST}MB"

K6_PID=""; GUARD_PID=""
cleanup() { [ -n "$GUARD_PID" ] && kill "$GUARD_PID" 2>/dev/null; [ -n "$K6_PID" ] && kill -INT "$K6_PID" 2>/dev/null; }
trap 'cleanup; wait 2>/dev/null; exit 130' INT TERM

k6 run "$SCENARIO" &
K6_PID=$!

( FAILS=0
  while kill -0 $K6_PID 2>/dev/null; do
    sleep "$GUARD_INTERVAL_SEC"
    AVAIL=$(avail_mb)
    if is_num "$AVAIL"; then
      FAILS=0
      echo "[guard] dev available memory: ${AVAIL}MB"
      if [ "$AVAIL" -lt "$MIN_AVAIL_MB" ]; then
        echo "[guard] 가용 메모리 ${MIN_AVAIL_MB}MB 미만 → k6 중단"; kill -INT $K6_PID; break
      fi
    else
      FAILS=$((FAILS+1))
      echo "[guard] 메모리 값을 읽지 못함 (${FAILS}/${MAX_READ_FAILS})"
      if [ "$FAILS" -ge "$MAX_READ_FAILS" ]; then
        echo "[guard] 감시 불가 상태가 이어져 k6 중단"; kill -INT $K6_PID; break
      fi
    fi
  done ) &
GUARD_PID=$!

wait $K6_PID; RC=$?
kill $GUARD_PID 2>/dev/null
trap - INT TERM
echo "k6 종료 코드: $RC / 결과 파일: $OUT"
exit $RC
