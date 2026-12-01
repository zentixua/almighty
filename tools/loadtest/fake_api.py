#!/usr/bin/env python3
"""A stand-in for the Messages API (`POST /v1/messages`) for load runs of the runner's api backend without a model.

  python3 tools/loadtest/fake_api.py --port 25720 --truth truth.jsonl --log fake_api.jsonl

The runner runs unchanged (backend = "api", ANTHROPIC_BASE_URL at this server): the SDK, its retries, the tool loop,
the mod's MCP tools through the bridge, the disk store, the ledger. Only the model is replaced, by the same answers
stub.py gives the CLI backend, as tool uses: a front turn's first response comes after TURN_S (later steps after
STEP_S), `command` for night vision, then `say` to the player (the greeting, the question's answer, the facts back),
or for a build `say` "On its way!" then `handoff`; the master builds a 5x5 floor and says so; the consolidator
answers one observation. Each `say` is written to --truth when the next request shows it ran (as stub.py stamps a say
once the bridge answered), so the analysis is checked against it.

Every request is checked and logged (--log): the lane's prefix (tools and system) as a hash, where the cache
breakpoints sit, the messages' size. Usage is made up in the API's shape (cache reads for the prefix and history
already sent, a write for the rest), so the ledger's dollars are shaped like real ones but are not real."""
import argparse
import hashlib
import json
import os
import re
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import scenario  # noqa: E402

TURN_S, STEP_S, MASTER_S, CONS_S = 2.0, 0.2, 4.0, 1.0
LOCK = threading.Lock()
MEMORY = {}          # player -> the three facts (what the model would keep in its conversation)
SEEN = {}            # conversation key -> tokens already sent (for made-up cache reads)
OUT = {"truth": None, "log": None}
FAIL = {"every": 0, "n": 0}   # --fail-every N: every Nth request answers 529 (the SDK's retry, end to end)


def record(stream, **rec):
    path = OUT[stream]
    if path:
        with LOCK, open(path, "a") as f:
            f.write(json.dumps(dict(rec, t=round(time.time(), 3)), ensure_ascii=False) + "\n")


def reply_for(text, remembered):
    t = text.lower()
    for q, answers in scenario.QUESTIONS:
        if q.lower() in t:
            word = answers[0].replace(r"\b", "").replace("s?", "")
            return f"That one is {word}.", None
    if "night vision" in t:
        return "There you go: night vision for ten minutes.", "night_vision"
    if "memory check" in t:
        return "You told me: " + ", ".join(remembered) + ".", None
    return "Nice to meet you!", None


def text_of(content):
    if isinstance(content, str):
        return content
    return "\n".join(c.get("text", "") for c in content if c.get("type") == "text")


def turn_start(messages):
    """Index of the last user message that is a new message (text), and how many model steps came after it."""
    for i in range(len(messages) - 1, -1, -1):
        m = messages[i]
        if m["role"] == "user" and any(c.get("type") == "text" for c in (m["content"] if isinstance(m["content"], list) else [{"type": "text"}])):
            return i, sum(1 for x in messages[i + 1:] if x["role"] == "assistant")
    return 0, 0


def tool(name, inp, n):
    return {"type": "tool_use", "id": f"toolu_{n}_{int(time.time() * 1000) % 10 ** 8}", "name": name, "input": inp}


def front(messages, n):
    i, step = turn_start(messages)
    text = text_of(messages[i]["content"])
    d = json.loads(text.split("\n", 2)[1])
    player, lease = d["player"], d["lease"]
    words = " ".join(m["text"] for m in d["messages"])
    with LOCK:
        mem = MEMORY.setdefault(player, [])
        pet = next((p for p in scenario.PETS if p in words), None)
        if pet:
            mem[:] = [pet, next(c for c in scenario.COLOURS if f"colour is {c}" in words),
                      next(t for t in scenario.TOWNS if t in words)]
    plan = []
    if any(b.lower() in words.lower() for b in scenario.BUILDS):
        plan = [("say", {"text": "On its way!", "to": [player], "lease": lease}, {"handoff": True}),
                ("handoff", {"task": "a 5x5 cobblestone floor beside " + player}, None)]
    else:
        out, effect = reply_for(words, list(mem))
        if effect:
            plan.append(("command", {"commands": [f"effect give {player} {effect} 600"], "lease": lease}, None))
        plan.append(("say", {"text": out, "to": [player], "lease": lease}, {}))
    if 0 < step <= len(plan) and plan[step - 1][2] is not None:
        # The say asked for last time has run (its result is in this request): stamped now, as stub.py stamps a say
        # once the bridge answered it.
        record("truth", kind="say", lane="front", player=player, **plan[step - 1][2])
    time.sleep(TURN_S if step == 0 else STEP_S)
    if step < len(plan):
        name, inp, _ = plan[step]
        return [tool(name, inp, n)], "tool_use"
    return [{"type": "text", "text": ""}], "end_turn"


