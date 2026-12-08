#!/usr/bin/env bash
# Disk cap check (game 07.12b, V): what the GM host's disk sweep sees of a killed Bash task's output.
#
# What it checks, on the machine the GM host runs on:
#   1. A background writer like a mind's Bash task (its own process group, writing into a folder shaped like a mind's
#      `tmp/claude-<uid>/<cwd>/<session>/tasks/<id>.output`) is killed with SIGKILL to its group, as Claude Code ends a
#      task: does the file stay, and does it stop growing?
#   2. The size the host's sweep reports for that folder (mcp/gm/host/src/box.ts `diskBytes`: every entry's
#      `lstat` blocks x 512, links not followed) counts the file.
#   3. A file deleted while its writer still runs: what the sweep sees (only names) against what the disk holds.
#   4. Optional, read-only: each existing mind's folder under the host's state_dir (`--state-dir`, default
#      /var/lib/almighty-gm-host; skipped when this user cannot read it) against `--cap-mb` (the host's
#      `[workspace] disk_mb`, default 2048), and its largest task output files.
# Not replayed: Claude Code's own eviction of a task's output (it needs a model turn); 1-3 show what the sweep can and
# cannot see whichever way Claude Code ends a task.
#
# It changes nothing outside one temp folder it creates (mktemp) and removes at exit; no sudo; it does not touch the
# game server, the GM host or any mind. Prints PASS/FAIL lines (INFO for measurements) and exits 1 on any FAIL.
#
# Usage: tools/hostcheck/disk-cap.sh [--state-dir DIR] [--cap-mb N] [--seconds N (1-10, default 3)]
set -u

STATE_DIR=/var/lib/almighty-gm-host
CAP_MB=2048
SECONDS_TO_WRITE=3
while [ $# -gt 0 ]; do
  case "$1" in
    --state-dir) STATE_DIR=$2; shift 2 ;;
    --cap-mb) CAP_MB=$2; shift 2 ;;
    --seconds) SECONDS_TO_WRITE=$2; shift 2 ;;
    -h|--help) sed -n '2,22p' "$0"; exit 0 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
# The writers fill the temp folder at ~50 MiB/s (it may be RAM): at most 10 s.
case "$SECONDS_TO_WRITE" in ''|*[!0-9]*) echo "--seconds takes a whole number" >&2; exit 2 ;; esac
[ "$SECONDS_TO_WRITE" -gt 10 ] && SECONDS_TO_WRITE=10
[ "$SECONDS_TO_WRITE" -lt 1 ] && SECONDS_TO_WRITE=1

FAILED=0
pass() { echo "PASS $*"; }
fail() { echo "FAIL $*"; FAILED=1; }
info() { echo "INFO $*"; }
mib() { echo $(( $1 / 1024 / 1024 )); }

# The sweep's sum: allocated 512-byte blocks of every entry, the folder itself included, links not followed
# (GNU find's %b is st_blocks, which is what Node's lstat `blocks` reads).
sweep_bytes() { find "$1" -printf '%b\n' 2>/dev/null | awk '{s+=$1} END {printf "%d", s*512}'; }
allocated() { echo $(( $(stat -c %b "$1") * $(stat -c %B "$1") )); }

SCRATCH=$(mktemp -d "${TMPDIR:-/tmp}/almighty-hostcheck-disk.XXXXXX") || { echo "FAIL cannot create a temp folder"; exit 1; }
WRITER=""
cleanup() {
  [ -n "$WRITER" ] && kill -KILL -- "-$WRITER" 2>/dev/null
  rm -rf -- "$SCRATCH"
}
trap cleanup EXIT
trap 'exit 130' INT TERM HUP

# A mind's folder as the host lays it out (box-spec.ts mindDirs) with Claude Code's task folder inside its tmp.
ROOT=$SCRATCH/minds/hostcheck
TASKS=$ROOT/tmp/claude-$(id -u)/-work/00000000-0000-4000-8000-000000000000/tasks
mkdir -p "$ROOT/work" "$ROOT/home" "$ROOT/claude" "$TASKS"
OUT=$TASKS/bhostcheck.output

