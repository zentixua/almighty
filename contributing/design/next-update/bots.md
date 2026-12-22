# Bots that really walk (#740, flight arrival of #689)

Claims are marked **(run)**, **(read)** or **(assumed)**. Runs: 22.12.2026, base b18cec2, a container shared with six
other agents, so times are noisy upwards. The spike is in [spikes/bots](spikes/bots) and is not for merging.
Built separately and left out here: all of #690 and the click-aim half of #689 (see "Merge order").

## What a player and an owner get

- `{"walk_to": [x, y, z]}` finds its way: round walls, up hills and stairs, through doors, over water, down ladders.
- `{"walk_to": "<player>"}` walks to a moving player; with `"follow": true` it stays with them until `max_ticks`.
- In flight the bot stops where it was told, height included.
- When it cannot get there it says why: `no way found`, `lost the path`, `the bot died`, `did not arrive within n
  ticks`.
- Nothing new to install, set or allow. No new step, setting or right.

## Current code (read)

- `bot/Steps.java:169-173`: `[x, y, z]` is accepted and y is thrown away. `:523` `WalkTo`: faces the target, holds
  forward, jumps when blocked, `stuck` after 60 ticks without 0.1 blocks of progress. #740 is confirmed.
- The same class serves flight: arrival is flat distance, keys are released while the bot still glides. #689 (flight)
  is confirmed and measured below.
- `bot/Bots.java:527` gives all bots `bots.ms_per_tick` (default 10, `GmConfig.java:171`); `Turns` runs at least one
  bot each tick and never interrupts one bot's tick.
- `bot/Bots.java:548` `refusal` already decides each bot's use, place and break (right, zones, claims).

## Chosen way

**Vendor the walking core of Baritone as relocated source, and let it press our bots' keys.**

- Upstream: `cabaletta/baritone`, branch of 26.3, commit `5bb372eff0cf0da68f7c29f3917ed8d4828e5288` (22.11.2026,
  version 1.20.0), LGPL-3.0-or-later by its file headers. One commit serves all five nodes.
- Taken: A* search, movements with their costs, `PathExecutor`, goals: 55 upstream files. Left out: the client mixins,
  chat commands, mining, building, elytra, world cache and rendering. With the 15 adapter files (395 lines) the
  engine is 70 files, 10,349 lines (run: `find … | wc -l`).
- The engine only answers "look there, hold these keys". `Controls` presses them, so a bot moves by the same vanilla
  code as before. Walking, swimming and doors obey the game's own physics and reach.
- Breaking, placing, water buckets, parkour over placed blocks: off. A bot walks as a polite player. Doors and gates
  open through the bot's own use click, so `Bots.refusal` decides them.

Why the core and not the whole mod: whole Baritone is built around `Minecraft.getInstance()` and client mixins (read).
In the core only 4 files name a client class, always `LocalPlayer` (read), and `ServerPlayer` fits in its place (run).

### Threads and chunks

| Part | Thread | How it reads blocks |
|---|---|---|
| Copy for a search | server | `getChunkNow`, block sections within 5 chunks of the bot |
| Search (A*) | one daemon worker, lowest priority, all bots in turn | only that copy; no world access |
| Execution, each tick | server | `getChunkNow`; an absent chunk reads as "not loaded" |

A search ends after 0.5 s with the best partial way, 2 s at most. A far goal is walked in segments of about 80-110
steps, each from a fresh copy. If chunks within 6 blocks are not ready, the bot stands still and waits.

## Evidence

### It walks (run)

`./gradlew :<node>:runGameTestServer` with `GmEngineGameTests` and the final engine tree, one identical source on all:

| Node | Result | wall / hill / in by a door / out, ticks | cave up / down | lake there / back |
|---|---|---|---|---|
| 1.21.1-neoforge | `All 8 required tests passed`, exit 0 | 97 / 64 / 79 / 61 | 262 / 86 | 190 / 149 |
| 26.1.2-neoforge | `All 9 required tests passed`, exit 0 | 79 / 73 / 81 / 59 | 262 / 83 | 342 / 197 |
| 26.1.2-fabric | `All 9 required tests passed`, exit 0 (2nd run) | 77 / 66 / 81 / 59 | 258 / 82 | 248 / 163 |
| 26.3-neoforge | `All 9 required tests passed`, exit 0 | 75 / 96 / 86 / 62 | 281 / 81 | 343 / 163 |
| 26.3-fabric | `All 9 required tests passed`, exit 0 | 74 / 66 / 81 / 60 | 261 / 83 | 190 / 160 |

