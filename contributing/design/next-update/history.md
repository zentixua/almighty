# World history through an installed logging mod (#744)

Marks: **(run)** done for this design on 2026-12-22, **(read)** in code or a primary source that day, **(assumed)**
neither. Code paths are below `src/main/java/ua/zentix/almighty/`, main at b18cec2. Almighty records no world history
itself.

## Decision

- **Logger for Open Skies (1.21.1 NeoForge): Neo-Ledger 1.3.5, CurseForge file 10511436**, the NeoForge port of Ledger. On Fabric 26.x:
  **Ledger**. Both have the same mod id (`ledger`) and the same Java interface `LedgerApi`, so **one** module,
  `compat/ledger`, serves every node. It compiled on all five nodes and ran on two, 1.21.1 NeoForge and 26.3
  Fabric (run); 26.1.2 and 26.3 NeoForge were not run. It also compiles on `26.4.1-fabric` (run, by the critic).
- **Reading:** one new kind of the existing `view` tool, `kind: "history"`. No new tool.
- **Rolling back:** a third form of the existing `build` undo, `undo_history`. The logger supplies the rows, **our**
  `BuildJob.revert` writes the blocks. So it skips what was changed since, and `undo {change}` took it back exactly in the
  scenario below (run); double chests need rule 7.
- Nothing is required. Without a logger all works as today and `view history` answers which mod would give a history.

**What people get.** A player asks "who emptied my chest?" and is told who, what and when. An admin says "put back what
Thief broke here today" and gets the blocks with their contents, later work of others left alone, and can undo it. An
owner installs one ready mod, or none.

## Rules for the build (from the critic, all accepted)

**Passed by the critic**, who ran the scenarios again on a dedicated server and in GameTest: [CRITIC.md](CRITIC.md), its
scripts and logs in [spikes/history/critic](spikes/history/critic). PR 1 can start; PR 2 starts after #748. Where the
text below differs, these rules win.

**PR 1, reading**

1. **The real module runs in GameTest** (run: 1.21.1 on NeoForge 21.1.268, whole suite of 354 passed; 26.3-fabric with
   nothing raised). Add it on both, Neo-Ledger with Kotlin for Forge, or Ledger with Fabric Language Kotlin, as
   `devtestRuntimeOnly`. Start from `GmLedgerCheck.java`; wait with `thenWaitUntil`, not a fixed number of ticks.
2. `neo_version` is also the owners' minimum: split it into a build version (21.1.268) and an unchanged minimum
   (21.1.264).
3. **Errors and limits.** The futures finish on the logger's threads: catch `LinkageError` inside them (`handle`), not
   only around the call. A time limit per read, one running history call per agent, `until` fixed at the first page.
4. **"Own claim"** answers only block and container rows; `own_changes` lists only changes the asker may see. It also shows
   what happened there before the claim, and to every party member who may build: say so in `privacy.md`.
5. The note: TNT lit by a player **does** name them, `@tnt (Thief)` (run, Neo-Ledger; check Fabric); only redstone does
   not.
6. **Name the file, not "1.3.5"**: four different builds carry that version, two of them with bad bugs. The tested one is
   CurseForge file 10511436 of 21.12.2026, SHA-1 `6797237521facb6cbf0f04102796d4e62075a7df`. Say it in the text a server
   without a logger gives, too. Add its checksum to Gradle's dependency verification if cheap.

**PR 2, rolling back** (each with a test)

7. **Double chests.** The logger fills the joined container from its first slot: record **both halves** (`beforeEdit`,
   `left`). With one half recorded, 5 diamonds stayed after our undo (run).
8. **Marks must not outlive a failed rollback.** Refuse at the start while the level's `noSave` is set (every backup does
   it; the call then hung, and the next rollback found 0 rows (run)). When the call gives up waiting, attach `giveBack` to
   the late result. Write the query into the change's journal entry before `take`, keep that change though empty, and
   mark there when writing is finished. At server start, and after a failed or cancelled job, a change without that mark
   is reported as half done with "undo change N", which reverts what was written and gives the rows back.
9. **Overlapping rollbacks.** After a `giveBack`, take again the queries of our other rollbacks that still stand and
   overlap, and drop the returned rows. Without it A, then B, undo B, and a new rollback made 14 diamonds of 7 (run).
10. **Containers get their own small `Job`** with its own chunk lease, inside the tick budget, `getChunkNow` before each row
    (both halves). The logger's `getInventory` would otherwise load a chunk in the tick (read). A row whose chunk is not
    ready counts as not done.
