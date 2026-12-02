call() { uv run -q mcp/almighty.py call script "{\"code\": \"$1\"}" 2>&1 | python3 -c "import sys,json; t=sys.stdin.read(); i=t.find('{'); print(json.loads(t[i:]).get('value') if i>=0 else t.strip()[:200])"; }
TT='def t=server.getTickTimesNanos().collect{it/1e6}.sort(); [mean: (t.sum()/t.size()).round(2), p50: t[50].round(2), p95: t[95].round(2), max: t[99].round(2)]'
burst() { for i in $(seq 1 20); do curl -s -o /dev/null "$1" & done; wait; }
(cd /tmp/e65srv/world/almighty/packs && exec python3 -m http.server 25631 --bind 127.0.0.1 >/dev/null 2>&1) &
HS=$!; sleep 6
echo "baseline: $(call "$TT")"
for round in game other game other; do
  if [ $round = game ]; then U=http://127.0.0.1:25621/pack; else U=http://127.0.0.1:25631; fi
  t0=$(date +%s.%N); for k in 1 2 3; do burst $U/be3161d829e90041f0a7ac465baa43256f155ad4.zip; done; t1=$(date +%s.%N)
  echo "$round 60x50MB in $(python3 -c "print(round($t1-$t0,1))")s: $(call "$TT")"; sleep 6; echo "$round +6s: $(call "$TT")"
done
kill $HS
