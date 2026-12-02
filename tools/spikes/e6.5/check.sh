# usage: check.sh <mc version for mineflayer> <token file>
V=$1; export ALMIGHTY_URL=http://127.0.0.1:25661 ALMIGHTY_TOKEN_FILE=$2; R=/root/.local/state/executor/worktrees/lane-r
cd /tmp/e65t
for p in /pack/a30b30d32f416e6cfebdd442f1eb2c87d703807e.zip /pack/0000000000000000000000000000000000000000.zip /pack/../config/almighty/token /; do echo "GET $p -> $(curl -s -o /dev/null -w '%{http_code} %{size_download}' --path-as-is http://127.0.0.1:25621$p)"; done
curl -s -o big -w 'big %{http_code} %{size_download} %{speed_download}B/s ' http://127.0.0.1:25621/pack/be3161d829e90041f0a7ac465baa43256f155ad4.zip; echo "sha1 $(sha1sum big | cut -c1-40)"
node ping.js 127.0.0.1 25621
sed -i 's/^preset = .*/preset = "private"/' $(dirname $2)/policy.toml
(cd $R && uv run -q mcp/almighty.py call status >/dev/null 2>&1)
(node client.js 127.0.0.1 25621 $V PackA 14000 2>&1 | grep '^{' > a.log &)
sleep 7
OUT=$(cd $R && uv run -q mcp/almighty.py call script "{\"code\": \"ua.zentix.almighty.spike.GamePortPacks.push(server, 'PackA', 'be3161d829e90041f0a7ac465baa43256f155ad4', true, 'E6.5 spike')\"}" 2>&1 | grep -E '"value"|gm:'); echo "push: $OUT"
sleep 9; cat a.log