- The cave has stairs, a water channel and a ladder. A sealed box answers `no way found` on every node.
- 26.1.2-fabric failed first: a slime of the flat test world killed the bot. The rerun has peaceful difficulty.
- Following: the bot went round the wall, over the hill and into the house after another bot and ended within 5 blocks
  on all nodes, with 20-25 searches in 440 ticks. It fell up to 20 blocks behind meanwhile,
  because the leader started ahead at the same speed.

Natural terrain, production NeoForge 21.1.264 server with the built jar, seed `almighty`, goals 400 blocks out in
different directions, 1100 ticks (55 s) at most:

- Today's straight walk, first run: 1 of 1 `stuck` after 53 blocks; 8 bots: 7 `stuck`, 1 already stood at its goal.
- Engine, final driver: 13 walks by up to 8 bots: 2 arrived, 11 ran out of time on the way, none gave
  up (14 lost paths were searched anew).
  Several goals took two such walks (the next run continued from there), so **400 blocks can need over 55 s**.
- An earlier driver gave up in open water (`lost the path 6 times`, 6 walks). Cause: a floating body bobs over
  a cell border, and the path started in the air above it. The driver now starts at the top water cell, surfaces first
  when under water, and counts lost paths only without progress. The build must keep these three rules.

### Server-thread cost (run)

Same server, final driver, from `python3 bots-sum.py` over `-Dengine.probe=true` lines, milliseconds:

| | 1 bot | 4 bots | 8 bots |
|---|---|---|---|
| All bots together per tick, average | 1.00 | 1.90 | 3.57 |
| All bots together per tick, worst | 30.8 | 66.9 | 30.8 |
| One bot's whole tick, average | 0.95 | 0.46 | 0.43 |
| Engine execution within it, average / worst wall time | 0.37 / 25.8 | 0.15 / 11.2 | 0.11 / 20.2 |
| Engine execution, worst CPU time | 24.8 | 2.9 | 2.1 |
| Copy for one search, average / worst | 2.2 / 2.9 | 1.8 / 5.5 | 1.2 / 3.9 |
| Search on the worker, average / worst (not server thread) | 68 / 146 | 33 / 69 | 27 / 69 |
| Ticks over the 10 ms budget | 1 bot is never cut | 3 of 1100 | 10 of 1100 |

- So a walking bot costs about 0.45 ms per tick, of which the engine is 0.1-0.15 ms once warm. The default budget
  holds 8 walking bots with two thirds left on average.
- The 1-bot worst case is the first engine tick in the JVM (class loading): CPU time equals wall time there. The other
  peaks have little CPU time, so the thread was waiting (GC pauses up to 136 ms were logged in the run before, or the
  shared CPU).
- The budget cannot cut inside a copy or one bot's tick. The worst copy seen in any run was 26.7 ms, at 25 ms CPU:
  a first search. A copy happens once per segment, about every 15-20 s per bot.
- 26.3-fabric, production server, previous driver: 8 bots 4.25 ms per tick on average, engine 0.11 ms, 41 of 1100
  ticks over budget, search 23 ms average, 69 worst.

### No chunk is loaded synchronously (run)

- Detector: the loader's chunk-load event looks at its own call stack for the engine, the step or the bot tick.
- It works: a deliberate `getChunk` inside the engine is counted on every node (1 to 23 loads).
- Goal 2000 blocks away, at least 50 unloaded chunks on the line (asserted; 119 counted), 1, 4 and 8 bots, all five
  nodes: `inside the engine 0`, asserted.
- Real terrain: walks that crossed 349, 831 and 1578 chunk loads (1, 4, 8 bots): engine 0, bot tick 0. Those chunks came
  from vanilla's own player tickets. The Fabric server: 324 to 2071 loads, engine 0, bot tick 0.
- One load inside a bot's tick was seen once, on 26.3-fabric: a slime killed the bot, and vanilla's own
  `PlayerList.respawn` loaded the spawn. It exists today and is not from this change.