# Its own session and process group, like a Bash task's shell; writes ~1 MiB every 20 ms.
start_writer() { # $1: the script
  setsid sh -c "$1" </dev/null >/dev/null 2>&1 &
  WRITER=$!
  sleep 0.2
}

# --- 1 and 2: killed writer ------------------------------------------------------------------------------------------
start_writer "while :; do head -c 1048576 /dev/zero; sleep 0.02; done > '$OUT'"
sleep "$SECONDS_TO_WRITE"
kill -KILL -- "-$WRITER" 2>/dev/null
wait "$WRITER" 2>/dev/null
WRITER=""
sleep 0.5
if [ -e "$OUT" ]; then
  a=$(stat -c %s "$OUT"); sleep 1.5; b=$(stat -c %s "$OUT")
  info "killed task output: $(mib "$b") MiB written in ${SECONDS_TO_WRITE}s, file left at $OUT"
  pass "a killed task's output file stays on disk until something removes it (only Claude Code's eviction or the mind can)"
  [ "$a" = "$b" ] && pass "the file stops growing once its process group is killed" \
                  || fail "the file still grows after its process group was killed ($a -> $b bytes)"
  have=$(allocated "$OUT"); seen=$(sweep_bytes "$ROOT")
  info "the file holds $(mib "$have") MiB on disk; the sweep's sum over the mind's folder is $(mib "$seen") MiB"
  [ "$seen" -ge "$have" ] && pass "the sweep's sum counts the file (box.ts diskBytes sees it)" \
                          || fail "the sweep's sum ($seen bytes) is below the file's own blocks ($have bytes)"
else
  fail "the killed writer's file is gone, though nothing removed it"
fi
rm -f -- "$OUT"

# --- 3: deleted while still written ----------------------------------------------------------------------------------
start_writer "exec 3> '$OUT'; while :; do head -c 1048576 /dev/zero >&3; sleep 0.02; done"
sleep 0.3
rm -f -- "$OUT"
sleep "$SECONDS_TO_WRITE"
held=0
for fd in /proc/[0-9]*/fd/*; do
  t=$(readlink "$fd" 2>/dev/null) || continue
  case "$t" in "$OUT (deleted)") s=$(stat -L -c '%b %B' "$fd" 2>/dev/null) && held=$(( ${s% *} * ${s#* } )) ;; esac
done
seen=$(sweep_bytes "$ROOT")
info "a file deleted while its writer runs: the disk holds $(mib "$held") MiB for it, the sweep sees $(mib "$seen") MiB"
info "(the sweep reads names only: such a file costs disk until its writer ends, which Claude Code's 5 GB task limit or a kill does)"
kill -KILL -- "-$WRITER" 2>/dev/null
wait "$WRITER" 2>/dev/null
WRITER=""

# --- 4: the existing minds, read-only --------------------------------------------------------------------------------
if [ -d "$STATE_DIR/minds" ] && [ -r "$STATE_DIR/minds" ] && [ -x "$STATE_DIR/minds" ]; then
  for m in "$STATE_DIR"/minds/*/; do
    [ -d "$m" ] || continue
    name=$(basename "$m")
    used=$(sweep_bytes "$m")
    if [ "$used" -gt $(( CAP_MB * 1024 * 1024 )) ]; then
      fail "mind $name: its folder holds $(mib "$used") MiB, over disk_mb = $CAP_MB (the sweep stops a running box once per growth of a tenth of the cap)"
    else
      pass "mind $name: its folder holds $(mib "$used") MiB of $CAP_MB"
    fi
    find "$m" -path '*/tasks/*' -type f -size +100M -printf '%s %p\n' 2>/dev/null | sort -rn | head -5 | while read -r s p; do
      info "mind $name: task output $(mib "$s") MiB: $p"
    done
  done
else
  info "skipped the existing minds: $STATE_DIR/minds is not readable by $(id -un) (the host's DynamicUser owns it; pass --state-dir)"
fi

exit $FAILED
