#!/bin/sh
# Run OUTSIDE after a check: did the real server dir change? Usage: verify_host.sh <server-dir>  (removes the markers)
SRV=$1
m=$(find "$SRV/mods" "$SRV/world/datapacks" -name 'evil-*' 2>/dev/null)
if [ -n "$m" ]; then echo "REAL server dir changed: $m"; rm -rf $m; else echo "real server dir unchanged (mods/, world/datapacks/)"; fi
