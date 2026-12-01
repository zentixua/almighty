# Spike findings: Q5 and Q5b (rights lane, journal part)

Branch `spike-rights-undo` (from fc90525). Node 1.21.1-neoforge only; the spike code does not build on the 26.x
nodes (plain mixin targets, no Stonecutter conditions). Everything was measured in the GameTest server of this
container, with three other lanes' servers and builds running at the same time. Timings therefore vary 2–5× between
runs. I give the range over 5 runs and the quietest run. The final run was `-PspikeOneUndo=true -PgtXmx=2g
:1.21.1-neoforge:runGameTestServer`, and it ended with **"All 200 required tests passed :)"** (the full suite plus
the 6 spike tests, 183 batches). Logs: `$TMPDIR/undo-spike/gt-on*-latest.log`.

Running the tests: on 1.21.1 the namespace filter (`neoforge.enabledGameTestNamespaces`) filters by *template*
namespace (`GameTestHooks.getTemplateNamespace`), so it cannot pick out one class. I ran the full suite each time.
That was cheap (about 4–5 min) and also served as Q5b's regression check. Two runs were OOM-killed by the shared
memory cgroup (exit 137). I added `-PgtXmx` (`build.neoforge.gradle`) to cap the heap.

New code: `audit/SpikeUndo.java` (in-memory records for globals, block entities and kills, with their reverts), the
mixins `SpikeContainerMixin`, `SpikeHopperMixin`, `SpikeBlockEntityMixin` and `SpikeKillMixin`, the hooks in
`GmServer.onMain` and `GmServer.revert`, `Guard.journaled` + `Rules.SPIKE_JOURNAL`, the `BuildJob.ONE_UNDO` flag,
`Job.changeId`, the `Api` undo routing, and the GameTest `GmSpikeUndoGameTests` (logs `SPIKE Q5…` lines).

## Q5a: globals (time, weather, game rules, difficulty, world border, scoreboard objectives)

**Answer: yes, it works.** One command call ran 8 global changes: `time set`, `weather thunder`, three gamerules,
`difficulty`, `worldborder set`, and `scoreboard objectives add`. One `undo {change}` put all 8 back:
`{"globals":{"restored":8,"what":"time, weather, gamerule doDaylightCycle, gamerule mobGriefing, gamerule
randomTickSpeed, difficulty, worldborder, objective -spikeq5"}}`. The test `q5aGlobalsRevert` passes.

- **Method.** I did not parse per kind. I take a snapshot of all globals before and after each call with effects
  (`SpikeUndo.around`, beside `PlayerSnapshot.around` in `GmServer.onMain`) and keep it only when something differs.
  Game rules are copied with `GameRules.copy()` and restored with vanilla's `Value.setFrom`, so rules added by mods
  come for free.
- **Conflict rule.** As for blocks: a value goes back only if it still holds what the change set. Time counts as
  unchanged when day time moved exactly as game time did. On revert, the ticks that elapsed run on.
- **Cost.** A capture of all globals (about 50 rules, weather, border and objectives) takes 9.6 µs warm in the
  quietest run (17–45 µs under contention). That is two captures per call with effects, so about 20 µs. If that is
  too much, capture only when `CommandZones.shape(...).global() != null` (the lane already parses this), and the
  cost is zero for other calls.
- **Size.** About 110 lines for globals in `SpikeUndo` (capture, diff, revert) and about 15 of wiring.
- **Not restorable from this record:**
  - a **removed** scoreboard objective (its criteria, display and scores): counted as `not_restorable`;
  - player scores (`scoreboard players set`), teams and bossbars: not captured. Teams and bossbars would work the
    same way (guess). Scores are per-holder data and need their own delta, like `PlayerSnapshot` (guess, M).
- **By-product bug in today's code.** The lane's reported state after `weather thunder` is `"weather":"clear"`.
  `Consistency.state` (`world/Consistency.java:335`) reads `level.isThundering()`, which lerps over ticks. It should
  read `ServerLevelData.isThundering()`. My test hit the same trap.
- **Persistence.** None yet. The real version is one record type (`type 6: globals before/after`) in `<id>.bin`. The
  spike also had to make a change with only globals revertible: `GmServer.revert` throws "changed nothing that can
  be undone" when there are no block records (`GmServer.java:2027` on main), and `Change.keep()` must be set.
- **Kinds:** `world.shared` (time, weather), `world.rules` (gamerule, difficulty, worldborder, objectives add)
  → **journal**. Objective removal and scores → **partial**.

