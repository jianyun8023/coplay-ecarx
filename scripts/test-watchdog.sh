#!/usr/bin/env bash
# test-watchdog.sh — run a Gradle test task with a per-test progress watchdog.
#
# Shared entry for local and CI: emits module, worker, per-test START/END events + duration, and on
# "no progress" captures the last test event, process tree, CPU and a timestamped thread stack, then
# terminates only THIS run's attributable processes (TERM then KILL) and exits non-zero.
#
# Usage:
#   scripts/test-watchdog.sh [gradle args...]
#   e.g. scripts/test-watchdog.sh :common:testDebugUnitTest --tests "run.jianyun.coplay.SomeTest"
#
# Env:
#   NO_PROGRESS_SECS  seconds without a new test START/END event before declaring a hang (default 60)
#   TOTAL_SECS        hard wall-clock limit for the run, 0 = off (default 0)
#   EVIDENCE_SECS     pause before killing to let the stack arrive (default 3)
#   ARTIFACT_DIR      where evidence is written (default build/test-watchdog)
#   JAVA_BIN_DIR      dir containing jcmd/jstack (default: derived from `command -v jcmd`)
#
# It never runs `pkill java`, never touches other Gradle daemons, and never retries to hide failures.
set -u

NO_PROGRESS_SECS="${NO_PROGRESS_SECS:-60}"
TOTAL_SECS="${TOTAL_SECS:-0}"
EVIDENCE_SECS="${EVIDENCE_SECS:-3}"
ARTIFACT_DIR="${ARTIFACT_DIR:-build/test-watchdog}"
JAVA_BIN_DIR="${JAVA_BIN_DIR:-$(dirname "$(command -v jcmd 2>/dev/null || echo /usr/bin/jcmd)")}"
JCMD="$JAVA_BIN_DIR/jcmd"

REPO_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$REPO_ROOT" || exit 2
GRADLE_ARGS="$*"
mkdir -p "$ARTIFACT_DIR"
STAMP="$(date '+%Y%m%d-%H%M%S')"
RUN_DIR="$ARTIFACT_DIR/run-$STAMP"
mkdir -p "$RUN_DIR"
LOG="$RUN_DIR/gradle-console.log"
EVENTS="$RUN_DIR/events.log"
: >"$LOG"; : >"$EVENTS"

INIT_SCRIPT="$RUN_DIR/test-logging.init.gradle"
cat >"$INIT_SCRIPT" <<'GRADLE'
allprojects {
    tasks.withType(Test).configureEach {
        testLogging {
            events "started", "passed", "failed", "skipped"
            showExceptions true
            exceptionFormat "full"
        }
    }
}
GRADLE

event_re=' > .* (STARTED|PASSED|FAILED|SKIPPED)$'

# Baseline: Gradle test workers already alive (other builds must not be touched).
baseline_workers=" $(pgrep -f 'Gradle Test Executor' 2>/dev/null | tr '\n' ' ') "

echo "[watchdog] repo=$REPO_ROOT"
echo "[watchdog] run_dir=$RUN_DIR  no-progress=${NO_PROGRESS_SECS}s total=${TOTAL_SECS}s"
START_TS=$(date +%s)

# Launch Gradle. Log line-timestamped so events are self-describing.
( ./gradlew "$@" --init-script "$INIT_SCRIPT" --console=plain 2>&1 \
    | while IFS= read -r line; do printf '[%s] %s\n' "$(date '+%H:%M:%S')" "$line"; done \
    >"$LOG" ) &
GPID=$!

new_worker() {
  for p in $(pgrep -f 'Gradle Test Executor' 2>/dev/null); do
    case "$baseline_workers" in *" $p "*) ;; *) echo "$p"; return;; esac
  done
}

last_prog=$START_TS
ev_prev=0
last_event="(none yet)"
trigger=""

