---
paths:
  - "mcp/gm/**"
  - "tools/loadtest/**"
  - "tools/replay/**"
---

# GM host, load test and replay

Read the folder's README first; the overview is [harness.md](../../docs/architecture/harness.md).

- GM host tests (no model, no server): `npm ci && npm test` in `mcp/gm/host/` (TypeScript; `npm run build` to `dist/`).
- Load-test tests: `python3 -m unittest discover -s tools/loadtest/tests`; replay labels:
  `python3 -m unittest discover -s tools/replay/tests`.
- The server decides addressing, rights and the deny list for every harness; a harness never re-implements them.
- The host speaks only the host protocol (`host.*` on `/rpc`, C5) and reads no words: routing, scopes, files, the fence
  and the inbox are the mod's. A new host behaviour that needs a field changes the protocol on both sides; the fake
  bridge in `mcp/gm/host/test/fakes.ts` must speak what the mod speaks.
- Never run a real model from tests: `npm test` uses the fake Claude Code. A live check points the minds at a real
  server and costs money (below).
- A real-model run costs Artem money: run one only when the task needs it, and say what it cost.