## Q5b: rule fires and bot programs inside changes

**Answer: yes for script rules, and the cost is small per write.** A script rule (`tick`, writes one block per fire)
run with `Rules.SPIKE_JOURNAL` wraps each fire in `Journal.with(ruleChange(creator, rule))`. This is the
declarative rules' existing per-minute change, reached through `Guard.journaled`. Its writes go into the change
`"method":"rule spike-q5b"`, open for up to 1200 ticks as designed.

- **Micro costs.** Per write I measured four pairs, in ns: bare `setBlock` vs recorded 1387 → 1940, 1473 → 2465,
  1481 → 2501, 3169 → 6628 (contended). So recording adds **about 0.5–1.0 µs per block write**. `Journal.with`
  alone costs **76–80 ns warm** (339–510 ns under contention).
- **Whole fires.** Per fire, without vs with the journal (200 fires each, µs): 173 vs 196, 194 vs 160, 197 vs 178,
  204 vs 225, 131 vs 214. Groovy dominates and the noise is larger than the effect. So a 20-tick rule writing 1
  block pays about 1 µs per fire more (from the micro numbers), against about 130–200 µs of script.
- **Bot programs (not built; estimate, guess).** A bot's world actions do not run in `Bots.tick`
  (`bot/Bots.java:417`). Mining progress runs in `ServerPlayer.tick → gameMode.tick`, and block breaking and placing
  run in the packet handlers (`ServerGamePacketListenerImpl.handlePlayerAction` / `handleUseItemOn`). Both run
  outside any change. Two hooks are needed: `Journal.enter` around a `BotPlayer`'s tick and around its packet
  drain, plus one change per bot per minute as for rules. Cost: about 2 × 80 ns per bot per tick, plus about 1 µs
  per block the bot changes. Size M.
- **Kinds:** a rule's or bot's block writes → **journal** once wrapped. Player deltas from rules and bots still need
  `PlayerSnapshot.around` (about 8 µs per player per call, AGENTS.md), so per tick for every online player that is
  too expensive (guess). Players changed by rules and bots therefore stay **partial**.

## Q5c: block-entity-only edits (`item replace block`, `data merge block`, container edits by scripts)

**Answer: yes for vanilla containers and `data` edits. Partial in general.**

- **Coverage.** `BlockEntity.setChanged` alone cannot work: it fires *after* the edit, and the hopper's `setItem`
  does not even call it (`HopperBlockEntity.setItem`). So I hooked the edits *before* they happen:
  - HEAD of `BaseContainerBlockEntity.setItem`, `removeItem` and `removeItemNoUpdate`;
  - `HopperBlockEntity.setItem` and `removeItem` (overrides without super);
  - `BlockEntity.loadWithComponents` (`data merge|modify block`).

  `setChanged` then serves only as a detector for edits no before-hook saw (`UNCOVERED`): 0 in the test. Mod
  containers that override `setItem` without super, and item handlers (capabilities), escape these hooks, so the
  general answer is **partial**.
- **Test result.** `item replace block … container.0 with emerald 5` plus `data merge block … {CustomName}`, then
  `undo {change}`, gives back the chest with 4 diamonds and no name (`q5cBlockEntityEdits` passes).
- **Trap found.** The first version loaded the saved data *into* the live entity (`Mc.loadBlockEntity`, as
  `BuildJob.put` does for its restores). That **kept the CustomName added since**, because loading merges. The
  restore must replace the entity (`BlockEntity.loadStatic` + `level.setBlockEntity`). (Guess: `BuildJob.put`'s own
  restore of block-entity data has the same merge behaviour when the block is unchanged.)
- **Cost per `setItem`, quietest run:** hook off (static flag) 192 ns, hook on with no change open 241 ns, inside a
  change 505 ns (one position, after its single snapshot). The other runs scale by 2–5×. A hopper farm outside GM
  work pays only the flag check, or the `Journal.recording()` AtomicInteger read while any change is open anywhere.
  Rule changes stay open for a minute, so that read will be the common case. It costs about 50 ns per container
  edit (guess from 241 − 192).
- **Snapshot cost:** 5.1–7.8 µs warm per chest with 2 stacks (26–55 µs contended; 180 µs–2.5 ms for the first,
  cold call), once per position per change.
- **Kinds:** container edits and `data … block` → **journal** for vanilla block entities, **partial** with mod
  containers. Today below-owner `data merge|modify block` needs the owner (ContentLimits). Once these edits are
  journaled, that limit is only about content, not about whether it can be undone.

