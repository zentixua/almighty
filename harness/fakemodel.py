#!/usr/bin/env python3
"""A scripted stand-in for the Messages API: real Claude Code (in its real box) runs the tool calls a case script
names, so the box, the relay, the bridge and the journal are exercised with no model. Every request and every
tool_result is logged to LOG (JSON lines) as evidence.

Case scripts live in SCRIPTS (a JSON file: {"<case>": [{"tool": "Bash", "input": {...}}, ...]}). A mind's case is the
first `#case:<name>` found in the conversation's user text. Step n is the n-th tool_use of the conversation. After the
last step the turn ends with text. Requests without tools (titles, summaries, WebFetch's small model) get plain text.
"""
import json
import os
import re
import sys
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = int(sys.argv[1])
SCRIPTS = sys.argv[2]
LOG = sys.argv[3]
lock = threading.Lock()


def log(rec):
    rec["t"] = time.time()
    with lock, open(LOG, "a") as f:
        f.write(json.dumps(rec) + "\n")


def texts(content):
    if isinstance(content, str):
        return [content]
    out = []
    for b in content or []:
        if b.get("type") == "text":
            out.append(b.get("text", ""))
        elif b.get("type") == "tool_result":
            c = b.get("content")
            out.extend(texts(c) if isinstance(c, list) else [str(c)])
    return out


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *a):
        pass

    def do_GET(self):
        body = json.dumps({"data": [], "has_more": False}).encode()
        self.send_response(200)
        self.send_header("content-type", "application/json")
        self.send_header("content-length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        n = int(self.headers.get("content-length") or 0)
        req = json.loads(self.rfile.read(n) or b"{}")
        if self.path.startswith("/v1/messages/count_tokens"):
            return self.json({"input_tokens": 100})
        msgs = req.get("messages", [])
        tools = [t.get("name") for t in req.get("tools", [])]
        case, step, envelope = None, 0, ""
        for m in msgs:
            if m["role"] == "user":
                c = m["content"]
                plain = [c] if isinstance(c, str) else [b.get("text", "") for b in c or [] if b.get("type") == "text"]
                for t in plain:
                    found = re.findall(r"#case:([\w-]+)", t)
                    if found:
                        case, step, envelope = found[-1], 0, t[-600:]
            else:
                for b in m["content"] if isinstance(m["content"], list) else []:
                    if b.get("type") == "tool_use":
                        step += 1
        # the last tool results, for the log
        last = msgs[-1] if msgs else {}
        results = [b for b in (last.get("content") if isinstance(last.get("content"), list) else [])
                   if b.get("type") == "tool_result"]
        if results:
            log({"case": case, "step": step, "results": [{"is_error": r.get("is_error"), "text": "\n".join(texts(r.get("content") if isinstance(r.get("content"), list) else [{"type": "text", "text": str(r.get("content"))}]))[:4000]} for r in results]})
        scripts = json.load(open(SCRIPTS))
        main = "Bash" in tools or any(t.startswith("mcp__almighty") for t in tools)
        if case and main and case in scripts and step < len(scripts[case]):
            s = scripts[case][step]
            if s["tool"] not in tools:
                log({"case": case, "step": step, "missing_tool": s["tool"], "tools": tools, "envelope": envelope})
                return self.reply(req, text=f"tool {s['tool']} is not available to me", tool=None)
            log({"case": case, "step": step, "call": s, "tools_count": len(tools), **({"envelope": envelope, "tools": tools} if step == 0 else {})})
            return self.reply(req, text=None, tool=(s["tool"], s["input"]))
        if main and case:
            log({"case": case, "step": step, "end": True, "tools": tools})
        return self.reply(req, text="ok", tool=None)

    def json(self, obj, code=200):
        body = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("content-type", "application/json")
        self.send_header("content-length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def reply(self, req, text, tool):
        model = req.get("model", "claude-fake")
        mid = "msg_" + uuid.uuid4().hex[:20]
        usage = {"input_tokens": 10, "output_tokens": 5, "cache_creation_input_tokens": 0, "cache_read_input_tokens": 0}
        blocks = []
        if text:
            blocks.append({"type": "text", "text": text})
        if tool:
            blocks.append({"type": "tool_use", "id": "toolu_" + uuid.uuid4().hex[:20], "name": tool[0], "input": tool[1]})
        stop = "tool_use" if tool else "end_turn"
        if not req.get("stream"):
            return self.json({"id": mid, "type": "message", "role": "assistant", "model": model, "content": blocks,
                              "stop_reason": stop, "stop_sequence": None, "usage": usage})
        evs = [("message_start", {"type": "message_start", "message": {"id": mid, "type": "message", "role": "assistant",
                                                                       "model": model, "content": [], "stop_reason": None,
                                                                       "stop_sequence": None, "usage": usage}})]
        for i, b in enumerate(blocks):
            if b["type"] == "text":
                evs.append(("content_block_start", {"type": "content_block_start", "index": i, "content_block": {"type": "text", "text": ""}}))
                evs.append(("content_block_delta", {"type": "content_block_delta", "index": i, "delta": {"type": "text_delta", "text": b["text"]}}))
            else:
                evs.append(("content_block_start", {"type": "content_block_start", "index": i, "content_block": {"type": "tool_use", "id": b["id"], "name": b["name"], "input": {}}}))
                evs.append(("content_block_delta", {"type": "content_block_delta", "index": i, "delta": {"type": "input_json_delta", "partial_json": json.dumps(b["input"])}}))
            evs.append(("content_block_stop", {"type": "content_block_stop", "index": i}))
        evs.append(("message_delta", {"type": "message_delta", "delta": {"stop_reason": stop, "stop_sequence": None}, "usage": {"output_tokens": 5}}))
        evs.append(("message_stop", {"type": "message_stop"}))
        body = "".join(f"event: {e}\ndata: {json.dumps(d)}\n\n" for e, d in evs).encode()
        self.send_response(200)
        self.send_header("content-type", "text/event-stream")
        self.send_header("content-length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


ThreadingHTTPServer(("127.0.0.1", PORT), H).serve_forever()
