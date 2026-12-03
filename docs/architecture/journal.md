# Audit, pause, journal and consistency

The audit log, pause and stop, the change journal behind every undo, and holds and the global lane for parallel workers.

- `command/AlmightyCommand`: owner command `/almighty` (permission level 4): agents, `pause [agent]`/`resume [agent]`, `stop [agent]`, `cancel <job|all>`,
  `log [agent|player] [count]`; pause, resume, stop, cancel, `undo since` and `undo <change>` also for a verified owner from
  `policy.toml` typing them in game without op (principle 2, G61, `AlmightyCommand.stopper`, `GmAuditGameTests.aPolicyOwnerStopsTheGmWithoutOp`).

- `audit/`: `Audit` writes one JSON line per call with effects and per refusal (`Dispatch` listener) to
  `logs/almighty/audit-<date>.jsonl` on its own thread (never the server thread), keeps the last 1000 in memory
  (`/almighty log`, `audit {limit, agent?, method?}`), deletes files older than `audit.days` (30); successful reads
  are not logged. GameTest keeps it in memory. A plain writer instead of a log4j2 appender: configuring an appender
  changes the server's global logging, which panels and other mods own. Parameters are clipped to 4 KB on the calling
  thread (`Dispatch.clipped`); the writer uses a `FileOutputStream` (interrupts cannot close it), stops on an end
  marker, and reopens after an IO error. `Pause` (kept in `config/almighty/pause.json` across restarts, E0.9; in memory in GameTest; an unreadable file
  pauses every agent): a paused agent (or all) gets 423 for calls with effects except
  `cancel`, `area.release`, `rule.remove`, `bot.remove` (cleanup); its builds and undos freeze in the queue
  (`Job.effects`, `Jobs.paused`; views and area preparation go on), its bots stop and get no new programs
  (`Bot.controller`); `pause` of all also skips rules with a script and every rule an agent made (an owner-floor
  agent's too; only the console's and internal rules run on). The console, internal callers and the owner's commands
  (`/almighty undo`) are never paused (`Pause.paused`; the agent name `internal` is reserved, `Agents.RESERVED`), so the
  owner's undo runs during a pause of all (E0.8, `PauseTest`, `GmAuditGameTests.ownersUndoRunsDuringPauseOfAll`).
  `/almighty stop [agent]` (E0.9, `GmServer.stop`): pause, cancel that agent's jobs (every agent's: all but `internal`),
  which closes their changes so `/almighty undo` reverts them, stop its bots and turn its rules off (`Rules.turnOffAgents`);
  a server stop still counting down is called off and players told (G84, `Restart.cancel`, `RestartTest`);
  `resume` lifts the pause only. `/almighty cancel <job|all>` ends any job, or every job, now
  (`PauseTest.pauseSurvivesAReload`, `GmAuditGameTests.stopEndsJobsRulesAndBots`).
  `Dispatch.current()` is the caller of the running call; `GmServer.onMain` carries it to the server thread, so jobs
  (`Job.agent`) and bot programs know which agent acts; the future completes inside the caller's scope, so
  continuations on the server thread act as the same caller.

- `mixin/PlayerListMixin`: respawning a bot with its own class (see Bots and vision for why). `mixin/LevelChunkMixin`:
  the change journal's hook on `LevelChunk.setBlockState` (no event reports every block write); records only
  while GM work runs on that thread (`Journal.current`), otherwise one volatile read.

