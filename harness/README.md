# Live-case harness for #618 (scripted upstream, no model)

Real GM host, real box (bubblewrap via sandbox runtime), real Claude Code inside it, real relay and bridge; the only
fake is the Messages API upstream behind the relay (`fakemodel.py`), which answers each model call with the next tool
call of a case script (`mkscripts.py` -> `scripts.json`). Every tool_result Claude Code sends back is logged to
`fake.jsonl` (the evidence). Free; checks mechanics and the box, not model judgement.

Setup (as root in a container; the host itself must run as an ordinary user, Claude Code refuses bypass mode as root):
```sh
apt-get install -y bubblewrap socat ripgrep; useradd -m gmhost      # + JDK 25 for gradle, JDK 21+ for the server
./gradlew :1.21.1-neoforge:build -x test; (cd mcp/gm/host && npm ci && npm run build); (cd tools/live && npm ci)
su gmhost -c 'LIVE_SERVER=/home/gmhost/live-server python3 tools/live/server.py prepare --jar <jar> --installer <neoforge-21.1.264-installer.jar>'
# policy.toml: owners = [owner1's offline uuid]; preset friends (cases 1-4, 6) or public + [agents.gm] floor="guest" (case 5)
su gmhost -c 'LIVE_SERVER=/home/gmhost/live-server python3 tools/live/server.py start'
MC_PORT=25665 BOTS_PORT=25700 node tools/live/bots.js &; curl -XPOST localhost:25700/spawn -d '{"names":["owner1","friend1","guest1"]}'
python3 -I fakemodel.py 18080 /home/gmhost/live/scripts.json /home/gmhost/live/fake.jsonl &
python3 mkscripts.py; su gmhost -c 'nohup ./host.sh &'      # host.sh points ANTHROPIC_BASE_URL at the fake
curl -XPOST localhost:25700/chat -d '{"player":"owner1","text":"/gm #case:c1 build me a small bunker from this schematic <url>"}'
```
A line's `#case:<name>` picks the script; `rpc.py <method> <json>` calls the bridge as the measurer (`driver`).
For a REAL-model run drop the fake: give the host `CLAUDE_CODE_OAUTH_TOKEN` (claude setup-token) or `ANTHROPIC_API_KEY`
and send the same lines without `#case:`.
