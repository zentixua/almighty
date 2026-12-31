---
paths:
  - "mcp/gm/**"
  - "tools/live/**"
---

# GM host and live measurement

Read the folder's README first; the overview is [harness.md](../../contributing/architecture/harness.md).
What of Claude Code is switched off and why, and the weekly look at the Agent SDK:
[claude-code-parity.md](../../contributing/architecture/claude-code-parity.md); a change to a mind's options, tools or
environment updates its row.

- GM host tests (no model, no server): `npm ci && npm test` in `mcp/gm/host/` (TypeScript; `npm run build` to `dist/`).
- Live measurement scores and the load gate's verdict: `python3 -m unittest discover -s tools/live/tests` (no server,
  no model). The gate's thresholds (`gate.py`) are a release promise: change them only with a reason in the PR.
- The server decides addressing, rights and the deny list for every harness; a harness never re-implements them.
- The host speaks only the host protocol (`host.*` on `/rpc`) and reads no words: routing, scopes, files, the fence
  and the inbox are the mod's. A new host behaviour that needs a field changes the protocol on both sides; the fake
  bridge in `mcp/gm/host/test/fakes.ts` must speak what the mod speaks.
- Never run a real model from tests: `npm test` uses the fake Claude Code (the host's stub, `src/stub.ts`), and
  `engine.test.ts` the real one against a fake model on a local port. The load
  gate runs the real host with `stub_claude` set (stub minds, no model); never make the stub a default or an
  environment switch an owner could leave on. A live check points the minds at a real
  server and costs money (below).
- A real-model run costs Artem money: run one only when the task needs it, and say what it cost.
- A live run (`tools/live`) shares the box: check `free -g` first, never hold the Gradle lock while a server runs, and
  stop processes by their recorded PID (`server.py stop`, the host's child), never `pkill -f` (it matches its own
  shell). Score from what the run recorded (the mod's streams and audit, the host's log, the transcripts); a driver
  that needs a control the host lacks uses the mod's own lever first (`mind.close`, `events`) or Claude Code's own setting
  or variable (check 2 starts the host with one to have a conversation compacted), else the smallest host control with a
  test.