11. **The answer** lists what was put back that a player had taken, with player and amount, so that an admin can ask for
    it, and calls the dropped items "dropped items, not taken back" instead of `unsupported`.

## What the real run showed

Server: NeoForge 21.1.268 (the pack's version), dedicated, flat world, Almighty 1.0.0-alpha.4, one logger at a time.
Scenario (`spikes/history/scenario.py`): bot *Thief* takes 5 diamonds from a named chest, then breaks the chest (it
still held a sword with name, enchantment and damage), top-half stairs, a rotated sign with text and a sideways log. TNT
blows up a filled barrel, a filled furnace, another sideways log and about 60 dirt. Bricks are put where the sideways
log was. A `/fill` turns gold to emerald.

Rollback of everything, compared with the state before **(run)**:

| Came back? | Neo-Ledger 1.3.5, own command | **Our design over its API** | CervLogger 1.1.0 | NeoProtect 1.0.6 | CoreProtectNeo 1.0 | AquaGuard 1.0.0 |
|---|---|---|---|---|---|---|
| Stairs, sideways logs (state) | yes | yes | yes | yes | stairs and Thief's log; not TNT's | no |
| Sign: rotation, text | yes | yes | yes | yes | rotation only, **text lost** | no |
| Chest: name, sword with components | yes | yes | yes | yes | **both lost** | no |
| The 5 stolen diamonds | yes, slot 0 instead of 3 | the same | yes, slot 3 | yes, slot 0 | yes, slot 3 | no |
| Barrel and furnace with contents (TNT) | yes | yes | yes | yes | **no** | no |
| Crater | yes | yes | yes | yes | no | no |
| `/fill` gold to emerald | yes | yes | no: commands not logged | yes | no | no |
| Drops on the ground, diamonds in Thief's hands | **stay** | **stay** | **stay** | **stay** | **stay** | **stay** |
| A block built since on the old place (rollback of Thief only, or a conflict) | overwritten | **kept** | **kept** | overwritten | overwritten | - |

So no logger is exact in the full sense: blocks and contents come back, but the dropped and stolen copies stay too, so
items double. The answer to a rollback must say so. AquaGuard reported "543 changes applied" and nothing stood
afterwards.

NeoProtect also rolled back our bridge's own build and its undo was exact. CervLogger's `restore` left the chest, barrel
and furnace standing.

Two more results decide the way we roll back **(run)**, Neo-Ledger, `source:Thief` only, bricks standing on the old log:

| | Its own `rollback`, then `rollback undo` | Our design, then our `undo` |
|---|---|---|
| The bricks someone placed since | **overwritten**; after its undo: air, the bricks are gone | kept, `conflicts: 1` |
| Undo of the full rollback | crater grew from 60 to 84 blocks (cause (assumed): it put the TNT back) | every checked item the same as before the rollback |

Our design, trimmed output (jar built from `spikes/history/module/`, `python3 run_logger.py almighty …`):

```text
history rollback, Thief only: read_page_ms 51, rows 12, rows_after_take 0, unsupported 2,
  job {kind revert, total 8, changed 7, conflicts 1}, items_applied 1, change 44
OUR undo of it: all 12 checks "same" as the damaged world
history rollback, everything: pages 15, rows 120, unsupported 2, job {total 114, changed 113, unchanged 1}, change 69
OUR undo of it: all 12 checks "same" as the damaged world
marks given back: rows 0, rows_after_give_back 120
```

`unsupported 2` are Thief's own dropped items (`item-drop`), which Ledger's rollback also fails on ("Failed to rollback
item-drop x2"). Reading: a page of 10 rows took 5 to 59 ms, all 14 pages 222 ms (run). It runs on the logger's own
threads (read).

**What is in Neo-Ledger's rows (run).** Block id, state, block entity data, player, or a source such as `tnt` or
`command`; items with components, without the slot. The bridge's own build was **not** logged: 106 rows, none at its
position.

**Ledger 1.3.25 on Fabric 26.3 (run)**, the same scenario and code, `run_logger.py fabric263 …`: 113 rows; all blocks,
sign, barrel, furnace, crater and the `/fill` back, the bricks kept as a conflict, our undo exact. Only the chest's
slots moved (two items, slots 0 and 1). Two traps the first runs there hit, both solved in the draft module:

- 26.3 reads a block state's `id` and `properties`, not `Name` and `Properties`. With the old names every state reads as
  air and the rollback does nothing. Our `platform/Mc.blockStateName` renames them.
- A chest **broken by a player** is saved there after its contents dropped (`Items:[]`); the contents exist only as
  `item-remove` rows with source `broke` and no player. A chest blown up has both. So `broke` rows count only where the
  block's own data is empty, and for one player's rollback they are fetched for exactly those positions.

## Every logger: how to call it, licence, our undo

"Our undo": can a rollback through it be a game master change that our `undo` reverses?

| Logger (1.21.1 NeoForge unless said) | How to call it | Licence, for a GPL-3.0-only jar that only calls it | Our undo |
|---|---|---|---|
| **Neo-Ledger** 1.3.5, 571 downloads, first release 02.12.2026 | Java API `LedgerApi`: search, count, roll back, restore | LGPL-3.0: fine, `compileOnly`, nothing bundled | **Yes (run)**: rows into `BuildJob.revert`, containers through `Journal.beforeEdit` |
| **Ledger** (Fabric only) 1.3.25 for 26.3, since 2021, 357,202 downloads | the same `LedgerApi` | LGPL-3.0-only: the same | **Yes (run)**, on 26.3 |
| **CervLogger** 1.1.0, 1,047 downloads | no API; `/cl` commands, output comes later than the command returns; or its SQLite tables | AGPL-3.0-only: GPLv3 §13 allows the combination; reading its database links nothing | Only by capturing the box before its command, or by our own SQL over tables that changed between 1.0.0 and 1.1.0 |
| **NeoProtect** 1.0.6, 3,164 downloads | public API v1, reading only: who, what, where, count, **no state, no contents**; rollback by command with a confirm step | All rights reserved, decompiling forbidden: calling the published API only | Only by capturing the box before its command |
| **CoreProtectNeo** 1.0 (1.1 exists, not run), 10,560 downloads, "withheld" on Modrinth | no API; `/co` commands, rollback needs a player | All rights reserved, no source: commands only | Only by capturing the box; loses data anyway |
| **GriefLogger** 9.1.0, 139,326 downloads. **Only read, not run** | no API; its database | Apache-2.0: fine | No: rows have no block state; it has no rollback |
| **GLRA** 1.0.0, GriefLogger's rollback addon. **Only read, not run** | commands, a web page on 0.0.0.0:8765 | LGPL-2.1-only: no linking planned | No: puts back `defaultBlockState()` and bare items (`RollbackManager.java:486,523,801`) |
| **AquaGuard** 1.0.0, 496 downloads | API only writes; `/ag` commands need a player | MIT: fine | Pointless: its rollback restored nothing (run) |

GriefLogger and GLRA were not run because their own source already rules out an exact rollback. "Capturing the box" =
our journal's box snapshot around a command (`audit/CommandRecord`), which reads the box before and after. These
rollbacks finish some ticks after the command returns, so the "after" would be read too early (read; not tried).

**Why Neo-Ledger over CervLogger.** CervLogger's own rollback was the best here: right slots, conflict check. But it has
no API, its public source is older than its jar (1.0.0 against 1.1.0), and it is a different interface from the Fabric
nodes. Neo-Ledger gives the same rows by a typed API, logs `/fill` and `/setblock`, and we do the writing ourselves. It
also declares support for what Open Skies runs: Create, Sophisticated Storage and Backpacks, Open Parties and Claims
(read, not run). **Its risk is age:** 20 days, one author. Its changelog: on 19.12.2026 it fixed deaths that left
players stuck at 0 health without their items and a crash at start, on 21.12.2026 a crash with fake players. It needs
NeoForge 21.1.265 or newer and Kotlin for Forge 5.10 or newer; the pack has 21.1.268 and 5.13.0 (read), so one jar of
27.7 MB is added on the server.

**Why not NeoProtect.** Its rollback and its undo were exact here, and it logs our builds too. But its API gives no
block state and no contents and cannot roll back, so everything would go through its commands, outside our journal; it
overwrote the bricks; its source is closed. For an owner who only wants commands for people, it is a fair choice.

## Confirmed state of our code

- Nothing reads a logger today. `act/CommandRunner` refuses `ledger …`: "needs permission level 3, the call runs at 0
  (an unclassified mod command…)" (run). Even if allowed, the output comes from another thread after the command
  returned (run: `DefaultDispatcher-worker`).
- An owner's `script` can already call `LedgerApi` (run, 222 ms). So a **note alone** would serve the owner, but no
  friend or admin, and a rollback written that way is not a job. That is what the module adds.
- `building/BuildJob.java:208` `revert(…)` already does the conflict-aware, chunk-leased, journaled write of old states
  and data.
- `audit/Journal.java:83` `beforeEdit(be)` and `:402` `left(…)` already record a container edit for undo.
- `world/Claims.java` with `compat/Compat.claims()` is the pattern for an optional module with a `testSource`.

## What changes, PR 1: reading

1. `world/WorldHistory.java` (new): `Source` (name, read, count, take, giveBack), `Query`, `Row`, `Page`, `testSource`.
   `compat/ledger/LedgerHistory.java` (new): the only class importing Ledger. Working drafts of both:
   `spikes/history/module/`.
2. `compat/Compat.history()`; the field in `GmServer` beside `claims` (`:100`). A `LinkageError` from a changed logger
   API turns the source off with one log line, never fails a call or the start.
3. Build: `ledger: 'ledger'` in `stonecutter.gradle`; `compat_ledger` in `versions/<node>/gradle.properties`:

   | Node | Dependency | `compat_ledger` |
   |---|---|---|
   | 1.21.1, 26.1.2, 26.3 NeoForge | `curse.maven:neo-ledger-1848178:<id>` (new repository `https://cursemaven.com`; it is not on Modrinth) | 10511436, 10511241, 10511422 |
   | 26.1.2, 26.3, 26.4.1 Fabric | `maven.modrinth:ledger:<id>` | NopA8uYe, pxv5cN0d, X7HzR59t |
   | 26.4.1 NeoForge (#756) | no Neo-Ledger build yet | none |

   Also `compileOnly 'org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.10.2'` on all: without it javac fails with
   "cannot access CoroutineScope" (run). All `compileOnly`: no library in our jar, two small classes (kilobytes,
   (assumed)).
4. Bridge method `history {from, to, dimension, since, until, by, page}` in `Api.java`, added to `READ_ONLY`, body in a
   new `ApiHistory.java`. `since` is needed (seconds back). `by`: a player's name (offline too, `Mc.cachedProfile`) or
   `@tnt`. It returns the future and holds no lane. Answer: rows newest first; consecutive rows of the same who, action
   and object fold into one with a count and a box, or one TNT fills the answer. At most 500 rows per call, then `next`.
   `own_changes`: ids of our journal's changes in that box, since builds are not in the logger.
5. `mcp/Tools.view`: kind `history` (`start`, `end`, `since`, `by`, `page`); `tools.json`; a line in `mcp/Brief`, a
   budget in `ResultBudget`.
6. No logger: 503 "No block logging mod is installed. The owner can add Neo-Ledger (NeoForge) or Ledger (Fabric)".
   `status` names the source.
7. **Rights, no new node.** `MethodNodes`: `history` needs `observe.self` (guest). The method then asks `gate.require(…,
   OBSERVE_PLAYERS, …)` (admin) unless `by` is the requester, or every chunk of the box is claimed for them
   (`Claims.claimedFor`, server thread). Reason: rows carry other players' names, places and times, which is what
   `observe.players` already guards (`docs/admin/limits.md:127`).
8. Notes `data/almighty/almighty/notes/mods/ledger/`: what is logged, what is not, when `tnt` names a player (rule 5).
9. Docs, English and Russian: `docs/features/compatibility.md`, `views.md`, `docs/admin/privacy.md`, `limits.md`,
   `docs/reference/tools.md`, `permission-nodes.md`, `docs/releases/unreleased.md`;
   `contributing/architecture/bots-compat-voice.md`.

## What changes, PR 2: rolling back

1. `build {undo_history: {start, end, since, until, by}}` in `Tools.java`; bridge `undo {history: {…}}` in `Api.java`;
   new `audit/HistoryUndo.java`.
2. Checks before anything is marked, as in `ApiBuild.build`: `undo.any` (admin), `gate.zone`, `claimRefusal`,
   `consistency().claim`. `count` first: above `build_max_blocks` it is refused with the number. `until` is fixed to
   now.
3. `take(query)` marks the rows in the logger and returns them all at once (its search gives 10 per page). Rows whose
   block is gone from the game count as `unsupported`. Marking is needed: a second rollback would add the items twice.
4. Block rows, oldest first, into `BuildJob.revert`, in pieces of 128×128 chained with `after`, as `audit/Undo` does
   (`:476-487`). Below the owner, rows that would put back TNT, fire or a fluid are left out and counted, by the tests
   `ApiBuild` already uses (`EffectReader.EXPLOSIVE_BLOCK`, `spreads`): undo cannot take back what they do.
5. After the last piece is done, on the server thread, in the same change: container rows newest first:
   `beforeEdit(be)`, `ItemStep.apply`, `left(…)`. Skip positions that were conflicts. Rows with source `broke` as
   described above (Fabric's Ledger itself would add those items twice (read)). The change must stay open until this
   step ends. The spike did it by blocking the bridge thread; the build should make it a small `Job`.
6. The query goes into the change's journal entry (`history`). When `Undo.revert` marks that change undone
   (`Undo.java:541`) it calls `giveBack`, so the logger's rows stand again. Known edge: rows in the same box and window
   that someone rolled back by `/ledger` are unmarked too.
7. Any failure after `take` and before the first write calls `giveBack`.
8. The answer: blocks put back, conflicts, items, unsupported, and that dropped or taken copies stay.

## Tests

- Unit: `view history` parsing; folding of rows; the paging limit; `MethodNodes`; docs and reference coverage tests pick
  up the rest.
- GameTest with `WorldHistory.testSource` (no logger needed): own rows allowed, another's refused with who can allow it,
  own claim allowed; rollback restores a chest with contents and stairs; a block placed since stays; undo of it returns
  the world and calls `giveBack`; over the cap nothing is marked; no source gives the 503; no chunk is loaded
  synchronously.
- The real module on 1.21.1-neoforge and 26.3-fabric (rule 1): states and names on 26.x, `broke` rows, a double chest,
  changes in the logger's API. 26.1.2 and 26.3 NeoForge: `spikes/history/run_logger.py` once before the release.

## Size, order, shared code

- PR 1: **M**, about 450 lines with tests and docs (assumed). Useful alone. PR 2: **M**, about 450 (assumed), after PR 1
  and after **#748** (it changes `Undo.java` and `Journal.java`).
- Shared with other areas: `Api.java`, `Tools.java`, `MethodNodes`, `tools.json` with #749: whoever merges second resolves
  it; `audit/Undo.java`, `Journal.java` (bug #575);
  `stonecutter.gradle`, `build.*.gradle`, `versions/*` (26.4.1; Ledger 1.3.26 supports 26.4.1 (read)); release notes.

## Risks

- Neo-Ledger is young, see above: a crash there hurts the server, not our module. Try it on a copy of the world first.
  If it is abandoned, the reading lever stays and another module can fill `WorldHistory.Source`.
- Logged worlds grow by the logger's own database. Not measured under real load, nor with Create, Sophisticated Storage
  or 1 million rows.
- No second player, no hopper, no `/ledger` user at the same time was tried; the bot stands in for a player.
- Edits by WorldEdit-like mods are not in Neo-Ledger (no hook in its source, read). A rollback there meets conflicts and
  leaves them.

## Rejected

- Its own rollback command for our rollback: overwrites later work, undo damaged the world (run), outside our journal.
- Reading any logger by SQL: private tables that change; a database driver. Copying our builds into the logger
  (`logAction`): our journal has them.
- A second module for NeoProtect or CervLogger now: nothing needs it.
- A separate `observe.history` node: one more switch. The owner can still grant `observe.players`.

## Needs Artem's word

1. Install Neo-Ledger on Open Skies? One author, 20 days old, nobody reviewed its code; earlier builds of the same version
   crashed servers and cost dying players their items. **Recommended: yes, file 10511436 only, first on a copy of the
   world for a few days, with a world backup before it goes live.** PR 1 can be merged without installing anything.
2. Who may read other people's history: **recommended admins**; everyone their own rows and their own claim. That includes
   what others did there before it was claimed, and every party member who may build there reads it.
3. PR 2 in this update? **Recommended: yes**, it is proven end to end; if time is short, PR 1 alone still does a job.

## Evidence

- Spikes and commands: `spikes/history/`. `python3 run_logger.py <name> <port> <almighty.jar> <server dir> <mod jars…>`;
  `module/spike.patch` + the two classes = the tested jar. `./gradlew :1.21.1-neoforge:assemble` and `compileJava` of
  the other four: BUILD SUCCESSFUL (run). Only throwaway code.
- Neo-Ledger: <https://github.com/AlphaSuckss/Ledger-NeoForge>, <https://www.curseforge.com/projects/1848178>. Ledger:
  <https://github.com/QuiltServerTools/Ledger>, <https://modrinth.com/mod/ledger>. NeoProtect API:
  <https://wiki.northbladetech.com/developers/>.
- GriefLogger: <https://github.com/DAQEM/GriefLogger>. AquaGuard: <https://github.com/denfry/AquaGuard>. Pack:
  `zentixua/open-skies-friends` `pack.toml`.
