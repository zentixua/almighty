---
paths:
  - "src/main/java/ua/zentix/almighty/world/**"
  - "src/main/java/ua/zentix/almighty/building/**"
  - "src/main/java/ua/zentix/almighty/view/**"
  - "src/main/java/ua/zentix/almighty/work/**"
  - "src/main/java/ua/zentix/almighty/compat/sable/**"
  - "src/main/java/ua/zentix/almighty/bot/**"
---

# Chunks, building, jobs and views

Jobs run within the tick budget at tick end and in the server's idle time (a job may step many times a tick: count waits
with `Job.ticks`, say in `Job.working` when a step has nothing to do); world access only on the server thread. Details:
[core.md](../../contributing/architecture/core.md) and, for undo, [journal.md](../../contributing/architecture/journal.md).

## Pitfalls

- Load chunks only with vanilla radius-0 region tickets (`ServerChunkCache.addRegionTicket`, level 33 = full chunk
  without ticking; `TickingTracker` level 33 does not tick either). Radius above 0 starts ticking immediately,
  before neighbors are ready; NeoForge `TicketController.forceChunk` and `level.getChunk` load synchronously.
  Identical vanilla tickets merge; `Areas` counts leases. The ticket entry point is shared and guarded by mods
  with custom chunks: Sable refuses tickets on ship plots (x from 20 480 000 blocks; it adds and removes plot chunk
  holders in `ChunkMap.updatingChunkMap` itself). Bypassing the entry point (`DistanceManager.addTicket`) creates
  vanilla holders and generation there. Sable removes a ship chunk holder (hole, repair), the vanilla level stays,
  and subsequent generation nearby finds no holder: NPE in `ChunkMap.acquireGeneration`, "Exception in server tick
  loop" (GM building at ship-plot coordinates; `GmSableGameTests` reproduces this). Check ticket acceptance only
  through vanilla's queue (`DistanceManager.tickets`, read-only reflection). A lease must not remove a refused
  ticket: `removeTicket` recalculates the chunk level even without its own ticket, unloading the ship holder
  (31 → 45). A lease cannot await a refused, unready chunk: building, undo, `area.prepare` and bot login refuse
  immediately (`Lease.refusal`, `refused` and `refusal` in `areas`).
- Block writes read neighbors (neighbor shapes, neighbor updates, Sable up to two blocks): leases require the
  neighbor ring, or a neighboring chunk not fully loaded would load synchronously. Jobs wait until every leased
  chunk is full (`getChunkNow`), at most 2400 ticks and two minutes, both
  (`Job.ChunkWait`: chunks load by the clock, and ticks may race).
- Release at most 64 chunks per tick (vanilla unloads over 2000 holders at once in a tick). Server shutdown releases
  all at once in `ServerStoppingEvent` at normal priority, before mods waiting for generation at `LOWEST`
  (Incoming's `StopDrain`); otherwise they would also wait on GM tickets. Limit: `work.max_chunks` (by default half the heap, `GmConfig.maxChunks`), including rings.
- Read only through `getChunkNow` and `LevelChunk` itself: snapshots and `blocks` never load unloaded chunks
  (checkerboard, `?`); use `area.prepare` to load. Entities: `getEntities` by bounding box (loaded sections, list snapshot).
- Undo is one mechanism, the journal's, and conflict-aware: a position goes back only while it holds the block
  the change left (any state of it); it never empties a container someone filled since (`jobUndoLeavesLaterWork`). A build records its own writes with the container's data from before
  its clear (`BuildJob.record`), a command its box copied before it ran (`audit/CommandRecord`), so a chest comes back
  full (`changeUndoRestoresChestContents`, `setblockOverAFullChestBringsItBackFull`).
- Building places positions as `/fill` (`FillCommand`): first `getBlockEntity` (initializes a fresh chunk's pending
  block entity; otherwise its data would survive the new block, "DUMMY"), snapshot via `saveWithFullMetadata`,
  `Clearable.tryClear`, `BlockInput.place` with `UPDATE_CLIENTS`, then `blockUpdated` after the slice. Writes suppress drops (`UPDATE_SUPPRESS_DROPS`):
  a door half or a torch that a write breaks drops no free item; a block broken by a write's knock-on
  shape update (a lantern under a ceiling an undo removed), where vanilla clears that flag, drops nothing only where
  an undo would put it back (not blocks that pop off in `neighborChanged`: rails, redstone wire)
  (`CommandRecord.restores`: the open change's recorded positions or a running command's `WRITING` boxes; `mixin/BlockMixin`; `aHangingLanternNotInTheChangeDropsOnUndo`). A
  revert's places, and a template's, hear none of its updates until all are written (`BuildJob.holdsBack`, `mixin/NeighborUpdaterMixin`).
- Asking a container whether it is empty, or for a slot, rolls the loot of a chest nobody has opened. Read it through
  `Fingerprints.contents`, or its saved data.
- A completed job's description in its future is shared by all waiters: copy responses (`GmServer.await`), or a
  snapshot would append the image to the shared object, retaining it in history and returning it again.
- PNG uses our own writer (`Png`, Deflater): a server image may lack AWT and fonts. Encode on the bridge thread,
  not the server thread.
