---
paths:
  - "mcp/gm/**"
  - "tools/live/**"
---

# GM host and live measurement

Read the folder's README first; the overview is [harness.md](../../docs/architecture/harness.md).

- GM host tests (no model, no server): `npm ci && npm test` in `mcp/gm/host/` (TypeScript; `npm run build` to `dist/`).
- Live measurement scores and the load gate's verdict: `python3 -m unittest discover -s tools/live/tests` (no server,
  no model). The gate's thresholds (`gate.py`) are a release promise: change them only with a reason in the PR.
- The server decides addressing, rights and the deny list for every harness; a harness never re-implements them.
- The host speaks only the host protocol (`host.*` on `/rpc`, C5) and reads no words: routing, scopes, files, the fence
  and the inbox are the mod's. A new host behaviour that needs a field changes the protocol on both sides; the fake
  bridge in `mcp/gm/host/test/fakes.ts` must speak what the mod speaks.
- Never run a real model from tests: `npm test` uses the fake Claude Code (the host's stub, `src/stub.ts`). The load
  gate runs the real host with `stub_claude` set (stub minds, no model); never make the stub a default or an
  environment switch an owner could leave on. A live check points the minds at a real
  server and costs money (below).
- A real-model run costs Artem money: run one only when the task needs it, and say what it cost.
- A live run (`tools/live`) shares the box: check `free -g` first, never hold the Gradle lock while a server runs, and
  stop processes by their recorded PID (`server.py stop`, the host's child), never `pkill -f` (it matches its own
  shell). Score from what the run recorded (the mod's streams and audit, the host's log, the transcripts); a driver
  that needs a control the host lacks uses the mod's own lever first (`mind.close`, `events`), else the smallest host
  control with a test (the control socket).
- Every model run spends the running agent's own account: a launcher that starts `claude` (directly or through the
  host) takes `CLAUDE_CODE_OAUTH_TOKEN` from its nearest ancestor process that has it (`tools/live/common.py`
  `executor_token`), passes it to its children, and refuses to start without it. Never print or store the token.
