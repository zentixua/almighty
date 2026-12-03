---
paths:
  - "src/main/java/ua/zentix/almighty/audit/**"
  - "src/main/java/ua/zentix/almighty/mixin/**"
  - "src/main/java/ua/zentix/almighty/world/Consistency*.java"
  - "src/main/java/ua/zentix/almighty/world/Holds*.java"
  - "src/main/java/ua/zentix/almighty/world/GlobalLane*.java"
  - "src/main/java/ua/zentix/almighty/world/Globals*.java"
---

# Audit, journal and undo

Undo is one mechanism, the journal's: every call with effects opens a change, its writes are recorded through mixin
hooks while GM work runs on that thread, and a revert is conflict-aware (a position goes back only while it holds what
the change left; nothing is ever duplicated or lost). Read
[journal.md](../../docs/architecture/journal.md) before changing recording, reverting, holds or the global lane.

- A hook outside GM work costs one volatile read; measure and state the cost of a new hook (ns or µs per call).
- A new effect kind marked `journal` needs an `@UndoCase` GameTest that performs and reverts it.
- What cannot be recorded makes the change's undo `partial` and says so; never pretend a full undo.
- Audit writes on its own thread, never the server thread.
