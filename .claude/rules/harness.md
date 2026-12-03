---
paths:
  - "mcp/gm/**"
  - "tools/loadtest/**"
  - "tools/replay/**"
---

# GM kit, runner, load test and replay

Read the folder's README first; the overview is [harness.md](../../docs/architecture/harness.md).

- Runner tests (no model, no server): `python3 -m unittest discover -s mcp/gm/runner/tests`.
- Load-test tests: `python3 -m unittest discover -s tools/loadtest/tests`; replay labels:
  `python3 -m unittest discover -s tools/replay/tests`; chat channel: `node --test` in `mcp/gm/almighty-chat/`.
- The server decides addressing, rights and the deny list for every harness; a harness never re-implements them.
- A real-model run costs Artem money: run one only when the task needs it, and say what it cost.
