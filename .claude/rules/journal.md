---
paths:
  - "src/main/java/ua/zentix/almighty/audit/**"
  - "src/main/java/ua/zentix/almighty/world/Consistency*.java"
  - "src/main/java/ua/zentix/almighty/world/Holds*.java"
  - "src/main/java/ua/zentix/almighty/world/GlobalLane*.java"
  - "src/main/java/ua/zentix/almighty/world/Globals*.java"
---

# Audit, journal and undo

Undo reverts exactly what the GM's own operations recorded: its builds (`BuildJob.record`), its commands' boxes, the
entities its commands summoned and the slots its item commands changed (`audit/CommandRecord`, driven by the effect
tables), global settings (the lane), its own files, rules and memory. Each is written at the operation itself, never by
a hook on the game, and a revert is conflict-aware (a position goes back only while it holds what the change left;
nothing is ever duplicated or lost). Read [journal.md](../../contributing/architecture/journal.md) before changing recording,
reverting, holds or the global lane.

- No global game hook for the journal: record at the operation, or the change says it is partial.
- A new `journal` entry in an effect table names its recorder (`box`, `at`, an item kind for players, or a lane kind:
  `EffectTableTest.everyJournalEntryHasARecorder`) and has an `@UndoCase` GameTest that performs and reverts it.
- Anything else is `none` or `partial` and says so (`unrecorded`, `effects`, `script` on the change); never pretend a
  full undo.
- State the cost of new recording work (per command, per position, per player).
- Audit writes on its own thread, never the server thread.
