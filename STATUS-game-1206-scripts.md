# game-1206-scripts status (P2 scripts)

Updated 2026-12-07.

## Plan (REVIEW.md Step 3, P2)
- Default script runtime: Groovy on a bounded worker pool, off the server thread. Only world access:
  `gm.call(<bridge method>, args)` through `Dispatch.invoke` with the script's caller (gate, journal, audit per call);
  world work queued to the server thread and drained within `work.ms_per_tick`. Plain data in/out, no live objects.
- The script is a job in a scope: pause, stop, undo; no wall-clock cap; stuck worker is abandoned after soft/hard
  abort (CC:Tweaked TimeoutState model) and counts against the pool.
- Raw game objects: `engine` (owner) only, inside `gm.sync { }` blocks on the server thread with a millisecond cap;
  AST guard refuses known blocking calls.
- Event-cancelling rule scripts stay synchronous with today's budgets.
- GameTests: a long script never pushes a tick above budget; stop/timeout works; undo reverts a script's changes.
- Docs (scripts-and-rules.md), tool descriptions, notes updated; reviewer round; merge after green CI.

## Log
- 08:30 UTC started; read REVIEW.md, reading code
- 09:10 UTC implemented: ScriptJob/ScriptWorkers/ScriptCalls (own thread, gm.call via Dispatch joining one change,
  owner-only gm.sync with sync_ms, cancel/scope stop/timeout_s, abandonment after 8.5 s), live_scripts limit row,
  scripts.threads; rules unchanged. Docs, note, tools.json updated. Unit tests pass; 1.21.1 GameTest running.
