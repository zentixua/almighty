# Core, loaders and the server thread

The loader seam, the server run, the method table, jobs, chunk leases, building, views and the tick budget.

- Common core and loaders: everything is vanilla Minecraft and plain Java except `neoforge/` (later `fabric/`), which
  holds the loader: `AlmightyNeoForge` (`@Mod` entry: sets the `Platform`, routes NeoForge events to the core's plain
  methods `FeedListeners.on*`, `Bots.tabName|displayName|onLogin`, the commands' `register(dispatcher)` and the
  lifecycle hooks in `Almighty`), `NeoForgeConfig` (binds `GmConfig`'s declared `Setting`s to a `ModConfigSpec`),
  `NeoForgePlatform` (paths, mod list, mod config values, permission nodes, the bot connection hooks) and
  `NeoForgeEvents` + `EventTypes` (the rules' bus and FML scan data; a player event's place is its block, interaction
  or attack target, never the acting player, whose position is only where a rule's commands run, `GameEvents.actor`). `platform/` is the seam: `Platform` (one per
  loader, `Platform.get()`; absent in unit tests, so callers there use `Platform.present()`), `GameEvents` (events
  are plain objects to the core: subscribe, cancel, place, base class), `Setting`, `Reflect` (Mojang-named members;
  no loader remapping helper), and the small shared helpers every area uses instead of its own copy: `JsonFields`
  (lenient JSON field reads), `AtomicFiles` (every saved file, replaced whole), `PlainText` (code-point-safe clips,
  formatting and control characters out), `Uuids` (a UUID or null). Only `neoforge/`, `fabric/` and `compat/` import a loader or another mod.
  `fabric/` is the same seam on Fabric: `AlmightyFabric` (Fabric API callbacks to the core; `SERVER_STOPPING` in an
  early phase, so GM tickets go first), `FabricConfig` (the same `almighty-common.toml` through NightConfig, bundled
  with Groovy as jar-in-jar; reloaded when the file changes, checked every 40 ticks), `FabricPlatform` (permission
  nodes through lucko's fabric-permissions-api when installed, else the ladder), `FabricEvents` (rules on any static
  `Event<T>` of Fabric API or a mod: one dispatcher per callback, registered once; only callbacks with a neutral
  answer: nothing, `InteractionResult.PASS`, `TriState.DEFAULT`, or a boolean in the allow/before convention
  `ALLOW_*`/`BEFORE` — any other boolean callback is refused, since listening alone would change the game; a
  callback's place is a block position or hit or an entity it is about, never the acting player, so chat has no
  place and a server-wide cancel there needs `almighty.rules.everywhere`, owner by default, as on NeoForge) and mixins for what Fabric API has no
  callback for (advancements, player commands).

- `Almighty`: the mod id, version and lifecycle hooks; `GmServer`: state of one server run (`ServerStartedEvent` … `ServerStoppedEvent`):
  feed, jobs, chunks, bridge. The bridge runs only on a dedicated server (`isDedicatedServer`), not in singleplayer or GameTest.

- `Api`: method table. Parse parameters on the bridge thread; access the world only on the server thread:
  `GmServer.onMain` (`server.execute`, between ticks) or a job (`work/`) within the tick budget.

- `work/`: job queue, processed in order at tick end (`ServerTickEvent.Post`) while time remains (`work.ms_per_tick`,
  3 ms); the first job gets at least one slice. With several agents' jobs each agent gets an equal share and one slice,
  the first turn rotating per tick (`JobsTest`). Completion emits a `job` feed event (except snapshots). History:
  last 50 jobs, views' images totaling at most 4 million pixels; a job keeps nothing for undo (E3.1): `undo {job}`
  reverts the journal change it wrote into (`Job.changeId`, still known for 10 000 jobs after they leave the history).

- `world/Areas`: GM chunks, leased as a chunk rectangle with a one-chunk ring of neighbors.

- `building/`: plan (`BuildPlan`: fill/set/layers, no world needed for unit tests) and build/undo job (`BuildJob`).

- `view/`: top-down map (`MapView`, like a vanilla map), side/top/bottom view (`LookView`), blocks as text
  (`BlockText`), PNG without AWT (`Png`).

- Server-thread budget (`work/Ticks`: the budget, the world-call queue, pacing, the lag guard's events and the jobs'
  clock; `GmServer.tickEnd` runs the tick's other work around it): `GmServer.onMain` from another thread queues the
  call; queued world calls run at tick end
  before jobs, sharing `work.ms_per_tick` (at least one call per tick, except after a call that ran past the tick
  length: the queue then waits the ticks that repay that overrun, each repaying the tick length less the server's own
  measured work, at least a tenth, `work/Pacer`, BUG-329: vanilla's watchdog measures how far the server is behind its
  tick schedule, so back-to-back 1 s scripts, each inside its deadline, stopped a server reporting a 60 s tick;
  `PacerTest`; only on a dedicated server, where the watchdog runs: never in GameTest or single-player); on the server
  thread it runs at once; a
  throw completes the call's future, never the tick. Lag guard (`work/LagGuard`): the tick above the target
  tick length (the average tick time, or the measured tick period from `work/TickRate` when the server runs more than
  one tick a second short of its rate: time lost between ticks is lag too; status `tps` is that measured rate, never
  derived from mspt) (`/tick rate`; 50 ms at 20) for 10 s → GM budget a quarter until 10 s below, and, on a world deciding by
  effect, rules made below the owner pause and the bots they drive stop at once (`Rules.pauseForLag`, F9);
  `lag_guard` feed event (`Ticks.lagUpdate`; `tick_ms` is what the guard read; when on: `paused_rules`, `bots_stopped`, `gm_mobs`),
  `lag_guard` in `status`. A start after a crash or a kill (#654) trips the guard at once (`LagGuard.trip`,
  `Ticks.afterCrash`; the `lag_guard` event has `reason: after_crash`, the `start` event `after_crash: true`), so a
  rule made below the owner does not bring back on `server/restart` the work that stopped the server: the previous run
  crashed when the `server` stream's newest event is not `stop`, or a vanilla `crash-*-server.txt` was written between
  its `start` and `stop` (`LagGuard.crashedBefore`; the watchdog's `System.exit` runs the shutdown hook, which may still
  stop the server cleanly once a slow tick ends). Bots tick within their own budget (`bots.ms_per_tick`, a quarter
  while the guard holds) in turns (`bot/Turns`, #654): at most that budget plus one bot's tick per server tick
  (`TurnsTest`, `GmBotGameTests.botTicksStayWithinTheirBudget`). A GameTest server never feeds the guard its own tick
  time (no tick length to keep there; a slow CI runner read as lag paused other tests' rules, #682): its GameTests feed
  readings to `Ticks.lagUpdate`. Owner limits (F9, design 3.5-3.6): the profile's `[limits]` per player (the
  agent's own: per agent) over a sliding 10 minutes, summed, below owner, charged with the hourly quotas in
  `Gate.charge` (all or nothing, a `Usage.Need` per rate row with its window): `explosives` (`Effect.explosions`: summoned
  `#almighty:explosive`, or one per fork of a table's `world.explosive` command), `explosive_size` (the argument an
  effect table names, `{"kind": …, "size": "<argument>"}`), `blocks`, `summons`; over → 429 `limit` with `limit`,
  `used`, `needs`, `window_minutes`, `who_can_allow` (the owners) and `plain`, never a question; so does every 429 of an
  owner default, `quota`, `areas`, `max_rules` and `max_files` (429 `limit`), `rate`, `jobs` and the admin asks' `ask_limit` too
  (G34, G56; a player's 3 waiting questions and 1000 in all are stability caps marked `hard`: "No right on this server
  allows it") (`Dispatch.ownerDefault`, `DispatchTest.everyPolicyRefusalSaysWhoCanAllowIt`). Live caps
  (`EffectDecisions.liveCaps`, at decision time when a call or a rule's filled command summons living entities, by default
  attributes, armor stands aside): `live_mobs` per requester (`Journal.summonTags`) and `live_mobs_area` per 4×4
  chunks around each command's own place and dimension (any GM summon tag), over loaded mobs with AI (scanned once
  per tick, again after a call that passed); NoAI ones (and `{NoAI:1b}` summons) do not count; over → 429 `limit`
  with `try`. Rules' filled commands are read into effects at each fire on a world with limits.
  One `how_much` column (E2.5): `[quotas]` (hourly, `bot_minutes` too), a plugin's per-player quotas and `max_level`,
  the profile's `[limits]` (10 minutes) and live caps are rows of the rights table (`rate` counter/n/window, `max`,
  `live`), the most specific `who` per counter; `Gate.amounts` reads them for one subject, `Gate.chargeCounters`
  charges every `rate` row (`Bots` charges its minutes there) and `liveCaps` reads the `live` ones. Tests: `UsageTest`, `LadderTest`,
  `EffectTableTest.sizeArgumentNamed`, GameTest `GmCapsGameTests`. Idempotency: `/rpc` body `key` (≤ 128 characters): the same agent's repeat of a call
  with effects within 10 minutes returns the first result (joining it if still running); the same key for a
  different call → 409; read-only calls (`Api.readOnly`; `file` write, undo and purge are not) ignore keys (images are never kept); a failed call
  forgets its key. Vanilla caps one `fill`/`clone` at 32 768 blocks; one agent call may fill/clone/fillbiome at most 131 072
  positions in all (`act/CommandVolume`, 400 "use build"): larger work uses `build`. The volume is read from the parse
  (E2.10): each box from its parsed corners per `execute` fork, summed over the forks (`CommandWalk.Walked.volume`
  of the two arguments the command's effect-table entry names as its `box`: fill, clone, fillbiome, setblock, a mod's by
  its own table; `Amounts.volume`, set by `EffectReader`; the same box charges the blocks quota in `ContentLimits.check`), so a write repeated per entity counts once per entity it runs for; checked in `EffectDecisions.decide` for
  the owner too, a function's lines cumulatively as they are decided, and a rule's command at each fire
  (`GmLimitsGameTests.fillVolumeCountsEveryFork`).
