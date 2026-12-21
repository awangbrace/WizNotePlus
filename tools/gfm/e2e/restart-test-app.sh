#!/usr/bin/env bash
# Restart the real WizNotePlus desktop app for the GFM E2E live smoke.
#
# Defaults (all overridable):
#   WIZ_BIN      ../build/src/WizNotePlus           (relative to the repo root)
#   WIZ_DISPLAY  :98                                (exported as DISPLAY)
#   WIZ_PROFILE  /tmp/wizsplit_tmp/WizNote          (WebEngine page/tmp profile)
#   WIZ_LOG      /tmp/wizsplit_app.log
#   WIZ_PORT     9223                               (QTWEBENGINE_REMOTE_DEBUGGING)
#   WIZ_HOME     /tmp/wizsplit_home                 (HOME containing .wiznote test account)
#   WIZ_TMPDIR   dirname(WIZ_PROFILE)               (= /tmp/wizsplit_tmp)
#
# Usage:
#   bash tools/gfm/e2e/restart-test-app.sh          # stop matching test app, start, wait for CDP
#   bash tools/gfm/e2e/restart-test-app.sh stop     # stop matching test app only
#
# Only same-user WizNotePlus processes whose command line carries the exact
# --wiz-e2e-profile=<WIZ_PROFILE> marker are stopped; other instances are left
# alone.
#
# The test profile uses an offline dummy login (no server credentials): a tiny
# LD_PRELOAD connect() blocker keeps background sync from rejecting that dummy
# password and logging the test session out. Set WIZ_OFFLINE=0 to run online.
set -euo pipefail

E2E_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$E2E_DIR/../../.." && pwd)"

