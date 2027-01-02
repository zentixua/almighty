# Core, loaders and the server thread

The loader seam, the server run, the method table, jobs, chunk leases, building, views and the tick budget.

- Common core and loaders: everything is vanilla Minecraft and plain Java except `neoforge/` (later `fabric/`), which
  holds the loader: `AlmightyNeoForge` (`@Mod` entry: sets the `Platform`, routes NeoForge events to the core's plain
  methods `FeedListeners.on*`, `Bots.onLogin`, `BotLabels.tabName`, the commands' `register(dispatcher)` and the
  lifecycle hooks in `Almighty`), `NeoForgeConfig` (binds `GmConfig`'s declared `Setting`s to a `ModConfigSpec`),
  `NeoForgePlatform` (paths, mod list, mod config values, permission nodes, the bot connection hooks, a bot's pre-login step `preLogin`) and
  `NeoForgeEvents` + `EventTypes` (the rules' bus and FML scan data; a player event's place is its block, interaction
  or attack target, never the acting player, whose position is only where a rule's commands run, `GameEvents.actor`). `platform/` is the seam: `Platform` (one per
  loader, `Platform.get()`; absent in unit tests, so callers there use `Platform.present()`), `GameEvents` (events
  are plain objects to the core: subscribe, cancel, place, base class), `Setting`, `Reflect` (Mojang-named members;
  no loader remapping helper), `Dialogs` (vanilla's dialogs, none on 1.21.1), and the small shared helpers every area uses instead of its own copy: `JsonFields`
  (lenient JSON field reads), `AtomicFiles` (every saved file, replaced whole), `PlainText` (code-point-safe clips,
  formatting and control characters out), `PacketText` (a string too long to send does not disconnect its readers: a
  packet of the game that fails in its codec for it alone is encoded again with vanilla's own `StringFallbackDataOutput`,
  the string empty, and dropped where the client could not read that; other mods' packets are left alone), `Uuids` (a UUID or null), `DataFiles` (one folder in every pack and
  the owner's beside it: effects, rights defaults, profiles, rules, notes; read again when they change). Only `neoforge/`, `fabric/` and `compat/` import a loader or another mod.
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
  it makes the parts, joins them and runs their tick. What has a job of its own is a class beside its subject: who a name
  means (`policy/People`), what a player missed (`feed/KeptLines`), receipts of calls (`feed/CallReceipts`), the change
  around a call (`audit/CallChanges`), rules' open changes (`rules/RuleChanges`), a new world's profile
  (`policy/WorldSetup`), the minds' hooks (`mind/MindWiring`, `mind/PersonLines`), the bridge's start (`BridgeStart`). The bridge runs on a dedicated server and in single player, not in GameTest; the host runs beside it (`mind/HostRunner`, [minds](minds.md#the-installed-host)).

- `Api`: the methods' handlers; `policy/Methods`: one row each (the right it needs, whether it only reads, its pool). A new
  method is its handler and its row (`GmGateGameTests.everyMethodHasItsRow`). Parse parameters on the bridge thread; access the world only on the server thread:
  `GmServer.onMain` (`server.execute`, between ticks) or a job (`work/`) within the tick budget.

- `work/`: job queue, processed in order at tick end (`ServerTickEvent.Post`) while time remains (`work.ms_per_tick`,
  3 ms) and in the server's idle time (below); the first job gets at least one slice. Only jobs that have work
  (`Job.working`) take time: a job that waits (a script for its thread, a build for its chunks) looks once every tick,
  whatever the budget, so a script starts and ends beside a build, and causes no idle work. A wait's limit counts ticks
  (`Job.ticks`), never steps. With several agents' jobs each agent gets an equal share and one slice,
  the first turn rotating per tick (`JobsTest`). Completion emits a `job` feed event (a view or a search only when no call waited for it), and
  an end no call waited for is a note to the mind that started the job ([minds](minds.md#the-servers-own-changes-to-a-minds-work)). History:
  last 50 jobs, views' images totaling at most 4 million pixels; a job keeps nothing for undo (E3.1): its
  answer names the journal change it wrote into (`Job.changeId`), which `undo {change}` reverts.

- `world/Areas`: GM chunks, leased as a chunk rectangle with a one-chunk ring of neighbors. What is held and not used gives way to what is
  wanted (`Areas.makeRoom`; 30.12: one helper's area left the others none, #989): work that finds too few chunks left takes them from
  prepared areas nobody has used for 5 minutes, the longest unused first and only if that is enough, and each one's mind hears
  of it (`area.released`, `unasked`, [minds](minds.md#the-servers-own-changes-to-a-minds-work)). Use is the game master's own work there: another
  lease, block writes (`Consistency.claim`), the views; a player or bot standing in it loads the place itself. Leases of running work
  never give way. A script that reads such a place only in `gm.sync` is not seen.

- `ApiPicture` with `view/MapPicture` and `view/PictureMaps`: a picture as maps of the world's own (`MapItemSavedData`,
  locked, so a restart keeps them and no hand redraws them), for clients with nothing installed. Read, matched, cut and
  hashed on a pool thread; made on the server's. It answers ids and nothing about places: `command` puts them there, by
  its own rights, quotas and undo, as the note `every_client` tells (its table is what `GmViewGameTests` places by). The game never
  deletes a map, so `maps.json` names each by the hash of its colours and one that shows the same is given again, after a look that the
  world still has it so; a new one counts as a block built below the owner. Undo leaves maps, as it leaves saved templates.
  Below the owner a map is given only when it is such a picture (`MapPicture.is`): another may show where somebody lives.
- `building/`: plan (`BuildPlan`: fill/set/layers/template/save, no world needed for unit tests) and build/undo job
  (`BuildJob`). `CellReader` turns block strings and vanilla's structure templates into `Cell`s, each with what the
  content checks ask. A template's blocks are written as an undo's are: exact state and data, no shape updates among
  themselves, only where the world differs (`GmTemplateGameTests`). It may be mirrored and turned, by vanilla's transforms; since
  no shape update mends them, `CellReader.mirrored` swaps the left and right of corner stairs and double chests itself, which
  vanilla's `mirror` does not always do. `save` reads a box in the job's portions and writes
  vanilla's template file off the server thread (`TemplateSave`): vanilla's own `fillFromWorld` and `/place template` do
  the whole box in one tick, and `/place template` also spawns the template's entities again and is not recorded whole
  (#563). Its entities (`TemplateEntity`) are saved and laid only where the op says `entities`, after the last block, a few a portion: decided and
  charged before anything is written as the `summon` commands they are (`EffectDecisions.decide`), recorded as summoned, so the
  undo takes them away (`entitiesComeBackWithTheirPlace`, `aTemplatesEntitiesAreSummonsToTheRights`); the block each stands in is
  recorded unchanged, so the undo loads its chunk (`entitiesFarAwayComeAndGoWithTheirRiders`). Each decision parses one command on
  the server thread, and only for as many as the hourly `summons` quota still has room for. Below the owner a template's block data is left
  out (`data_left_out`), or a saved chest would copy its items.

- `view/`: top-down map (`MapView`, like a vanilla map), side/top/bottom view (`LookView`), eyes (`EyeView`), blocks as text
  (`BlockText`) or, in a larger box, counted and found (`BlockCount`), what they hold (`BlockContents`: each asked as the `data get
  block` that reads it, a claimed container left out; a job, as 64 barrels of full shulker boxes took 482 ms at once), a place beside another or a template (`BlockCompare`), a map in numbers (`MapView`, `image: false`), PNG without AWT (`Png`). They read blocks through
  `world/Rays.Chunks`, which asks for each chunk and section once a step.

- What a command cost: every line the GM runs goes through `CommandRunner.run`, which times it on the server thread, and a
  result says `held_server_ms` when that is a tick or more (`GmPlaceGameTests.aCommandSaysWhatItHeld`). No list of commands and no limit: a budget
  cannot cut a command, so its sender is told. Of a line that goes on off the tick it is the longest stretch.
- A structure of vanilla's (`place jigsaw|structure`) is found off the thread and written in vanilla's own steps as a job
  ([levers](levers.md)).

- Idle time (`Ticks.idle`, #823, #789): where the server would sleep until its next tick (`waitForTasks`, reached once its
  own tasks and chunk work are done; `mixin/MinecraftServerMixin`), waiting world calls, then jobs whose wait is over (`Job.due`) or that have work, take a turn
  of at most 2 ms, and the server looks at its own tasks again; no turn starts within 2 ms of the next tick (one call or
  one portion of a job is not cut short). Nothing to do: the server sleeps. Each turn flushes the journal, since the next tick
  may save the chunks. The tick's share stays as it is: the floor on a server with no idle time. A paused single-player
  game stays still. Tests: `JobsTest`, `GmIdleGameTests`.
- Stopping: `GmServer.stop` lets go of every chunk ticket while some of those chunks are still being generated. On 1.21.1
  vanilla's unload queue could then hold the server thread for ever (an unload still queued for a chunk that came back and
  that a neighbour's generation needs goes back at once, a stopping server always has time for the next one, and the generation waits for that very thread), so
  each queued unload has one turn a tick (`mixin/ChunkMapMixin`; `GmIdleGameTests.anUnloadThatWaitsDoesNotHoldTheServer`).
  26.1 waits for the chunk itself.
- An empty 26.x server pauses itself: vanilla then neither ticks, unloads nor saves chunks. While the game master works
  (`GmServer.awake`: a call changed something, a job goes on, a call waits for ticks, chunks are held or still to be let go) the server does not count as empty,
  so it ticks, and pauses again `pause-when-empty-seconds` after the last work, saving the world as it does. A call that
  only reads is answered in the paused server's idle time and wakes nothing.

- Server-thread budget (`work/Ticks`: the budget, the world-call queue, pacing, the `lag` event, the measured tick rate
  and the jobs' clock; `GmServer.tickEnd` runs the tick's other work around it): `GmServer.onMain` from another thread queues the
  call; queued world calls run at tick end
  before jobs, sharing `work.ms_per_tick` (at least one call per tick, except after a call that ran past the tick
  length: the queue then waits the ticks that repay that overrun, each repaying the tick length less the server's own
  measured work, at least a tenth, `work/Pacer`, BUG-329: vanilla's watchdog measures how far the server is behind its
  tick schedule, so back-to-back 1 s scripts, each inside its deadline, stopped a server reporting a 60 s tick;
  `PacerTest`; only on a dedicated server, where the watchdog runs: never in GameTest or single-player); on the server
  thread it runs at once; a
  throw completes the call's future, never the tick. No lag guard: nothing reacts to the server's measured lag (no
  pause, slow-down or shutdown, after a crash either; Artem, 07.12 and 20.12.2026: abusable by anyone who can lag the
  server with redstone, and no real mod switches itself off; the owner's limits are plain config). Status `tps` is the
  measured rate from `work/TickRate` (ticks started per second of wall time; time lost between ticks counts, never
  derived from mspt, `TickRateTest`), information only. Bots tick within their own fixed budget (`bots.ms_per_tick`)
  in turns (`bot/Turns`, #654): at most that budget plus one bot's tick per server tick (`TurnsTest`,
  `GmBotGameTests.botTicksStayWithinTheirBudget`). Owner limits (F9, design 3.5-3.6): the profile's `[limits]` per player (the
  agent's own: per agent) over a sliding 10 minutes, summed, below owner, charged with the hourly quotas in
  `Charges.charge` (all or nothing, a `Usage.Need` per rate row with its window): `explosives` (`Effect.explosions`: summoned
  `#almighty:explosive`, or one per fork of a table's `world.explosive` command), `explosive_size` (the argument an
  effect table names, `{"kind": …, "size": "<argument>"}`), `blocks`, `summons`; over → 429 `limit` with `limit`,
  `used`, `needs`, `window_minutes`, `who_can_allow` (the owners) and `plain`, never a question; so does every 429 of an
  owner default, `quota`, `areas`, `max_rules` and `max_files` (429 `limit`), `rate`, `jobs` and the admin asks' `ask_limit` too
  (G34, G56; a player's 3 waiting questions and 1000 in all are stability caps marked `hard`: "No right on this server
  allows it") (`Dispatch.ownerDefault`, `DispatchTest.everyPolicyRefusalSaysWhoCanAllowIt`). Live caps
  (`LiveMobs.check`, at decision time when a call or a rule's filled command summons living entities, by default
  attributes, armor stands aside): `live_mobs` per requester (`Journal.summonedBy`) and `live_mobs_area` per 4×4
  chunks around each command's own place and dimension (any GM summon tag), over loaded mobs with AI (scanned once
  per tick, again after a call that passed); NoAI ones (and `{NoAI:1b}` summons) do not count; over → 429 `limit`
  with `try`. Rules' filled commands are read into effects at each fire on a world with limits.
  One `how_much` column (E2.5): `[quotas]` (hourly, `bot_minutes` too), a plugin's per-player quotas and `max_level`,
  the profile's `[limits]` (10 minutes) and live caps are rows of the rights table (`rate` counter/n/window, `max`,
  `live`), a plugin's value above the rows of its counter; `Charges.amounts` reads them for one subject, `Charges.chargeCounters`
  charges every `rate` row (`Bots` charges its minutes there) and `LiveMobs.check` reads the `live` ones. Tests: `UsageTest`, `LadderTest`,
  `EffectTableTest.sizeArgumentNamed`, GameTest `GmCapsGameTests`. Vanilla caps one `fill`/`clone` at 32 768 blocks; one agent call may fill/clone/fillbiome at most 131 072
  positions in all (`act/CommandVolume`, 400 "use build"): larger work uses `build`. The volume is read from the parse
  (E2.10): each box from its parsed corners per `execute` fork, summed over the forks (`CommandWalk.Walked.volume`
  of the two arguments the command's effect-table entry names as its `box`: fill, clone, fillbiome, setblock, a mod's by
  its own table; `Amounts.volume`, set by `EffectReader`; the same box charges the blocks quota in `CommandContent`), so a write repeated per entity counts once per entity it runs for; checked in `EffectDecisions.decide` for
  the owner too, a function's lines cumulatively as they are decided, and a rule's command at each fire
  (`GmLimitsGameTests.fillVolumeCountsEveryFork`).