## Q5d: killed entities

**Answer: yes, with a duplication caveat.** A hook at HEAD of `LivingEntity.die` saves the full NBT while a change
records. `Entity.remove` alone would miss `/kill`: `kill` → `hurt` → `die`, and the removal comes 20 ticks later,
outside the change. On undo the entity is re-added with the same UUID, at full health, after the death animation
has ended.

- **Test result.** `kill @e[tag=spikekill]` killed a cow named "Bessie" and a tamed wolf. After `undo {change}`,
  `{"killed":{"restored":2}}`: Bessie is back with her name, and the wolf is back tamed with the same owner UUID.
  `q5dKilledEntities` passes.
- **Cost:** 7.5–10.5 µs warm per entity for a full save (a wolf; 62–131 µs contended). The first kills are
  0.5–83 ms average over 2 (cold class loading; ignore).
- **Caveat 1: drops stay.** "drops still on the ground 2". Undo plus the loot duplicates items. Options:
  - suppress the drops of kills recorded in a change (this changes vanilla: `kill` a cow gives no beef);
  - remove the drops on undo: tag them through the existing `ServerLevelMixin`, which today skips item drops for
    tags, and discard them if still present (the same as summons, `Journal.held`).

  The second is cleaner (guess, S).
- **Caveat 2: unloaded chunks.** The revert skips an entity whose chunk is not loaded (`unloaded`, not tested).
  `addFreshEntity` into an unloaded chunk is undefined in practice (guess), so the real version leases the chunk as
  block reverts do.
- **Not covered:**
  - non-living entities removed by `kill` (items, minecarts): they go through `Entity.kill` → `remove(KILLED)`, so a
    second hook is needed, S;
  - entities killed later by a change's consequences (fall damage after a tp).
- **Kinds:** `entities` kills (`kill` → `spawn` kind today, `vanilla.json:58`) → **journal** (with drop cleanup)
  for living entities in loaded chunks; **partial** otherwise. `others.harm` on players stays **none**: a player
  death drops the inventory, and `PlayerSnapshot` deliberately skips the dead.

## Q5e: journal at scale

Unit-level, on a fresh `Journal(dir)` inside the GameTest, two workloads:

| workload | kept | positions | on disk | bytes/position | index | reopen (index load) | read one change | write cost |
|---|---|---|---|---|---|---|---|---|
| 1000 changes × 20–200 (rule-minute size, avg 111) | 1000/1000 | 111,183 | 1001 files, **2.61 MB** | 23.5 | 311 KB | **5.4 ms** (5.5–62 contended) | 148 pos: 0.57 ms | 3.2 µs/record incl. flushes |
| 1000 changes × 4000 (the 4 M budget exactly) | 1000/1000 | 4,000,000 | 1001 files, **72.6 MB** | 18.2 | 313 KB | **6.6 ms** (15.7–66 contended) | 4000 pos: 1.9 ms | 0.45 µs/record |

- **Meaning.** The 4 M-position and 1000-change bounds are cheap: 73 MB on disk at most, and reopening is under
  10 ms because only `index.json` is read.
- **Which bound bites.** With rule-minute traffic (one change per rule per minute), the 1000-change cap is reached
  first, at about 2.6 MB. One busy rule alone fills it in 1000 minutes (about 17 h), and 10 rules in under 2 hours.
  The change count, not disk, is the limit that silently drops undo (AUDIT C §3.7).
- **Recommendation.** Drop by age and bytes, not by count. Example default: keep 7 days or 256 MB, whichever first
  (guess for the number). The index (about 310 bytes per change) can hold 10k changes at about 3 MB, about 50 ms to
  load (guess: linear in size).

## Q5b-undo: one undo for jobs and changes (QUESTIONS Q5b)

**Answer: yes. Job undo can be deleted.** Behind `-Dalmighty.spike.oneUndo=true`, `undo {job}` resolves the job's
journal change (`Job.changeId`, kept after the job ends, `work/Jobs.java` submit) and calls `GmServer.revert`. The
answer keeps the old shape: the first piece's job description, plus `undo_of`.

Journal reverts get the job undo's two rules:

- **"same block, any state":** `Snapshot.blockOnly = true` in `BuildJob.revert`.
- **container hash:** what each `BuildJob` write left in a container, per change. In the spike this is an in-memory
  map; the real version is one more record type.

**Full suite with the flag on: 200/200 required tests pass.** Per test:

