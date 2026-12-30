#!/usr/bin/env bash
# The development server of one node starts (#857): ./gradlew :<node>:runServer up to the open bridge, which comes after every
# mod's own start. The game exits with 0 after a crash too, so the log decides. Usage: scripts/check_run_server.sh <node>
set -euo pipefail
cd "$(dirname "$0")/.."
node=$1
dir=run/$node/server
log=$(mktemp)
mkdir -p "$dir"
[ -f "$dir/eula.txt" ] || echo 'eula=true' > "$dir/eula.txt"
[ -f "$dir/server.properties" ] || printf 'server-ip=127.0.0.1\nlevel-type=minecraft\\:flat\n' > "$dir/server.properties"
# A session of its own, so that the end takes the game along with Gradle.
setsid ./gradlew ":$node:runServer" -Dorg.gradle.configureondemand=true --no-daemon --console=plain < /dev/null > "$log" 2>&1 &
run=$!
trap 'kill -- "-$run" 2> /dev/null || true; rm -f "$log"' EXIT
for _ in $(seq 300); do
  if grep -q 'Almighty bridge listening' "$log"; then echo "$node: the server starts"; exit 0; fi
  if ! kill -0 "$run" 2> /dev/null; then break; fi
  sleep 1
done
echo "::error::$node: runServer did not start"
tail -n 80 "$log"
exit 1
