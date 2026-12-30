#!/usr/bin/env bash
# The development server and client of one node start, and the client joins the server: ./gradlew :<node>:runServer up to the
# open bridge, which comes after every mod's own start (#857), then :<node>:runClient into that server's world. GameTest
# starts neither: a client that cannot load the mod is seen only here. Then hostile programs run on that client, and it must
# play on (tools/client/programs.py). The game exits with 0 after a crash too, so the
# logs decide. The client needs a screen: without one it runs in Xvfb, drawn by Mesa on the processor.
# Usage: scripts/check_dev_runs.sh <node>
set -euo pipefail
cd "$(dirname "$0")/.."
node=$1
logs=$(mktemp -d)
pids=()
trap 'for p in "${pids[@]}"; do kill -- "-$p" 2> /dev/null || true; done; rm -rf "$logs"' EXIT

fail() {
  echo "::error::$node: $1"
  shift
  tail -n 80 "$@"
  exit 1
}

# Waits up to $1 seconds for the line $2 in the log $3, while the run $4 lives and its log $5 tells of no fatal error (a
# client whose mods failed to load stays open and shows them).
await() {
  for _ in $(seq "$1"); do
    if grep -q "$2" "$3"; then return 0; fi
    if grep -q '/FATAL\]' "$5" || ! kill -0 "$4" 2> /dev/null; then return 1; fi
    sleep 1
  done
  return 1
}

# Starts a Gradle run in a session of its own, so that the end takes the game along with Gradle.
start() {
  local log=$1
  shift
  setsid "$@" -Dorg.gradle.configureondemand=true --no-daemon --console=plain < /dev/null > "$log" 2>&1 &
  pids+=($!)
}

server=run/$node/server client=run/$node/client
mkdir -p "$server" "$client"
# Both folders are a developer's own too: what is there stays. The check needs the server on this machine alone and
# without accounts or a whitelist (the development client is in neither), and the client past its first-start screen.
[ -f "$server/eula.txt" ] || echo 'eula=true' > "$server/eula.txt"
[ -f "$server/server.properties" ] || printf 'server-ip=127.0.0.1\nonline-mode=false\nwhite-list=false\nlevel-type=minecraft\\:flat\n' > "$server/server.properties"
# The programs are sent by a script of the server's agent, which the server's owner may run: the agent of this check too.
[ -f "$server/config/almighty/policy.toml" ] || { mkdir -p "$server/config/almighty"
  printf 'preset = "friends"\n[agents.gm]\nceiling = "owner"\nfloor = "owner"\n' > "$server/config/almighty/policy.toml"; }
[ -f "$client/options.txt" ] || printf 'onboardAccessibility:false\npauseOnLostFocus:false\nsoundCategory_master:0.0\n' > "$client/options.txt"

start "$logs/server" ./gradlew ":$node:runServer"
await 300 'Almighty bridge listening' "$logs/server" "$!" "$logs/server" || fail "runServer did not start" "$logs/server"
echo "$node: the server starts"

screen=()
# 26.4's window (SDL) asks for an sRGB framebuffer, which Xvfb offers through EGL only, not through GLX.
[ -n "${DISPLAY:-}" ] || screen=(env SDL_VIDEO_FORCE_EGL=1 xvfb-run -a -s '-screen 0 854x480x24')
start "$logs/client" "${screen[@]}" ./gradlew ":$node:runClient" -PquickPlay=127.0.0.1
await 300 'joined the game' "$logs/server" "$!" "$logs/client" || fail "runClient did not join the server ($server/server.properties needs online-mode=false and no whitelist)" "$logs/server" "$logs/client"
echo "$node: the client starts and joins"
python3 tools/client/programs.py "$server" || fail "a program harmed the client" "$logs/client"
echo "$node: hostile programs are held"
