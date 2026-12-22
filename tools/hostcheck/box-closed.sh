#!/usr/bin/env bash
# Closed box check (game 07.12b, D): a mind's box reads only what it is given.
#
# What it checks, on the machine the GM host runs on: it starts one box for a throwaway mind with the host's own code
# (its dist/ and packages: box.ts boxDenyRead/boxReadOnly, box-spec.ts buildSpec, box-run.js and the sandbox runtime)
# and its own config, then from inside:
#   - /srv, every folder under /home, the Crafty folders (--crafty; by default /var/opt/minecraft/crafty and
#     /srv/crafty when present, and the folders above the host's token_file up to a `crafty` one or the home,
#     e.g. ~/airstrike-server/crafty) and the host's real state_dir (the other minds) show none of the entries this user sees
#     outside, beside the folders the box is given (its own, the host's packages, [workspace] read_only), and up to
#     three readable files in each read as nothing;
#   - the mind's process still runs: the host's Claude Code binary answers `--version` inside the box.
# The box is torn down at the end (its process group is killed and the temp folder removed).
#
# The box is built as the host builds it: its config (--config, default ~/host.toml, else /etc/almighty/host.toml)
# and its environment. When the systemd unit almighty-gm-host runs the host, its Environment= (HOME, the state_dir)
# (and PATH, where a user-local bubblewrap lives) is read with `systemctl show`, the user unit
# (`systemctl --user`) first, then the system one, no root needed; --state-dir and --home set them by hand. Run it as the host's user
# where that is possible; under the unit's DynamicUser (which needs root to become), as any user who can read the host
# folder: the box's lists are the host's, while what is compared is what this user sees outside. What this user cannot
# read outside is reported as nothing to compare, never as PASS.
#
# Which code: --host-dir (default /srv/almighty-gm-host/node_modules/almighty-gm-host, else ~/almighty/mcp/gm/host), the host. The
# closed box ships in #662; to check it before installing, --from-git REF clones zentixua/almighty at REF into the
# temp folder and builds the host there (npm ci; needs network), leaving the installed host untouched.
#
# It changes nothing outside one temp folder it creates (mktemp) and removes at exit; no sudo; it does not restart or
# touch the game server or the GM host. Prints PASS/FAIL lines (INFO for context) and exits 1 on any FAIL.
#
# Usage: tools/hostcheck/box-closed.sh [--host-dir DIR | --from-git REF] [--config FILE] [--state-dir DIR] [--home DIR]
#                                       [--crafty DIR]... [--node BIN]
set -u
HERE=$(cd "$(dirname "$0")" && pwd)

HOST_DIR=""
FROM_GIT=""
CONFIG=""
NODE=node
CRAFTY=()
STATE_DIR=""
HOST_HOME=""
while [ $# -gt 0 ]; do
  case "$1" in
    --host-dir) HOST_DIR=$2; shift 2 ;;
    --from-git) FROM_GIT=$2; shift 2 ;;
    --config) CONFIG=$2; shift 2 ;;
    --crafty) CRAFTY+=("$2"); shift 2 ;;
    --state-dir) STATE_DIR=$2; shift 2 ;;
    --home) HOST_HOME=$2; shift 2 ;;
    --node) NODE=$2; shift 2 ;;
    -h|--help) sed -n '2,30p' "$0"; exit 0 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
if [ -z "$CONFIG" ]; then
  for c in "$HOME/host.toml" /etc/almighty/host.toml; do [ -e "$c" ] && { CONFIG=$c; break; }; done