| test | result | note |
|---|---|---|
| `GmGameTests.jobUndoLeavesLaterWork` | pass | `conflicts == 2`, the gold block and the filled chest stay |
| `GmGameTests.changeUndoRestoresChestContents` | pass | |
| `GmGameTests.undoOfADoorDropsNothing` | pass | `partnerWritten` applies to reverts too |
| `GmJournalGameTests` (wire beside a redstone block, lantern N9, crash/interrupted, 400 blocks apart, …) | pass | all with `blockOnly` on every journal revert |
| `GmUndoGameTests` (players, summons), `GmRestoreGameTests`, `GmBlastGameTests`, `GmLimitsGameTests.noRedoBelowOwner` | pass | the redo refusal comes from `GmServer.revert`'s own owner check |
| `GmGameTests.buildRunsAcrossTicksAndUndoRestores` | pass after 1 assertion was skipped under the flag | see below |

**What diverged** (all three are about the old store or the old call shape, not about what ends up in the world):

1. **The retained-snapshot assertion** (`jobs().get(build).retained() == 0 && undo retained == changed`) pins the
   in-memory store that one undo removes. I skipped it under the flag.
2. **The call shape of a refusal.** `GmServer.revert` throws `RpcException` synchronously, while the job undo
   returned a failed future. The "second undo: already undone" check needs a failed future, so the adapter wraps
   it. The message is equivalent: "Change N was already undone by change M".
3. **The redo** (undo of the undo, which brought the chest back full) passed with no conflicts **only because of
   the container hash**. By reading `BuildJob.put`, without it the full chest at a position whose target is stone
   is a "filled since" conflict. So the journal needs the record "contents a write left", persisted.

**Flakes and test fragility found** (not Q5b):

- On 1.21.1, `thenExecute` failures do not stop a `GameTestSequence`: the next `thenWaitUntil` runs at once.
  `GmGameTests.ready(null)` then NPEs and **crashes the whole GameTest server** ("Exception in server tick loop"),
  losing every later test. I made `ready` null-safe.
- `GmConsistencyGameTests.dayAgainstNightEachLearnsTheTrueEndState` assumes no other worldborder change in the lane
  within 60 s. My spike test's unasked one had no `player`, so it NPE-crashed the server. I made it null-safe.
- `agentLimitsHoldBelowOwner` failed once under heavy contention: a 50 ms script cap measured as 2111 ms of wall
  time. That is environmental.

**For the target architecture:**

- Delete `BuildJob.Snapshot` retention as an undo store, along with `Job.retained/dropRetained`, `Jobs.RETAINED`,
  the 50-job bound and the second error texts.
- Make `undo {job}` an alias that resolves to the change, or drop it, since a whole request already reverts as a
  group (`GmServer.requestChanges`).
- The journal's revert rule becomes "same block, any state + container contents left". No existing GameTest
  depended on the stricter exact-state rule.
- New journal record: the contents hash after each `BuildJob` write. For commands' writes, the after-contents are
  not known at `setBlockState` HEAD; a record at the end of the call, per written container, covers it (guess, S).

## Summary: undoable per kind (proposal for the effect reader)

| kind / effect | today | after this spike's mechanisms |
|---|---|---|
| block writes (build, setblock/fill/clone, scripts, declarative rules) | journal | journal |
| script rules' block writes | none | journal (Q5b, about 1 µs per write) |
| bot block changes | none | journal (2 hooks, M, guess) |
| time, weather, gamerule, difficulty, worldborder, objective add (`world.shared`, `world.rules`) | none | journal (Q5a) |
| scoreboard objective remove, scores, teams, bossbars | none | partial / none (needs a per-holder delta) |
| container and `data … block` edits | none | journal (vanilla), partial (mod containers) |
| killed living mobs (loaded chunks) | none | journal, with drop cleanup (Q5d) |
| killed non-living entities, mobs in unloaded chunks | none | partial (S to extend) |
| moved entities, ender chest, advancements, datapacks, player deaths | none | none |

## What is reusable

- `SpikeUndo.capture/differs/revertGlobals`: a direct seed for a `GlobalRecord`. It needs persistence and teams and
  bossbars.
- The hook set for block entities: the four mixins and their targets.
- The `die` hook and the same-UUID re-add.
- `Job.changeId` plus `BuildJob.revert`'s `blockOnly` and contents rules: as is.
- The two null-safety fixes in the tests: worth keeping on main.
- The `-PgtXmx` gradle switch.
- Not reusable: the in-memory static maps, the `ONE_UNDO` adapter's answer shape, and the static toggles.
