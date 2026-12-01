#!/usr/bin/env python3
"""SPIKE Q2 on a dedicated server: write the spike datapack, enable/disable it through the console, and measure how long
the server thread stops answering (bridge `status` latency, polled every 70 ms) and until the pack is live.

  pack_reload_probe.py <server_dir> <bridge_port> [rounds]
"""
import json, pathlib, sys, threading, time, urllib.request

srv, port = pathlib.Path(sys.argv[1]), int(sys.argv[2])
rounds = int(sys.argv[3]) if len(sys.argv) > 3 else 3
token = (srv / "config/almighty/token").read_text().strip()


def rpc(method, params=None, timeout=60, worker="control"):
    # Two workers: the bridge limits calls per worker (calls_per_minute, 1200).
    req = urllib.request.Request(f"http://127.0.0.1:{port}/rpc", json.dumps({"method": method, "params": params or {}}).encode(),
                                 {"Authorization": f"Bearer {token}", "Content-Type": "application/json", "X-Almighty-Worker": worker})
    return json.loads(urllib.request.urlopen(req, timeout=timeout).read())


def write_pack():
    root = srv / "world/datapacks/almighty-spike"
    files = {
        "pack.mcmeta": '{"pack":{"pack_format":48,"description":"spike"}}',
        "data/spike/function/load.mcfunction": "scoreboard objectives add spike dummy\n",
        "data/spike/function/tick.mcfunction": "scoreboard players add #t spike 1\n",
        "data/minecraft/tags/function/load.json": '{"values":["spike:load"]}',
        "data/minecraft/tags/function/tick.json": '{"values":["spike:tick"]}',
        "data/spike/recipe/stick_from_dirt.json": '{"type":"minecraft:crafting_shapeless","ingredients":[{"item":"minecraft:dirt"}],"result":{"id":"minecraft:stick","count":1}}',
        "data/spike/loot_table/chests/spike.json": '{"pools":[{"rolls":1,"entries":[{"type":"minecraft:item","name":"minecraft:diamond"}]}]}',
    }
    for rel, text in files.items():
        p = root / rel
        p.parent.mkdir(parents=True, exist_ok=True)
        p.write_text(text)


def live():
    r = rpc("script", {"code": "server.functions.get(ResourceLocation.parse('spike:tick')).isPresent()"})
    return r["result"].get("value")


def console(cmd):
    with open(srv / "console", "w") as c:
        c.write(cmd + "\n")


def measure(cmd, want, script=None):
    lat, stop = [], threading.Event()

    def probe():
        while not stop.is_set():
            t = time.monotonic()
            try:
                rpc("status", timeout=120, worker="probe")
            except Exception:
                pass
            lat.append((t, time.monotonic() - t))
            time.sleep(0.07)

    th = threading.Thread(target=probe)
    th.start()
    time.sleep(2)
    base = max(l for _, l in lat)
    t0 = time.monotonic()
    if cmd:
        console(cmd)
    else:
        rpc("script", {"code": script})
    while live() != want:
        time.sleep(0.1)
    t1 = time.monotonic()
    time.sleep(2)
    stop.set()
    th.join()
    during = [l for t, l in lat if t >= t0 - 0.5]
    return {"cmd": cmd or "off-thread " + ("enable" if want else "disable"), "live_after_ms": round((t1 - t0) * 1000), "status_max_ms_base": round(base * 1000), "status_max_ms_reload": round(max(during) * 1000)}


write_pack()
console("datapack list")
time.sleep(3)
ASYNC = "ua.zentix.almighty.spike.Packs.reloadAsync(server, 'file/almighty-spike', %s)"
for i in range(rounds):
    print(json.dumps(measure('datapack enable "file/almighty-spike"', True)), flush=True)
    print(json.dumps(measure('datapack disable "file/almighty-spike"', False)), flush=True)
    print(json.dumps(measure(None, True, ASYNC % "true")), flush=True)
    print(json.dumps(measure(None, False, ASYNC % "false")), flush=True)
