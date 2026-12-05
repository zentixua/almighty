---
paths:
  - "src/main/java/ua/zentix/almighty/scope/**"
  - "src/main/java/ua/zentix/almighty/work/Jobs.java"
  - "src/main/java/ua/zentix/almighty/world/Areas.java"
  - "src/main/java/ua/zentix/almighty/act/ChatActions.java"
  - "src/main/java/ua/zentix/almighty/feed/GmCommand.java"
---

# Scopes

Everything a call makes joins the scope it acts in, and a stop removes it in one tick. Read
[scopes.md](../../docs/architecture/scopes.md) before adding an artifact kind or touching stop, pause or the fence.

- A new artifact kind carries the scope it joined as a stamp (`Scopes.here()` when it is made: the call's change, or
  a rule's), shows it in its list, and registers a holder in `ScopeHolders` (list by stamp, remove a subtree's in one
  tick, server thread). No second list of artifacts in the tree; `Scopes.join` only for kinds whose package keeps none.
- Anything that acts later on the server thread for a call goes through `GmServer.onMain` (or a job): that is where the
  fence refuses a call in flight in a stopped scope (`Change.scopeSeq`). A new path around it misses the fence.
- A scope never widens rights: undo of a scope reverts each change with the caller's own right to.
- Pause is checked where the artifact acts (rule fire, job tick, bot program, button click), not when it is made.
