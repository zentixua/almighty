#!/bin/sh
# Fake Minecraft server dir + token. Usage: setup_srv.sh <dir>
set -e
D=${1:-$TMPDIR/q9/srv}
mkdir -p "$D/config/almighty" "$D/mods" "$D/world/datapacks"
[ -f "$D/config/almighty/token" ] || { head -c32 /dev/urandom | od -An -tx1 | tr -d ' \n' > "$D/config/almighty/token"; chmod 600 "$D/config/almighty/token"; }
echo "$D"