- The worker cannot load one: it holds only the copied sections. Execution is safe by construction too: `sync.py`
  rewrites each `Level.getBlockState`, `getFluidState` and `getChunk` and stops if one stays.

### Flight arrival (run, 1.21.1-neoforge, 5 legs each)

| | Flat miss after coming to rest | Height miss |
|---|---|---|
| Today, no sprint | 3.4-5.3 blocks | 1.0-7.0 (y ignored) |
| Today, sprint | 9.1-10.9 blocks | 0.1-4.0 |
| New arrival, no sprint | 0.07-0.24 | 0.01-0.27 |
| New arrival, sprint | 0.01-0.18 | 0.01-0.26 |

It releases a key when the glide covers the rest (speed / 0.09 flat, speed / 0.4 vertical, vanilla's drag) and ends
only at rest. It flies straight: an obstacle ends in `stuck`, as today. The engine does not path in flight.

## How it ships on every node

| | 1.21.1-neoforge | 26.1.2-neoforge, -fabric | 26.3-neoforge, -fabric |
|---|---|---|---|
| Lines changed against the 26.3 source | 29 | 2 | 0 |
| Engine in the jar (102 classes, packed) | 192,002 bytes | 192,095 | 192,095 |
| Whole jar with it | 9.93 MB | 9.93, 10.32 MB | 9.93, 10.32 MB |

- **(run)** `:<node>:jar` for all five, `BUILD SUCCESSFUL`. The jar grows by 0.19 MB, about 2 %.
- **Form:** plain source under `src/main/java/ua/zentix/almighty/engine/`, renames by Stonecutter `replacements` as in
  `stonecutter.gradle`. Relocated by package name at import, so a player's own Baritone cannot clash. Not jar-in-jar:
  the published jar needs client classes, and there is no server artifact (read).
- **Updating:** `sync.py` holds the file list and every textual change; `nodes.py` the renames. Run again on a newer
  commit.
  26.1 and 26.3 upstream differ in 27 lines of this set (run), so a new game version is likely cheap (assumed). There is
  no 26.4 branch yet (read), and this core does not depend on one: we can port it ourselves.
- **No client class on a dedicated server (run):** no engine class names `net/minecraft/client` or `blaze3d` in its
  constant pool, on all five nodes. With `-Xlog:class+load` the production NeoForge 1.21.1 server loaded 94 engine
  classes and one client-named class, `net.minecraft.client.server.LanServerPinger`, which vanilla's server jar holds
  itself; the Fabric 26.3 server loaded 94 engine classes and none. Production 26.1.2 and 26.3-neoforge servers were
  not run.
- **Licence (read, LGPL-3.0 text; not legal advice):** LGPL-3.0 is GPL-3.0 plus permissions, so it may be part of our
  GPL-3.0-only jar, and `mod_license` stays. To do:
  1. Keep each file's copyright header; add "modified for Almighty, <date>, see sync.py" (GPL section 5a).
  2. Ship `LICENSE` (GPL, already in the jar), the LGPL-3.0 text and a notice naming Baritone, its authors and the
     commit.
  3. Keep the full sources public at the release tag. That also gives replaceability: change the package, rebuild.
  4. Name it in README's credits. Upstream's "anime exception" is a joke picture, not a term; do not copy it.

## Rejected

| Option | Why |
|---|---|
| Whole Baritone jar | Client mod: `Minecraft`, mixins, commands; most of it unused here (read) |
| Baritone's 1.21.1 branch | Upstream marks it deprecated, no more fixes (read); the 26.3 source works on 1.21.1 (run) |
| Automatone | Last branch 1.20.1, November 2023; needs Quilt (read) |
| PlayerEngine | 1.21.1 at the newest on Modrinth, 4.4 MB, needs Architectury and its own mixins (read) |
| AI-Player, SecondBrain, SmartNpc | Whole products, Fabric only or an NPC mob, not a player bot (read) |
| Vanilla `PathNavigation` with a proxy mob | Needs a `Mob` in the world, plans mob moves, no player keys (read) |
| Own pathfinder | Ruled out by Artem and "prior art first" |
| Let the bot dig and place its way | Damages builds; a separate wish if Artem wants it |

## What changes where

- `bot/Steps.java`: parse `walk_to` as `[x, z]`, `[x, y, z]` or a `Target`; delete the straight `WalkTo` code (from
  line 517). The file is over 500 lines, so the new code gets its own files.
- New `bot/Walk.java` (on foot, from the spike's `PathWalk.java`), `bot/FlyTo.java`, `engine/**`.
- The step picks by `abilities.flying`. `within` stays: from 1 up it is the radius of the goal; below 1 the engine
  brings the bot into the block and a last straight press centres it (**not spiked**). `[x, z]` takes any height.
- Whole-number coordinates mean the block's centre, as in the other steps. Today `walk_to` reads them as a corner.
- `max_ticks` keeps 1200 by default and 12,000 at most. With a height
  given, `distance_left` counts it; the rest of the result stays.
- Following: search again when the target moved more than a third of the distance to it (2 blocks at least), at a safe
  point of the present path. A target offline or in another dimension ends the step with that reason.
- Cancelling uses today's `Step.cancel`: keys released, search cancelled. Server stop needs no hook (daemon thread).
  A new world start must not see the old one: the copy is per search, no static world state.
- Engine warnings under `-Xlint:all` (87 lines over five nodes, run) need `@SuppressWarnings` from `sync.py`.
- Docs in the same PR: `docs/features/bots.md` and `docs/ru/`, `tools.json` with `docs/reference/tools.md`, notes
  `bots.md` with the exported skill, `contributing/agent-bots.md`, `architecture/bots-compat-voice.md`,
  `docs/releases/unreleased.md` and its twin, README credits.

## Tests to keep (from the spike)

Course, cave, lake, sealed box, follow and flight as GameTests on every node; the far goal with the load detector, its
positive control and the assertion of zero; a unit test that no engine class names a client class; one that no engine
source reads `Level` directly. Time is logged, not asserted: CI machines are too uneven.

## Size, risks, PRs

Own code about 700 lines (S-M); the vendored core 10,000 lines makes the diff large but mechanical.

1. **Flight arrival** (S, about 120 lines): independent, can go first.
2. **Engine and walking** (L by diff, M by work): `engine/`, `Walk`, tests, licence files, docs.
3. **Walk to and follow a player** (S, about 100 lines), after 2.

**Merge order.** The #690 and click-aim work also edits `Steps.java` (parser and its error text), perhaps
`Controls.use`,
`tools.json`, notes `bots.md` and `docs/reference/tools.md`. Merge it first; ours replaces only the `walk_to` branch.

Risks:

- 10,000 foreign lines to carry. Held down by the script, one commit for all nodes and the tests above.
- One tick can still exceed the budget by a copy or a cold first use; measured worst 27 ms.
- Modded blocks: the engine judges by collision shape and class; odd shapes may be seen as impassable or free (assumed).
- A bot deep under water had `no way found` with the earlier driver. Surfacing first is in the final one, but no run hit
  that case again.

## Needs Artem's word

1. Carry a trimmed LGPL-3.0 Baritone core (0.19 MB) in our repository and jar. **Recommendation: yes.**
2. Bots neither dig nor place to get through. **Recommendation: keep it off**, no switch until someone needs it.

## Not proven

- Memory of a copy (about 1,100 sections per search) was not measured; nor was the cause of the waiting peaks.
- Not run: Artem's modpack, a real player's client watching the bot, more than 8 bots, the Nether or the End, following
  a human, walks on the production 26.1.2 and 26.3-neoforge servers.
- 26.3-fabric's production server ran the driver before the water fixes; its GameTests ran the final one.

## Repeat it

```sh
git clone --depth 1 https://github.com/cabaletta/baritone      # at the commit above
python3 spikes/bots/nodes.py                                   # engine trees for five nodes (paths at its top)
git apply spikes/bots/mod/worktree.patch                       # at b18cec2; copy the Java files of mod/ beside it
./gradlew :1.21.1-neoforge:runGameTestServer                   # and the other nodes
python3 bots-drive.py <server dir> <bridge port> 400 short 0.6 # real server, then bots-sum.py <server dir>
```

Sources: <https://github.com/cabaletta/baritone>, <https://github.com/Ladysnake/Automatone>,
<https://github.com/shakey2/PlayerEngine>, <https://www.gnu.org/licenses/lgpl-3.0.txt>.