fi
if [ ${#CRAFTY[@]} -eq 0 ]; then
  for c in /var/opt/minecraft/crafty /srv/crafty; do [ -e "$c" ] && CRAFTY+=("$c"); done
fi

SCRATCH=$(mktemp -d "${TMPDIR:-/tmp}/almighty-hostcheck-box.XXXXXX") || { echo "FAIL cannot create a temp folder"; exit 1; }
trap 'rm -rf -- "$SCRATCH"' EXIT
trap 'exit 130' INT TERM HUP

# The unit's environment, when the host runs under systemd: the user unit (systemctl --user) if it is loaded, else the
# system one. HOME, PATH and the host's own ALMIGHTY_* settings are taken from it, and the caller's own ALMIGHTY_*
# are dropped so they cannot stand in for the host's; an EnvironmentFile= is not read.
UNIT_PATH=""
UNIT_VARS=()
for v in $(compgen -e | grep '^ALMIGHTY_'); do unset "$v"; done
for scope in --user --system; do
  command -v systemctl >/dev/null || break
  [ "$(systemctl "$scope" show -p LoadState --value almighty-gm-host 2>/dev/null)" = loaded ] || continue
  UNIT_ENV=$(systemctl "$scope" show -p Environment --value almighty-gm-host 2>/dev/null)
  echo "INFO the ${scope#--} unit almighty-gm-host: ${UNIT_ENV:-no Environment=}"
  # One entry per line: xargs undoes systemd's quoting of values with spaces, without word splitting or globbing.
  while IFS= read -r kv; do
    case "$kv" in
      HOME=*) [ -z "$HOST_HOME" ] && HOST_HOME=${kv#HOME=} ;;
      PATH=*) UNIT_PATH=${kv#PATH=} ;;
      ALMIGHTY_HOST_STATE_DIR=*) [ -z "$STATE_DIR" ] && STATE_DIR=${kv#ALMIGHTY_HOST_STATE_DIR=} ;;
      ALMIGHTY_*=*) UNIT_VARS+=("$kv") ;;
    esac
  done < <(printf '%s' "$UNIT_ENV" | xargs -r -n1 printf '%s\n' 2>/dev/null)
  break
done

if [ -n "$FROM_GIT" ]; then
  echo "INFO building the host of zentixua/almighty $FROM_GIT in $SCRATCH/src"
  if ! git clone -q --depth 1 --branch "$FROM_GIT" https://github.com/zentixua/almighty "$SCRATCH/src" 2>/dev/null &&
     ! { git clone -q https://github.com/zentixua/almighty "$SCRATCH/src" && git -C "$SCRATCH/src" checkout -q "$FROM_GIT"; }; then
    echo "FAIL cannot fetch $FROM_GIT"; exit 1
  fi
  HOST_DIR=$SCRATCH/src/mcp/gm/host
  # npm's cache and logs stay in the temp folder too.
  export npm_config_cache=$SCRATCH/npm npm_config_logs_dir=$SCRATCH/npm-logs npm_config_update_notifier=false
  (cd "$HOST_DIR" && npm ci --silent --no-audit --no-fund >/dev/null && npm run -s build) || { echo "FAIL the host did not build"; exit 1; }
elif [ -z "$HOST_DIR" ]; then
  for d in /srv/almighty-gm-host/node_modules/almighty-gm-host "$HOME/almighty/mcp/gm/host"; do [ -d "$d/dist" ] && { HOST_DIR=$d; break; }; done
fi
if [ -z "$HOST_DIR" ] || [ ! -f "$HOST_DIR/dist/src/box.js" ]; then
  echo "FAIL no built host (dist/src/box.js) at '${HOST_DIR:-/srv/almighty-gm-host/node_modules/almighty-gm-host or ~/almighty/mcp/gm/host}': pass --host-dir"
  exit 1
fi

mkdir -p "$SCRATCH/run"
TARGETS=(/srv)
for h in /home/*/; do [ -d "$h" ] && TARGETS+=("${h%/}"); done
# Node by its full path before PATH may change to the unit's.
NODE_BIN=$(command -v "$NODE") || { echo "FAIL no node at '$NODE': pass --node"; exit 1; }
ENVS=(${UNIT_VARS[@]+"${UNIT_VARS[@]}"})
[ -n "$HOST_HOME" ] && ENVS+=("HOME=$HOST_HOME")
[ -n "$STATE_DIR" ] && ENVS+=("ALMIGHTY_HOST_STATE_DIR=$STATE_DIR")
# The host finds bubblewrap, socat and ripgrep on its own PATH (a user unit often puts ~/.local/bin first).
[ -n "$UNIT_PATH" ] && ENVS+=("PATH=$UNIT_PATH")
env ${ENVS[@]+"${ENVS[@]}"} "$NODE_BIN" "$HERE/box-closed.mjs" "$HOST_DIR" "$SCRATCH/run" "$CONFIG" "${TARGETS[@]}" ${CRAFTY[@]+"${CRAFTY[@]}"}