collect_evidence() {
  local reason="$1" worker="$2"
  local d="$RUN_DIR/hang-$STAMP"
  mkdir -p "$d"
  {
    echo "why: $reason"
    echo "elapsed_s: $(( $(date +%s) - START_TS ))"
    echo "gradle_args: $GRADLE_ARGS"
    echo "worker_pid: ${worker:-<unknown>}"
    echo "last_test_event: $last_event"
  } >"$d/summary.txt"
  cp "$LOG" "$d/gradle-console.log" 2>/dev/null
  cp "$EVENTS" "$d/events.log" 2>/dev/null
  # Process tree of this run + worker (whole system ps, filtered to our gradle subtree/worker).
  ps -axo pid,ppid,pgid,etime,pcpu,rss,command >"$d/ps-all.txt" 2>/dev/null
  if [ -n "${worker:-}" ]; then
    ps -o pid,ppid,etime,pcpu,rss,command -p "$worker" >"$d/worker.txt" 2>/dev/null || true
  fi
  # Thread stack: jcmd (<=5s) preferred; fall back to SIGQUIT so HotSpot prints to the log.
  if [ -n "${worker:-}" ] && [ -x "$JCMD" ]; then
    timeout 5 "$JCMD" "$worker" Thread.print -l >"$d/threads.txt" 2>"$d/threads.err" || true
  fi
  if [ ! -s "$d/threads.txt" ] && [ -n "${worker:-}" ]; then
    kill -3 "$worker" 2>/dev/null || true
    sleep 2
    cp "$LOG" "$d/gradle-console.log" 2>/dev/null
    sed -n '/Full thread dump/,$p' "$LOG" >"$d/threads.txt" 2>/dev/null || true
  fi
  echo "[watchdog] EVIDENCE captured in $d (worker=${worker:-?}, last_event=$last_event)"
  ls -1 "$d"
}

terminate_run() {
  local worker="$1"
  echo "[watchdog] terminating this run (worker=$worker, launcher=$GPID); TERM then KILL"
  [ -n "${worker:-}" ] && kill -TERM "$worker" 2>/dev/null || true
  kill -TERM "$GPID" 2>/dev/null || true
  for _ in 1 2 3 4 5 6 7 8 9 10; do
    kill -0 "$GPID" 2>/dev/null || [ -n "${worker:-}" ] && kill -0 "$worker" 2>/dev/null || break
    sleep 0.5
  done
  [ -n "${worker:-}" ] && kill -KILL "$worker" 2>/dev/null || true
  kill -KILL "$GPID" 2>/dev/null || true
}

while kill -0 "$GPID" 2>/dev/null; do
  now=$(date +%s)
  ev=$(grep -cE "$event_re" "$LOG" 2>/dev/null || echo 0)
  if [ "$ev" != "$ev_prev" ]; then
    ev_prev=$ev
    last_prog=$now
    last_event=$(grep -E "$event_re" "$LOG" | tail -1)
    desc=${last_event#* > }; status=${desc##* }; name=${desc% $status}
    [ -n "$name" ] && printf '%s\t%s\t%s\n' "$now" "$name" "$status" >>"$EVENTS"
    if [ -z "${WORKER_SEEN:-}" ]; then w="$(new_worker | head -1)"; if [ -n "$w" ]; then WORKER_SEEN="$w"; echo "[watchdog] worker=$w"; fi; fi
  fi
  if [ $(( now - last_prog )) -ge "$NO_PROGRESS_SECS" ]; then
    trigger="no-progress(${NO_PROGRESS_SECS}s)"
    break
  fi
  if [ "$TOTAL_SECS" -gt 0 ] && [ $(( now - START_TS )) -ge "$TOTAL_SECS" ]; then
    trigger="total-time(${TOTAL_SECS}s)"
    break
  fi
  sleep 1
done

if [ -n "$trigger" ]; then
  worker="$(new_worker | head -1)"
  collect_evidence "$trigger" "$worker"
  sleep "$EVIDENCE_SECS"
  terminate_run "$worker"
  echo "[watchdog] FAILED (watchdog): $trigger — artifacts under $RUN_DIR"
  exit 124
fi

wait "$GPID"; rc=$?
END_TS=$(date +%s)
echo "[watchdog] finished in $(( END_TS - START_TS ))s, gradle rc=$rc"
# Per-test START/END + duration (robust to fast tests).
python3 "$REPO_ROOT/scripts/watchdog-summary.py" "$LOG"
exit "$rc"
