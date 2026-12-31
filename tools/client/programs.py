#!/usr/bin/env python3
"""Hostile programs against a real client: every file of attacks/ runs on the client that has joined a trial server, beside a
witness program that measures the client's frames. The game must play on, and the program must end as its file says.

  python3 tools/client/programs.py <server directory> [name ...]

The server is a development one (scripts/check_dev_runs.sh starts both), its agent's floor an owner: the programs are sent by
a script on it, past the policy, in the very messages the wire has. An attack is a JavaScript file; its first comments say:

  // Ends: <regex>   the reason it ends with            // Stays   it still runs after a few seconds, held to its share
  // Says: <regex>   an event it emits, as JSON
"""
import json
import pathlib
import re
import sys
import time
import urllib.request

HERE = pathlib.Path(__file__).parent
URL = "http://127.0.0.1:25650/rpc"
# The longest frame an attack may cost: a function the game waits for is cut after 2 s, everything else far earlier. The rest is that
# frame's own work, 0.3 to 0.4 s where the processor draws, and what thousands of calls cost beside the function.
WORST_MS = 2900
WITNESS = """let frames = 0, worst = 0;
on('frame', (dt) => { frames++; worst = Math.max(worst, dt); });
setInterval(() => { emit({ frames, worst: Math.round(worst) }); frames = worst = 0; }, 500);"""
# What the client says is kept in the server's memory until it is asked for.
LISTEN = """import ua.zentix.almighty.ui.UiChannel
def heard = new java.util.concurrent.ConcurrentLinkedQueue()
System.properties.put('almighty.attacks', heard)
UiChannel.programs([ready: { }, receive: { player, message -> heard.add(message.body().toString()) }] as UiChannel.Programs)
true"""
HEARD = """def heard = System.properties.get('almighty.attacks'), out = []
while (heard.peek() != null) out << heard.poll()
out"""
SEND = """import ua.zentix.almighty.ui.UiChannel
gm.sync { server ->
    def player = server.playerList.players.find { UiChannel.runsPrograms(it) }
    player != null && UiChannel.send(player, %s)
}"""


def script(token, code):
    # A block's first run loads its classes: the longest cap there is, not the default 50 ms.
    body = json.dumps({"method": "script", "params": {"code": code, "wait": 20, "sync_ms": 1000}}).encode()
    request = urllib.request.Request(URL, body, {"Authorization": "Bearer " + token, "Content-Type": "application/json"})
    # Loopback: no proxy of the environment.
    with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(request, timeout=60) as r:
        answer = json.load(r)
    result = answer.get("result") or {}
    if not answer.get("ok") or not result.get("ok"):
        raise SystemExit(f"the script did not run: {json.dumps(answer)[:2000]}")
    return result.get("value")


class Client:
    def __init__(self, token):
        self.token = token
        script(token, LISTEN)

    def send(self, message):
        # A Groovy string of its own: no $ and no backslash is read twice.
        text = json.dumps(json.dumps(message)).replace("$", "\\$")
        return script(self.token, SEND % text)

    def heard(self):
        return [json.loads(m) for m in script(self.token, HEARD)]


def attack(client, path):
    """Runs one attack; returns what went wrong, or None, and the longest frame."""
    code = path.read_text(encoding="utf-8")
    wants = dict(re.findall(r"^// (Ends|Says|Stays):? ?(.*)$", code, re.M))
    client.heard()
    client.send({"type": "program.put", "name": "attack", "rev": path.stem, "code": code, "data": {}})
    start, ended, said, beats = time.time(), None, [], []
    # One that stays has a few seconds, and more until it has said what it should.
    while ended is None and time.time() - start < (25 if "Stays" not in wants or "Says" in wants and not any(re.search(wants["Says"], x) for x in said) else 4):
        time.sleep(0.5)
        for m in client.heard():
            if m.get("name") == "witness" and m["type"] == "program.event":
                beats.append(m["event"])
            elif m.get("name") == "attack" and m["type"] == "program.event":
                said.append(json.dumps(m["event"]))
            elif m.get("name") == "attack" and m["type"] == "program.state" and m["state"] == "ended" and m["rev"] == path.stem:
                ended = m.get("reason", "")
    if ended is None:
        client.send({"type": "program.stop", "name": "attack"})
    # The game goes on after it, too.
    time.sleep(1.2)
    after = [m["event"] for m in client.heard() if m.get("name") == "witness" and m["type"] == "program.event"]
    worst = max((b["worst"] for b in beats + after), default=0)
    if not after:
        return "the client's frames stopped", worst
    if worst > WORST_MS:
        return f"a frame took {worst} ms", worst
    if "Ends" in wants and (ended is None or not re.search(wants["Ends"], ended)):
        return f"it should end with /{wants['Ends']}/: {ended!r}", worst
    if "Stays" in wants and ended is not None:
        return f"it should stay, and ended: {ended!r}", worst
    if "Says" in wants and not any(re.search(wants["Says"], s) for s in said):
        return f"it should say /{wants['Says']}/: {said[:5]}", worst
    return None, worst


def main():
    if len(sys.argv) < 2:
        raise SystemExit(__doc__)
    client = Client((pathlib.Path(sys.argv[1]) / "config/almighty/token").read_text(encoding="utf-8").strip())
    # What a run that was cut short left on the client would end the first attack of this one.
    client.send({"type": "program.stop", "name": "attack"})
    put = {"type": "program.put", "name": "witness", "rev": 0, "code": WITNESS, "data": {}}
    for _ in range(60):
        if client.send(put):
            break
        time.sleep(1)
    else:
        raise SystemExit("no client that runs programs has joined")
    deadline = time.time() + 60
    while not any(m["type"] == "program.event" for m in client.heard()):
        if time.time() > deadline:
            raise SystemExit("the witness program does not run on the client")
        time.sleep(0.5)
    failed = 0
    for path in sorted((HERE / "attacks").glob("*.js")):
        if sys.argv[2:] and path.stem not in sys.argv[2:]:
            continue
        wrong, worst = attack(client, path)
        failed += wrong is not None
        print(f"{'FAILED' if wrong else 'held  '} {path.stem:20} longest frame {worst:5.0f} ms{'  ' + wrong if wrong else ''}", flush=True)
    client.send({"type": "program.stop", "name": "witness"})
    raise SystemExit(1 if failed else 0)


if __name__ == "__main__":
    main()