def master(messages, n):
    i, step = turn_start(messages)
    text = text_of(messages[i]["content"])
    lease = text.split("(lease ", 1)[1].split(";", 1)[0]
    player = text.split("Task for player ", 1)[1].split(" ", 1)[0]
    time.sleep(MASTER_S if step == 0 else STEP_S)
    if step == 0:
        return [tool("command", {"commands": [f"execute at {player} run fill ~2 ~ ~2 ~6 ~ ~6 cobblestone"],
                                 "lease": lease, "summary": "floor"}, n)], "tool_use"
    if step == 2:
        record("truth", kind="say", lane="master", player=player)
    if step == 1:
        return [tool("say", {"text": "Your floor is done.", "to": [player], "lease": lease}, n)], "tool_use"
    return [{"type": "text", "text": "Built a 5x5 cobblestone floor."}], "end_turn"


def usage(body, key):
    """Made-up usage in the API's shape: ~4 characters a token; what this conversation already sent is a cache read."""
    total = len(json.dumps(body)) // 4
    with LOCK:
        seen = SEEN.get(key, 0)
        SEEN[key] = total
    read = min(seen, total) if seen else min(total, len(json.dumps([body.get("tools"), body.get("system")])) // 4)
    return {"input_tokens": 20, "cache_read_input_tokens": read, "cache_creation_input_tokens": max(0, total - read - 20),
            "output_tokens": 60}


def breakpoints(body):
    marks = []
    for i, m in enumerate(body.get("messages") or []):
        if isinstance(m["content"], list) and any("cache_control" in c for c in m["content"]):
            marks.append(i)
    return marks


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def send(self, status, obj):
        data = json.dumps(obj).encode()
        self.send_response(status)
        self.send_header("content-type", "application/json")
        self.send_header("content-length", str(len(data)))
        if status in (429, 529):
            self.send_header("retry-after-ms", "200")
        self.end_headers()
        self.wfile.write(data)

    def do_POST(self):
        t0 = time.time()
        body = json.loads(self.rfile.read(int(self.headers.get("content-length", 0))))
        if not self.path.startswith("/v1/messages") or not (self.headers.get("x-api-key") or self.headers.get("authorization")):
            return self.send(401, {"type": "error", "error": {"type": "authentication_error", "message": "no key"}})
        with LOCK:
            FAIL["n"] += 1
            n = FAIL["n"]
        if FAIL["every"] and n % FAIL["every"] == 0:
            record("log", n=n, injected=529)
            return self.send(529, {"type": "error", "error": {"type": "overloaded_error", "message": "Overloaded"}})
        model = body["model"]
        lane = "consolidator" if "haiku" in model else "master" if "opus" in model else "front"
        msgs = body.get("messages") or []
        sysblocks = body.get("system")
        prefix = hashlib.sha256(json.dumps([body.get("tools"), sysblocks], sort_keys=True).encode()).hexdigest()[:12]
        try:
            if lane == "consolidator":
                time.sleep(CONS_S)
                content, stop = [{"type": "text", "text": json.dumps(
                    {"observations": ["talked to the GM during a load test"], "agreements": [], "drop": []})}], "end_turn"
                key = "cons"
            elif lane == "master":
                content, stop = master(msgs, n)
                key = None
            else:
                content, stop = front(msgs, n)
                first = text_of(msgs[0]["content"]) if msgs else ""
                m = re.search(r'"player": "([^"]+)"', first)
                key = "front-" + (m.group(1) if m else "?")
        except Exception as e:
            record("log", n=n, error=f"{type(e).__name__}: {e}")
            return self.send(400, {"type": "error", "error": {"type": "invalid_request_error", "message": str(e)}})
        u = usage(body, key or f"m{n}")
        record("log", n=n, lane=lane, model=model, prefix=prefix, tools=len(body.get("tools") or []),
               system_cached=bool(isinstance(sysblocks, list) and sysblocks and "cache_control" in sysblocks[-1]),
               marks=breakpoints(body), messages=len(msgs), bytes=len(json.dumps(msgs)), effort=(body.get("output_config") or {}).get("effort"),
               stop=stop, ms=int((time.time() - t0) * 1000))
        self.send(200, {"id": f"msg_{n}", "type": "message", "role": "assistant", "model": model, "content": content,
                        "stop_reason": stop, "stop_sequence": None, "usage": u})


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=25720)
    ap.add_argument("--truth")
    ap.add_argument("--log")
    ap.add_argument("--fail-every", type=int, default=0, help="answer every Nth request 529 (overloaded)")
    a = ap.parse_args()
    OUT["truth"], OUT["log"], FAIL["every"] = a.truth, a.log, a.fail_every
    srv = ThreadingHTTPServer(("127.0.0.1", a.port), Handler)
    srv.daemon_threads = True
    print(f"fake api on {a.port}", flush=True)
    srv.serve_forever()


if __name__ == "__main__":
    main()