- `audit/Journal` (step 8): every call with effects opens a change (`Dispatch.Around`); its writes on the server
  thread (world calls via `GmServer.onMain`, and its jobs, which retain the change) are appended to
  `<world>/almighty/changes/<id>.bin` (header, block-state palette, position, state before and after, block entity
  data before), flushed every tick, so a crash mid-build leaves an undoable change (`index.json`, rebuilt from file
  headers after a crash: `interrupted`). Kept by age and bytes (E3.7, owner settings `journal.max_days` 30 and
  `journal.max_mb` 256: change files plus index entries; a safety cap of 20 000 changes, since restore lists, summon
  caps and `status` walk the index on the server thread, so one busy rule's minute changes keep about 14 days, not 17 h), oldest dropped first and counted (`status.gm.journal`: `bytes`, `max_bytes`, `oldest`,
  `dropped_by_age`, `dropped_by_size`, `dropped_by_count`; an INFO line at most hourly; age also pruned once a minute on a quiet server;
  `JournalBoundsTest`); the newest change and the one ending are never dropped: one
  that alone outgrows half the byte bound or 2 million positions stops recording and is kept `truncated`, a change whose file write fails is kept `failed` (both
  `undo: partial` in the index and `changes`, `undo_partial` in the call's result and its jobs, "not fully undoable" on
  the receipt; `status.gm.journal` gives the pressure; E0.11, `DispatchTest.aPartlyRecordedChangeIsSaidInTheResult`,
  `GmJournalGameTests.anOversizedChangeIsKeptTruncatedAndAFailedOneMarked`). `undo {change}` /
  `/almighty undo <change>` revert in reverse write order (G123: the player who asked hears in one line what stayed and what could not be reached, `RevertReport.left`), conflict-aware: a position goes back only if it still
  holds the block the change put there (any state of it: wire power, a door opened), and a container only while it
  holds what the change's build write left in it (journal record type 8, a contents hash); the rest are `conflicts`
  in the job (`BuildJob.revert`). Every revert result carries `report` (`audit/RevertReport`, E3.8): `restored`,
  `kept` (changed since, left), `missed` (unloaded, offline, a gone mod's blocks, what the journal did not record) by
  part, blocks `pending` until the pieces finish (a wait waits for the last piece). `undo {job}` is the same revert of the job's change (one undo, E3.1). Another agent's or
  requester's change needs `undo.any`; reverting an undo (a redo) needs the owner. `changes {limit?}` lists them;
  receipts and audit lines carry the change id. A rule's writes, every fire of it (a declarative rule's commands and,
  since E3.5, a script rule's own writes, through `Guard.recorded`), go to one change per rule (method `rule <name>`,
  its creator as agent and requester), open for up to a minute (`GmServer.RULE_CHANGE_TICKS`), then revertible
  (`GmRuleGameTests.scriptRuleWritesAreJournaled`; about 0.1 µs per fire). What a busy bot does (blocks its packets and
  its player's tick write) goes into a change per bot, agent and program requester, open a minute the same way (method
  `bot <name>`, `GmServer.botChange`, E3.6; the running program's agent and requester; an idle or dead bot opens none;
  about 0.2–0.7 µs per busy bot tick): an undo takes back what it placed, and a block it mined comes back once every
  drop of that break is taken back (record type 13 from the loaders' break event; G12: what `destroyBlock` spawned,
  items, a container's contents and orbs, as type 14, `mixin/ServerPlayerGameModeMixin` bracketing the call, written only
  when the break returns; the revert piece takes them back as it writes that position, after its conflict checks: an
  item or orb still lying untouched is discarded, one picked up comes out of that bot's inventory or experience, all or
  nothing per position); a container a bot's change emptied or filled comes back only as the bot gives back what it took (all or
  nothing) and gets back what it put in, else stays (G73, `GmServer.restoreEdit`,
  `GmBotGameTests.aBotsChestWithdrawalIsUndoneWithoutDuplicates`); a command's
  `setblock|fill … destroy` inside GM work opens the same frame (G108, `mixin/LevelMixin` on `destroyBlock`,
  `Journal.destroying`), so a container comes back only with its drops taken back; drops someone else has, or a break without a complete record, keep it mined (`mined_kept` in
  the piece: putting it back would make it twice) (`GmBotGameTests.aMinedBlockWhoseDropIsGoneStaysMined`); `/gm undo` skips an open bot change as it does an open rule change, and `/almighty stop`
  closes the agent's open changes (`GmBotGameTests.aBotsWorkIsUndone`). Players and summons (F6): around a `command`, `function`, `script` or `undo` call on the
  server thread (`GmServer.onMain`) every online non-bot player is copied before and after (`audit/PlayerSnapshot`,
  about 8 µs per player); what changed (slots, effects, experience, game mode, place) is one delta record per
  player, and the index lists `players`. Fresh entities (`mixin/ServerLevelMixin` on `addFreshEntity`: not loaded or
  re-dimensioned ones; not players, item drops, experience) get the tag `almighty.c<change>` and a record with a
  fingerprint of what they hold (`Journal.held`: every `/item` slot through `Entity.getSlot`). Undo
  (`GmServer.revertOthers`; entities once, `entities_undone`; each player once, `restored`) discards loaded tagged
  entities that still hold what they held (`missing`, `kept` for the rest: a dressed armour stand stays) and
  restores players as one plan per change (`PlayerSnapshot.restore`): a slot goes back only where it still holds
  what the change left (more of the same item keeps the later count, `slotBack`), and what the change took comes
  back only if everything it gave can be taken back (half a trade never duplicates). An offline player's part stays
  pending (`incomplete`; the change is not marked undone); a player who died in the call is not recorded (drops).
  The victim's restore (F7, `audit/Affected`, `feed/Restore`): the index keeps each change's `area` (chunks per
  dimension, a box beyond 64; left out of `changes`); `/gm restore` (menu `[Done to me]`) lists the last 24 h of
  changes not made for that player that touched them: their delta, blocks in a claim they belong to
  (`Claims.claimedFor`: strangers kept out, they may build), blocks in chunks their own requests built in, entities
  tagged near them (32 blocks). `/almighty restore <change>` (their own typing or click) reverts only their part
  (`GmServer.revert` with a `Journal.Part`: their delta, blocks in those chunks, entities near them or in them),
  asking and telling nobody, never marking the change undone; items it took from them come back only with what it
  gave others (`PlayerSnapshot.restore` with a victim; those slots are `taken` and skipped by a later undo). An
  agent's `undo {change, for}` with the victim's ticket and no `undo.any` falls back to that part (`part_of`).
  Afterwards (F8, `audit/Afterwards`): an explosion whose direct source carries `almighty.c<change>`
  (`mixin/ExplosionMixin`: 1.21.1 `Explosion.finalizeExplosion`, 26.x `ServerExplosion.interactWithBlocks` and
  `createFire`, never the entity damage, so what a blast kills drops its loot), the ticks of
  fire a change lit (`mixin/FireBlockMixin`) and of any fluid it poured (G54, G67: its flow, `mixin/FlowingFluidMixin`
  on `FlowingFluid.tick`, so water washing a torch or crop away is the change's; G119: a falling block it placed falls and lands into it, `FallingBlockMixin`, `FallingBlockEntityMixin`, its drop suppressed; and lava's random
  tick that lights fire nearby, `mixin/LavaFluidMixin`; fluid and fire it writes are known in turn; lit and poured positions kept in `Journal.litAt`, 65 536 at most) record into
  that change through `Journal.extend` (`<id>.<k>.bin` beside `<id>.bin`, read after it, closed after 100 idle
  ticks; the index's `positions` grows, `afterwards` counts the files, and its `area`, `near` and `players` take
  what they touched, so the victim's restore finds a blast); a still-running change takes them itself. Frames a
  throwing blast left are unwound at tick end (`Afterwards.unwind`).
  While such a blast or fire tick records, no item or experience entity spawns (`ServerLevelMixin`), as builds drop
  nothing. An undo first closes the change's afterwards-file on the server thread (`Journal.reverting`) and from
  then on its TNT and fire record nothing more. Strike windows: a `command`/`function` call whose commands the
  effect reader classifies `world.explosive` opens, for its change, a window of 48 blocks (x/z) around each place it
  acts at for 2 minutes (`GmServer.strikes`, `Journal.strike`, 256 at most; the change is kept even if the call
  wrote nothing, `Change.keep`); an untagged explosion centred in one
  records into that change (a mod's delayed strike), and the result carries `explosions {undo, within, seconds}`,
  which the summary line states (F8a, `BriefTest`; `GmBlastGameTests.delayedStrikeInWindowUndone`). Strike
  snapshots (F8b, `audit/StrikeShots`): the same call, and any command whose effect-table entry names a `reach` whatever
  its kind (E3.10: a mod's terraform as much as its nuke; no explosion window then), copies the block sections (air-only
  ones as a mark) and block entity data of the loaded chunks within the table's `reach` (`EffectTable.Entry.reach`,
  default 48 for an explosive one, at most 512)
  and chunks loading there in the window (the loaders' chunk-load event, before anything writes to them); a chunk
  unloading is copied as it leaves (its comparison queued for the slices) and that copy is its new baseline. When the window ends (2 ms slices at
  tick end) or before an undo (`StrikeShots.finish`; unloaded chunks are leased first; the bridge thread waits), each
  copy is compared with the section at its place now (whichever object holds it): destroyed or replaced positions
  (old state not air, another block now) and new fire become the change's writes; skipped: positions any change
  recorded through the hook meanwhile (`Journal.recordedByAny`: another agent's build in the box stays theirs) and
  positions a player broke (the loaders' break events); a container a player used comes back without the copy's
  contents (no duplicate). Block entity data: 8 192 tags over all snapshots. Why not the write hook alone: Incoming 3.14.3's 1 kt ruins sent 2.9 % of 194 501
  changed positions through `LevelChunk.setBlockState`, write sections directly and swap section objects. Bounded:
  32 768 copied sections in all, 8 192 block entities per snapshot. `-Dalmighty.strike.measure=true` logs how many
  recorded positions the hook saw (`GmBlastGameTests.strikeWithoutExplosionUndone`, `reachKindGetsSnapshot`, `EffectTableTest.reachReadAndBounded`).
  Killed living entities (E3.4, `mixin/LivingEntityDeathMixin` on `die`): inside GM work the entity's data (health set
  to its maximum), UUID and place go into the change (record type 12) with the item drops and orbs its death spawned
  (tagged `almighty.k<change>` by `ServerLevelMixin`); an undo brings it back through vanilla's `summon` (a new UUID, no
  riders) only while every item it dropped is still there holding exactly what it dropped, taking them back once it
  stands, else it stays dead (`killed.kept`: someone has the loot); deaths nest (a stack per thread); one the change
  itself summoned is not recorded; a death a mod cancels is not recorded; an
  unloaded chunk leaves the change revertible; players are never recorded (their death drops their inventory); a
  non-living entity killed (`EntityKillMixin`: an item, a minecart) makes the undo partial unless the change kept it whole before its command (G53): such a target is recorded as removed and an undo summons it again under its own UUID while nothing stands in its place (G89, `GmJournalGameTests.aKilledArmourStandComesBack`)
  (`GmJournalGameTests.killedEntitiesComeBackWhileTheirDropsLie`).
  Global settings (E3.2, `world/Globals`): a `command` or `function` line the global lane parses as time, weather, a game rule,
  difficulty or the world border records (type 9) the fingerprint it left and the vanilla commands that restore the value
  before it (commands, not the settings' Java APIs, which differ between 1.21.1 and 26.x); an objective, a team or a boss bar it
  adds records its removal (G17: `team add` and `bossbar add` are journal in the vanilla table); an undo runs them newest first while the setting still holds what the change left (`globals.restored`,
  `conflicts`); score edits and other team and boss bar edits make the change's undo partial (`unrecorded`). A command call that ran an
  effect whose table `undoable` is none or partial (not a read or chat) marks its change partial too (`effects`, G59, `Api.markUnrestorable`;
  the receipt then says "not fully undoable"; `GmJournalGameTests.anUnrestorableEffectLeavesItsChangePartial`). Rules' and scripts' commands
  are not recorded, and one that changes a lane setting, objective, team or boss bar marks its change `unrecorded` (G51,
  `Consistency.unrecordedGlobal` on the lane's parse; `GmJournalGameTests.aScriptsGlobalSettingLeavesItsChangePartial`); a function the owner runs in one go records the settings its lines name, read around the whole run
  (`Consistency.recordAround`); the border is per dimension on 26.x (`worldborder <dim>`), its size the target it moves to
  (`GmJournalGameTests.undoRestoresGlobalSettings`, `undoRestoresAFunctionsGlobalSettings`).
  Block-entity-only edits (E3.3): a vanilla container's slot (`mixin/ContainerEditMixin`, `HopperEditMixin`: hoppers
  override without super) and `data merge|modify block` (`BlockEntityEditMixin` on `loadWithComponents`) keep the entity's
  data before the change's first edit there (record type 10, `Journal.beforeEdit`; loot containers before their loot rolls,
  `LootContainerEditMixin`; furnaces, `FurnaceEditMixin`), and what it holds when the change ends (type 11); an undo
  replaces the entity with the data before (`Mc.replaceBlockEntity`: loading merges, so a name added since would survive;
  `BuildJob`'s own restore replaces too) only while it still holds exactly what the change left, so nothing taken or put in
  since is duplicated or lost; a block the change also wrote keeps the pre-edit data in its write's record; an edit in an
  unloaded chunk leaves the change revertible; a `setChanged` no hook covered (a mod's container, an item handler) makes
  the undo partial (`unrecorded`). About 30–160 ns per hopper `setItem` outside GM work, 140–410 ns inside a change
  (`GmJournalGameTests.blockEntityEditsAreUndone`). Moved or rewritten entities (G53, `audit/EntitySnapshots`): every
  loaded non-player entity a command resolves as a target (`mixin/EntitySelectorMixin` on `findEntities`, and a
  command's own source entity, `mixin/CommandSourceStackMixin` on `getEntityOrException`) is kept once per change
  before the command runs, place, rotation and full data (record type 15), unless the command's path is a read or chat
  in the effect tables (`mixin/PerformCommandMixin` brackets `Commands.performCommand`; the mod's own parse walks and
  target counts are `EntitySnapshots.quiet`) or the change summoned it (an `execute store` writes, G102); at the change's end what differs is recorded
  (type 16: place and a fingerprint of its data without what ticks by itself). Undo (`EntitySnapshots.restore`, newest
  first) puts it back only while it is still what the change left (same dimension, within 16 blocks, same
  fingerprint; else `moved.kept`): moved only through vanilla's `tp`, rewritten by discarding it and summoning its
  saved self under its own UUID (loading data into a live entity merges: a name, tag, effect or modifier added since
  would stay), riders and vehicle put back, kept in the undo's own change first. Bounds: 256 entities and 4 MB of their
  data per change (beyond: `unrecorded`, and the effect reader says `partial` for a command targeting more); cost one
  entity save at first touch and one at the end (tens of µs each). So `tp`, `spreadplayers`, `rotate`,
  `data … entity`, `attribute`, `effect`, `enchant`, `item|loot replace entity` and `tag` of entities are `journal`;
  a player's tags and attributes stay `none` (`GmUndoKindGameTests.movedAndRewrittenEntitiesComeBack`). Not
  recorded: a script's own Java edits of an entity, the ender chest. Writes are recorded at the start of `setBlockState` (true order; a block that
  rewrites itself while placed, such as redstone wire, reverts exactly). The index is saved at most every 5 s
  (tick end), one line per change, each serialized again only when touched, written by its own thread (50 000 changes:
  under a millisecond of the server thread); a change still running cannot be reverted; a revert is split into
  pieces of consecutive writes within 128×128 blocks (so spread-out changes stay within the chunk budget) that run
  one after another from the last writes back (`BuildJob.after`: exact reverse write order, also across pieces;
  over 64 such pieces, as when writes alternate between far places, pieces are 128×128-block regions instead),
  all or nothing, and the change is marked undone only when every piece finished. A block whose mod is gone is never written as air: its positions
  are skipped as conflicts named in `missing_mod` and the rest reverts (E0.10, `Journal.Records.missing`); the owner's
  force (`/almighty undo since … force`) also reverts positions whose new block is gone. `/almighty undo since <30m|12.30>
  [agent|all] [force]` (level 4, `GmServer.undoSince`; a change with skipped blocks is not marked undone, so it stays revertible) reverts every change of that agent, its own `undo` calls included (G82; an undo whose target is in the window cancels out with it and both are left; all: every agent's and
  the GM datapacks' functions', not the owner's own) since then, first closing the open minute-changes of rules, bots and packs (G4; a change still being
  written, as a running job, is named in the summary as `open`), newest first, each after the one before finished, with one summary line (conflicts,
  missing_mod, failed) (`GmJournalGameTests.undoSinceRevertsOnlyThatAgentNewestFirst`, `aMissingModsBlockIsSkippedTheRestReverts`). Caveat: work the server thread runs inside a GM call (a script that loads a chunk drains queued
  tasks, player packets included) is recorded into that call's change; scripts must not load chunks (deny list).

- Consistency under parallel workers (VISION V22, brief X3; `world/Consistency`, `Holds`, `GlobalLane`): block work for
  one request holds its box while its journal change is open and `consistency.hold_seconds` (60) after it ends;
  `build` (plan bounds; claimed before the block quota is charged) and a `command`'s or `function`'s
  commands whose kind holds (E8.6, ADR-12: the effect tables' `holds`, vanilla's `blocks` and `world.explosive`, so a
  mod's or datapack's command joins by its own table; `CommandZones.shape`, the same Brigadier walk as the zone check:
  what it writes, else the hull of the coordinates it names, widened by the entry's `reach`; summons and moves hold
  nothing, entity holds deferred; boxes known only without a moving `execute`), held
  one hold per box (never their hull; at most 256 per change) and never dropped while their change is open, meeting
  another owner's hold (G13: below the owner, a script's or rule's command whose parsed box meets one does not run,
  `CommandRunner.HoldCheck`, decided before it writes; a script call's result says `busy` with its change; a GM bot's
  break or placement there is refused at the world event, `Consistency.heldAgainst`; a script's direct Java writes are
  held only after its change ends; `GmConsistencyGameTests.scriptsAndBotsMeetHoldsToo`) are refused 409 `busy` with `holder` (player, agent, what, where, change, `running`/`free_in_seconds`; never the agent's
  summary, V23) and write nothing. Owner = the requester, else the agent unasked: the same owner never blocks itself;
  in-process calls neither wait nor hold; `override: true` passes for the owner's work only (else 403). Undeclared
  writes (scripts, moving `execute`, macro lines) are held from the change's written bounds once it ends
  (`Journal.onEnd`) unless 128 blocks wide or more (writes far apart); a change that wrote nothing holds nothing; on the
  GameTest server only the owners a test names hold and meet holds (`Consistency.testHolds`: tests run side by side on
  26.x and share one agent and nearby places). Global settings (E8.6: a command of a kind the effect tables put in the `lane`,
  vanilla's `world.shared` and `world.rules` but scores, teams, storage, forceloads and waypoints, that names a value
  beyond the setting's own nodes: time set/add, weather, gamerule <rule> with a value (an entry's `"lane": 2`),
  difficulty with a value, worldborder but get, tick, the world spawn, the default game mode, and a mod's or
  datapack's command its table classifies so; parsed, the command `execute … run` runs; an `execute` whose
  condition ran no branch, `ran: false`, changed nothing) run one at a time on the server thread and are numbered in
  the lane as each line runs (`Consistency.runRecorded`: a later line refused at run time loses none); each result gets `global {kind, lane, state}` and answers after
  `consistency.global_settle_ms` (1000, counted as server ticks: 20, run at tick end in the caller's scope, so a
  call queued before it always lands first, whatever the tick speed) with the state then and `then` (a later change of the same kind by another
  owner within `consistency.global_window_seconds`, 60); a feed event `global` names what it `overrides`; the earlier
  requester's receipt is followed by "After your request, Bob's request ran /time set midnight 0.1 s later: that is
  what holds now" (`almighty.global.overridden`), at once if the request was already answered: whether or not it
  makes a receipt (`GlobalLane.answered`, by ticket: its receipt, the agent's closing reply, a call returning with no
  receipt waiting, or a request dropped without one; `timeOnlyRequestHearsWhatHoldsWithoutAReceipt`). The same value again or the same
  owner's newer change is no override. Rules and `policy.toml` are not in the lane: rules are per name and bound to
  their creator, and policy edits already compare-and-swap (409). The recent changes view is not a second mechanism:
  workers read what the GM did, where and for whom from the memory action log (a request's `context`,
  `memory.search`, privacy by `Privacy`) and their player's own changes from `changes {mine: true}`. Load test: `analyze.py` reports 409 `busy` per request type
  (`busy_by_type`). Tests: `HoldsTest`, `GlobalLaneTest`, `EffectTableTest.shippedConflicts|conflictsAreData`, GameTest
  `GmConsistencyGameTests` (`dataKindsJoinTheLaneAndHold`).