WIZ_BIN="${WIZ_BIN:-../build/src/WizNotePlus}"
case "$WIZ_BIN" in
  /*) ;;
  *) WIZ_BIN="$REPO_ROOT/$WIZ_BIN" ;;
esac
WIZ_DISPLAY="${WIZ_DISPLAY:-:98}"
WIZ_PROFILE="${WIZ_PROFILE:-/tmp/wizsplit_tmp/WizNote}"
WIZ_LOG="${WIZ_LOG:-/tmp/wizsplit_app.log}"
WIZ_PORT="${WIZ_PORT:-9223}"
WIZ_HOME="${WIZ_HOME:-/tmp/wizsplit_home}"
WIZ_TMPDIR="${WIZ_TMPDIR:-$(dirname "$WIZ_PROFILE")}"
WIZ_OFFLINE="${WIZ_OFFLINE:-1}"
WIZ_STOP_TIMEOUT="${WIZ_STOP_TIMEOUT:-8}"
WIZ_START_TIMEOUT="${WIZ_START_TIMEOUT:-30}"

PROFILE_ARG="--wiz-e2e-profile=$WIZ_PROFILE"
MY_UID="$(id -u)"

matching_pids() {
  local p
  pgrep -u "$MY_UID" -x WizNotePlus 2>/dev/null | while IFS= read -r p; do
    # Match the exact argv element (NUL-separated in /proc/PID/cmdline); a
    # substring test would confuse .../WizNote with .../WizNote2.
    if tr '\0' '\n' 2>/dev/null < "/proc/$p/cmdline" | grep -Fqx -- "$PROFILE_ARG"; then
      printf '%s\n' "$p"
    fi
  done
}

stop_app() {
  local pids=() remain=() i
  mapfile -t pids < <(matching_pids)
  if [ "${#pids[@]}" -eq 0 ]; then
    echo "[restart-test-app] no matching WizNotePlus process for $WIZ_PROFILE"
    return 0
  fi
  echo "[restart-test-app] stopping PID(s): ${pids[*]}"
  kill -TERM "${pids[@]}" 2>/dev/null || true
  remain=("${pids[@]}")
  i=0
  while [ "$i" -lt $((WIZ_STOP_TIMEOUT * 10)) ]; do
    mapfile -t remain < <(matching_pids)
    if [ "${#remain[@]}" -eq 0 ]; then
      break
    fi
    sleep 0.1
    i=$((i + 1))
  done
  if [ "${#remain[@]}" -ne 0 ]; then
    # With a zero/negative timeout the loop never runs; re-check matching_pids
    # so an already-exited process is not killed and a surviving one is.
    mapfile -t remain < <(matching_pids)
    if [ "${#remain[@]}" -ne 0 ]; then
      echo "[restart-test-app] force killing PID(s): ${remain[*]}"
      kill -KILL "${remain[@]}" 2>/dev/null || true
      sleep 0.3
      mapfile -t remain < <(matching_pids)
      if [ "${#remain[@]}" -ne 0 ]; then
        echo "[restart-test-app] could not stop PID(s): ${remain[*]}" >&2
        return 1
      fi
    fi
  fi
  return 0
}

if [ "${1:-}" = "stop" ] || [ "${1:-}" = "--stop" ]; then
  stop_app
  exit $?
fi

if [ ! -x "$WIZ_BIN" ]; then
  echo "[restart-test-app] WizNotePlus binary not found or not executable: $WIZ_BIN" >&2
  exit 1
fi

stop_app

mkdir -p "$WIZ_HOME" "$WIZ_TMPDIR"
rm -f "$WIZ_TMPDIR"/qipc_* 2>/dev/null || true

BLOCK_FLAG="$WIZ_TMPDIR/wiz-e2e-block_net"
BLOCK_LIB="$WIZ_TMPDIR/wiz-e2e-blocknet.so"
unset LD_PRELOAD || true
APP_LD_PRELOAD=""
if [ "$WIZ_OFFLINE" != "0" ] && [ "$WIZ_OFFLINE" != "false" ]; then
  touch "$BLOCK_FLAG"
  cc -shared -fPIC -O2 -DOFFLINE_FLAG="\"$BLOCK_FLAG\"" -x c - -o "$BLOCK_LIB" -ldl <<'EOF'
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <sys/socket.h>
#include <unistd.h>
#ifndef OFFLINE_FLAG
#define OFFLINE_FLAG "/tmp/wizsplit_tmp/wiz-e2e-block_net"
#endif
int connect(int fd, const struct sockaddr *addr, socklen_t len) {
    static int (*real_connect)(int, const struct sockaddr *, socklen_t) = 0;
    if (!real_connect) real_connect = dlsym(RTLD_NEXT, "connect");
    if (addr && (addr->sa_family == AF_INET || addr->sa_family == AF_INET6) &&
        access(OFFLINE_FLAG, F_OK) == 0) {
        errno = ENETUNREACH;
        return -1;
    }
    return real_connect(fd, addr, len);
}
EOF
  APP_LD_PRELOAD="$BLOCK_LIB"
else
  rm -f "$BLOCK_FLAG"
fi

: > "$WIZ_LOG"
BUILD_SRC="$(dirname "$WIZ_BIN")"
REPO_PARENT="$(cd "$REPO_ROOT/.." && pwd)"
SYSROOT_LIB="$REPO_PARENT/sysroot/usr/lib/x86_64-linux-gnu"

(
  cd "$BUILD_SRC"
  export DISPLAY="$WIZ_DISPLAY"
  export HOME="$WIZ_HOME"
  export TMPDIR="$WIZ_TMPDIR"
  export LD_LIBRARY_PATH="$SYSROOT_LIB:$BUILD_SRC${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
  export QTWEBENGINE_CHROMIUM_FLAGS="${QTWEBENGINE_CHROMIUM_FLAGS:---disable-dev-shm-usage --no-sandbox --disable-gpu}"
  export QTWEBENGINE_REMOTE_DEBUGGING="$WIZ_PORT"
  if [ -n "$APP_LD_PRELOAD" ]; then
    export LD_PRELOAD="$APP_LD_PRELOAD"
  else
    unset LD_PRELOAD || true
  fi
  exec setsid "$WIZ_BIN" "$PROFILE_ARG"
) >"$WIZ_LOG" 2>&1 </dev/null &
disown 2>/dev/null || true

deadline=$((SECONDS + WIZ_START_TIMEOUT))
while [ "$SECONDS" -lt "$deadline" ]; do
  if curl -fsS --max-time 1 "http://127.0.0.1:$WIZ_PORT/json/version" >/dev/null 2>&1; then
    echo "[restart-test-app] WizNotePlus CDP is ready at http://127.0.0.1:$WIZ_PORT"
    exit 0
  fi
  sleep 0.2
done

echo "[restart-test-app] timed out waiting for http://127.0.0.1:$WIZ_PORT/json/version" >&2
if [ -f "$WIZ_LOG" ]; then
  tail -n 30 "$WIZ_LOG" >&2 || true
fi
exit 1
