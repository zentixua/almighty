# Audit, pause, journal and consistency

The audit log, pause and stop, the change journal behind every undo, and holds and the global lane for parallel workers.

- `command/AlmightyCommand`: owner command `/almighty` (permission level 4): agents, `pause [agent]`/`resume [agent]`, `stop [agent]`, `cancel <job|all>`,
  `log [agent|player] [count]`; pause, resume, stop, cancel, `undo since` and `undo <change>` also for a verified owner from
  `policy.toml` typing them in game without op (principle 2, G61, `AlmightyCommand.stopper`, `GmAuditGameTests.aPolicyOwnerStopsTheGmWithoutOp`).
  The tree is built in `AlmightyCommand`; the undo subcommands (`undo`, `undo since`, `cancel`) run in `command/UndoCommands`,
  the owner's answers and policy subcommands (confirm, deny, grant, grants, show, inbox, role, owner, script, policy undo) in
  `command/PolicyCommands`.

- `audit/`: `Audit` writes one JSON line per call with effects and per refusal (`Dispatch` listener) to
  `logs/almighty/audit-<date>.jsonl` on its own thread (never the server thread), keeps the last 1000 in memory
  (`/almighty log`, `audit {limit, agent?, method?}`), deletes files older than `audit.days` (30); successful reads
  are not logged. GameTest keeps it in memory. A plain writer instead of a log4j2 appender: configuring an appender
  changes the server's global logging, which panels and other mods own. Parameters are clipped to 4 KB on the calling
  thread (`Dispatch.clipped`); the writer takes one line at a time, at most 10,000 waiting, and opens the file for each;
  what it cannot take or the disk refuses is counted (`Audit.dropped`). `Pause` (kept in `config/almighty/pause.json` across restarts, E0.9; in memory in GameTest; an unreadable file
  pauses every agent): a paused agent (or all) gets 423 for calls with effects except
  `cancel`, `area.release`, `rule.remove`, `bot.remove` (cleanup); its builds and undos freeze in the queue
  (`Job.effects`, `Jobs.paused`; views and area preparation go on), its bots stop and get no new programs
  (`Bot.controller`); `pause` of all also skips rules with a script and every rule an agent made (an owner-floor
  agent's too; only the console's and internal rules run on). The console, internal callers and the owner's commands
  (`/almighty undo`) are never paused (`Pause.paused`; the agent name `internal` is reserved, `Agents.RESERVED`), so the
  owner's undo runs during a pause of all (E0.8, `PauseTest`, `GmAuditGameTests.ownersUndoRunsDuringPauseOfAll`).
  `/almighty stop [agent]` (E0.9, `GmServer.stop`): pause, then the scope stop of each of that agent's roots (every
  agent's: all but `agent:internal`; [scopes](scopes.md)): its jobs cancel, which closes their changes so `/almighty
  undo` reverts them, its bots leave and its rules are removed, in one tick;
  a server stop still counting down is called off and players told (G84, `Restart.cancel`, `RestartTest`);
  `resume` lifts the pause only. `/almighty cancel <job|all>` ends any job, or every job, now
  (`PauseTest.pauseSurvivesAReload`, `GmAuditGameTests.stopEndsJobsRulesAndBots`).
  `Dispatch.current()` is the caller of the running call; `GmServer.onMain` carries it to the server thread, so jobs
  (`Job.agent`) and bot programs know which agent acts; the future completes inside the caller's scope, so
  continuations on the server thread act as the same caller.

- `mixin/PlayerListMixin`: respawning a bot with its own class (see Bots and vision for why). `mixin/SleepStatusMixin`: a bot that is up is not among those who must sleep. `mixin/BlockMixin`: a
  block that a build, undo or recorded command breaks through its knock-on updates (a lantern or torch losing its support, a rail or
  redstone wire popping off) drops nothing where an undo would put
  it back (`CommandRecord.restores`: the open change covers it or a running command's copied box holds it; N9);
  elsewhere vanilla drops it (one thread-local read per `Block.dropResources` with no change open; NeoForge's `BlockDropsEvent` would serve
  there, Fabric has no such event). `mixin/NeighborUpdaterMixin` (#817, #859): the places of a running revert
  (`BuildJob.holdsBack`: every piece of it, while the change's block or what the revert put back stands there) hear neither
  shape updates nor neighbour changes from the revert's writes, since between its first write and its last they stand
  as they stood at no time. One still to be written popped off the floor that went first, and a logging mod recorded that as the
  world's doing (Ledger's `gravity`), so the next rollback took the place for changed since; its own write ends it as
  recorded. One already back came off because what holds it comes later at the same height (a vine beside its wall, a rail
  on a slope). What a place missed is kept, a byte each by section, and told once everything is written (`BuildJob.settle`, a last pass of the last
  piece, in portions like the writes), also to a place the revert left (a chest somebody filled, `BuildJob.conflict`). A template's places
  are held the same way until it is laid, and hear before the build's next operation. The pieces of an undo
  before the last keep their places and chunks until then, so a wide undo counts against `work.max_chunks` in full to its end.
  A revert or a template cut off between its writes tells nothing, and the next one goes on from there; cut off in the last pass, the
  places not yet told hear with the next change beside them.
  A place the change wrote more than once speaks only at its last write (`BuildJob.between`): the state in between breaks
  nothing already back. Blocks outside the revert hear everything else. It reaches as far as the portion being written:
  what the world does between two ticks of a long revert is the world's. One field read per neighbour update of the game while no revert writes. The journal has no
  other hook on the game.

- Recorded at the operation (undo reverts exactly what the GM's own operations recorded, conflict-aware; nothing
  follows what the game does on its own): a build, undo or revert records each position it writes itself
  (`BuildJob.record`: state before, the state it left, the block entity data from before its clear). Every GM command
  (a `command` call, a below-owner function's lines, a script's `command`/`commandAs`, a rule's commands) runs through
  `CommandRunner.run`, which parses it once and asks `audit/CommandRecord` before running that parse; the effect
  tables say how (`EffectTable.recorded`): `BOX` copies the box the entry names (`"box": [corner, corner,
  destination?]`: `fill`, `setblock`, `clone` with its destination and, in move mode, its source, `place template` by the
  template's size, turned and mirrored as the command says (#563;
  `mixin/StructureTemplateMixin` empties what it overwrites, as `setblock` does, and
  `mixin/ContainersMixin` keeps a copied chest from spilling, unrolled loot included, so nothing lies there that the undo gives back; a build takes the unrolled loot off itself, `BuildJob.put`), `data|item … block`,
  `loot insert|replace block`; argument names that differ by game version as `"targetPos|target"`) before it runs,
  states and block entity data from loaded chunks only (`getChunkNow`), and compares after: a changed state is a write
  (types 2/3, and type 8 for a container it left full), an unchanged state with changed block entity data an edit
  (type 10); `AT` (`"at": "pos"`: `summon`) lists the entities within 2 blocks of each spawn place before and tags the
  new ones after (type 7; nothing ticks between); `PLAYERS` (an entry whose kind acts on players and whose table says some of it
  comes back: `give`, `clear`, `item … entity`, `loot give|replace entity`, `enchant`, `teleport`, `spreadplayers`, `rotate`, `gamemode`, `effect`,
  `experience`, `damage`) copies the online non-bot players its selectors match and who runs it (all online players for a
  random selector) before and after (type 5), and the other creatures they match (type 14, below); `SETTINGS` are the shared settings (below) and, where a score holder argument names
  someone, their scores in the objectives it names (#576; also those an `execute store … score` writes), as type 9 records
  (`Change.setting`: a score's first step at once, all after it as one record at the end, so a rule's count stays small, a setting's likewise (`Globals.then`: a time set again and again too, the ticks the clock ran in between kept); an undo that finds the last of them changed since leaves the older ones; a trigger open to its player opens again, a score's own name or number format is lost and said; an undo puts scores back
  before the objectives they are in; over 1000 scores (`Journal.SETTINGS_MAX`) none of the command's are read and the change is partial, since an undo sets each back by a command, in one tick); `PARTIAL` (the table says none or
  partial) and `UNRECORDED` (journal with nothing named to record it, a mod's entry without a box) record nothing and
  mark the change partial. Where it runs is read as vanilla runs it: the parse's `execute` modifiers are applied to the
  source one by one (as brigadier's `ContextChain.runModifier`), a source a condition drops kept (a superset costs a
  copy, never a missed write); `execute summon` and `if function` are not run twice; a random selector in the chain,
  `execute store`, `execute summon` or a dimension argument of the command itself (`clone from|to`) mark the change
  `unrecorded` instead. Bounds and costs: at most `2 × 131 072` positions per command (beyond, `unrecorded`); copying
  `131 072` positions before and after costs a few ms (`GmUndoGameTests.boxCopyCost` logs it), about 0.5 MB of state
  ids plus block entity tags, transient; a summon costs one entity query per fork; an item command about 20 µs per
  targeted player (`snapshotCostPerPlayer`); every other command a table lookup on the parse it already had. A
  function's lines are recorded one by one, each before it runs, whoever's it is. A script's own Java edits are never recorded: a `script` call or a script rule's fire marks its
  change partial (`script`: "a script ran: undo puts back what its commands recorded"; its commands are recorded each
  at the command). A GM datapack's functions are not recorded at all (they run on the tick, not as the GM's own
  operation; `PackKinds` reads every line that changes anything as `undoable.none`, which the owner decides; the pack
  file itself is a document and its undo removes it). Never recorded: explosions, fire and fluids spreading, falling
  blocks landing, entities killed, what a creature holds, what a neighbour does after a write (a torch outside the box
  popping off), bots' work, what of a player `PlayerState` does not name.

- `audit/Journal` (step 8): every call with effects opens a change (`Dispatch.Around`); what its operations record on
  the server thread (world calls via `GmServer.onMain`, and its jobs, which retain the change) goes into
  `<world>/almighty/changes/<id>.bin` (block-state palette, position, state before and after, block entity
  data before, about 12 bytes for a plain block; the record types: `audit/JournalFiles`). It is encoded in memory and handed to the
  journal's own thread every tick and after each turn between ticks (`flushRecords`: before a tick can save the blocks), so
  the server thread never waits for the disk and a crash mid-build leaves an undoable change. That thread
  (`audit/JournalStore`) does every write of the folder in the order it was handed over; only a disk that stalls while the
  world's own writes go through could lose a crash's last moment
  (so could the index put in order, below, while records wait behind it), and what waits for such a disk stays in memory, at most half of
  `journal.max_mb` for each change. The index (`index.jsonl`) is appended to: one line when a change
  first records past a tick, one when it ends, one for each later mark, the last line of a change counts; it is put back to one line for each change at
  the start, and after 80 000 lines. A change is in the index before its records are in its file (unless the disk refuses the index and takes the records), so at the start a change that was open is
  `interrupted` with what it holds, and a file no change names is deleted (`JournalRecoveryTest`). A change that recorded nothing but is
  kept (documents) has no `.bin`; with the change its `<id>.files.json` goes too. Kept by age and bytes (E3.7, owner settings `journal.max_days` 30 and
  `journal.max_mb` 256: change files plus index entries; a safety cap of 20 000 changes, since restore lists walk the index
  on the server thread and it is in memory, so one busy rule's minute changes keep about 14 days, not 17 h), oldest dropped first and counted (`status.gm.journal`: `bytes`, `max_bytes`, `oldest`,
  `dropped_by_age`, `dropped_by_size`, `dropped_by_count`; an INFO line at most hourly; age also pruned once a minute on a quiet server;
  `JournalBoundsTest`); the newest change and the one ending are never dropped: one
  that alone outgrows half the byte bound or 2 million positions stops recording and is kept `truncated`, a change whose file write fails is kept `failed` (known a moment after the write, so a call may have answered before; both
  `undo: partial` in the index and `changes`, `undo_partial` in the call's result and its jobs, "not fully undoable" on
  the receipt; `status.gm.journal` gives the pressure; E0.11, `DispatchTest.aPartlyRecordedChangeIsSaidInTheResult`,
  `GmJournalGameTests.anOversizedChangeIsKeptTruncatedAndAFailedOneMarked`). `undo {change}` /
  `/almighty undo <change>` revert pieces in reverse write order, each piece bottom up (#587: a rail or redstone wire
  finds its support already back; at one height, reverse write order, so a position written twice ends as it was first) (G123: the player who asked hears in one line what stayed and what could not be reached, `RevertReport.left`), conflict-aware: a position goes back only if it still
  holds the block the change put there (any state of it: wire power, a door opened), and a container only while it
  holds what the change's build write left in it (journal record type 8, a contents hash of ids and
  saved components, the same after a restart; of one nobody has opened, of its loot table and seed, since vanilla rolls the
  loot at any look inside, `Fingerprints.contents`, `GmUndoGameTests.anUnopenedContainerComesBackUnrolled`); the rest are `conflicts` in the job (`BuildJob.revert`). Every revert result carries `report` (`audit/RevertReport`, E3.8): `restored`,
  `kept` (changed since, left), `missed` (unloaded, offline, a gone mod's blocks, what the journal did not record) by
  part, blocks `pending` until the pieces finish (a wait waits for the last piece). Another agent's or
  requester's change needs `undo.any`; reverting an undo (a redo) needs the owner. `changes {limit?}` lists them;
  receipts and audit lines carry the change id. A rule's records, every fire of it (its commands, each at the command;
  a script rule's own Java edits are not recorded and mark the change partial), go to one change per rule (`Guard.recorded`) (method `rule <name>`,
  its creator as agent and requester), open for up to a minute (`RuleChanges.TICKS`), then revertible
  (`GmRuleGameTests.scriptRuleWritesAreJournaled`; about 0.1 µs per fire). A GM bot acts as a player does: what it
  mines, places or moves between containers and itself opens no change and is not undoable (undo reverts only what
  the GM's own operations recorded; `GmBotGameTests.aBotsWorkIsNotJournaled`); its acts that touch others' things or
  spread (explosives, fire, emptying a bucket) ask the owner at the act (`BotActs.refusal`, `BotActs.useSpreads`), its own
  block work does not. A command's `setblock|fill … destroy` is not undoable either (`fill.destroy`,
  `fill.replace.destroy` on 26.x and `setblock.destroy` read `undoable: none`, keeping their `box` for the volume bound
  and the quota; the call's change is partial, and below the owner it asks the owner where it breaks others' blocks): its loot lies for anyone to pick up, so its box is not copied
  and an undo never puts a chest back full beside its contents (`GmJournalGameTests.aDestroyedChestIsNotUndoneAndDuplicatesNothing`;
  a block a recorded command's knock-on update breaks inside its box drops nothing, `CommandRecord.restores`, so
  putting it back duplicates nothing). Players and summons (F6): around a command on players (`PLAYERS` above) those it targets
  are copied before and after (`audit/PlayerSnapshot`), and an undo records its own
  changes the same way (`Revert.others`, so a redo gives them back). Copied are every slot vanilla's
  `/item` reaches on a player and `clear` empties (the inventory, the ender chest, the cursor and the crafting grid: what an
  undo gives back there goes into the inventory once the screen is closed), a stack that fell beside them for want of
  room as a slot of its own, by its entity, known by whom `/give` keeps it for (`PlayerSnapshot.Slot.dropped`; `GmUndoGameTests.aGiftThatFellIsTakenBack`), and `audit/PlayerState`: a list of fields (game mode, effects, attributes, tags, experience, health, food,
  place), each read as values by key, so a new one is one entry there and no command has a case of its own. What differs is
  one delta record per player, and the index lists `players`. A value goes back only while it is what the change left: a
  mode or an effect nobody changed (an effect with as much time left as it must have by the player's own clock, so a potion of their own is not taken for it; the one it replaced comes back less the time that ran, with the weaker ones it hid), a place while the player is within 16 blocks across of where they were sent and nothing was built there since, and of an amount only the
  change's own difference (`KEPT` when it cannot be taken: levels spent, a healing whose loss would kill). Amounts are one plan with the items (`PlayerSnapshot.restore`): what the change took comes back only if all it gave, to anyone, can be taken, whoever is away counting as not (`GmPlayerUndoGameTests.halfATradeIsNeverUndone`): what is held for them waits (`Outcome.waits`, their part stays unsettled), and a gift that was gone holds the rest in every later undo too (`taken` holds `gone`; `aTradeIsWholeOverTwoUndos`); a victim's own restore takes from them what they were paid. The first 16 writes of a change to one player are recorded as they happen, all after them merged and at its end, as a score's steps are (`Change.player`; a crash loses only those), and all go back as one. Someone goes back to an unloaded place, or one whose blocks the undo still writes, by a job (`PlacesBack`: leases the chunk, waits for the pieces), their mode and effects with the
  place; a change whose job fails stays revertible, and `taken` holds `<player>:state` once a state is back and `<player>:experience` once an amount is settled, so none goes back twice. The tables say `journal` for experience, tags and one's own effect,
  `partial` for moves, modes and damage (what it did meanwhile stays: they walked on, creative was used), `none` for an effect given to or taken from someone and levels taken (all of it goes back, but not what it did meanwhile), one that acts at
  once on someone (healing: it does so a tick after its command, in no change), `ride`, `trigger` and the kinds' defaults (a harmful effect's kind is raised, so it stays `none`). Below the owner what is `none` on another player, and a `partial` move, mode or hurt, asks the owner (`Effect.unrestorable`,
  `GmPlayerUndoGameTests.whatComesBackInPartStillAsks`); one's own teleport or effect does not, nor does
  a visit (`tp @s Bob`: Bob is only the destination, `Effect.visit`; a bot mounting someone's horse empty-handed likewise; any other use of someone's entity, a lead, bucket, name tag or shears, asks the owner below the owner). Entities a command spawned (`AT` above: new near its spawn place, passengers
  included; not players) get the tag `almighty.c<change>` and a record with a
  fingerprint of what they hold (`Fingerprints.held`: every `/item` slot through `Entity.getSlot`, wear left out; the owner of an `OwnableEntity`). What a player does to it is seen
  where they do it: `PlayerMixin` compares its saved data around each click on a tagged entity (`Fingerprints.touching`, vanilla and
  modded `interact` alike), and a difference puts the tag `almighty.touched` on it, saved with it. A hash of the whole
  saved data would change by living (age, health, position, brain), and which keys do is each mob's own affair. Not seen: a
  trade, another player's command, a modded taming that ends ticks later without `OwnableEntity`, and on 1.21.1 what a modded mob does in `interactAt` (a
  packet of its own there) without its items changing. A bot's click counts as a
  player's. `GmSummonGameTests` holds both sides. An entity summoned with a name for a requester is also listed in the
  change's index entry (`named`: UUID → `held`), so the effect reader can tell whose it is without
  reading the change's file (`Journal.summonedFor`); a player's click that changes it takes it off the list. The entity's tags
  prove nothing there, since a command can write, remove or fill them up; nor does a UUID the command's NBT chose, or a
  passenger's, so those are not listed. Undo
  (`Revert.others`; entities once, `entities_undone`; each player once, `restored`) discards loaded tagged
  entities nobody changed (`Fingerprints.changed`, #575; `missing`, `kept` for the rest) and
  restores players as one plan per change (`PlayerSnapshot.restore`): a slot goes back only where it still holds
  what the change left (more of the same item keeps the later count, `slotBack`), and what the change took comes
  back only if everything it gave can be taken back (half a trade never duplicates). An offline player's part stays
  pending (`incomplete`; the change is not marked undone); a player who died in the call is not recorded (drops).
  The victim's restore (F7, `audit/Affected`, `feed/Restore`): the index keeps each change's `area` (chunks per
  dimension, a box beyond 64; left out of `changes`, as are `acted` and `stood`, the same of what is no block write, by which `scope undo` finds a place: summons, type 12 records, edited block entities, and apart from them where the players it changed stood, type 13); `/gm restore` (menu `[Done to me]`) lists the last 24 h of
  changes not made for that player that touched them: their slots (index `items`), blocks in a claim they belong to
  (`Claims.claimedFor`: strangers kept out, they may build), blocks in chunks their own requests built in, entities
  tagged near them (32 blocks). `/almighty restore <change>` (their own typing or click) reverts only their part
  (`Undo.revert` with a `Journal.Part`: their delta, blocks in those chunks, entities near them or in them),
  asking and telling nobody, never marking the change undone, never their state (a member could undo an owner's `gamemode`, `aRestoreGivesNoStateBack`); items it took from them come back only with what it
  gave others (`PlayerSnapshot.restore` with a victim; those slots are `taken` and skipped by a later undo). An
  agent's `undo {change, for}` with the victim's ticket and no `undo.any` falls back to that part (`part_of`).
  Explosions, fire and spreading fluids are not undoable: undo reverts only what the GM's own operations recorded,
  and a blast, a fire's spread or a fluid's flow happens on later ticks, outside any change. The effect tables say so
  (`world.explosive` defaults to `undoable: none`; the effect reader makes any command that summons or places an
  explosive, or places fire or a fluid, `none`, `Effect.spreads`), so below the owner such a command asks the owner
  (the `undoable.none` row, principle 5); a `build` placing fire, a fluid or an explosive is refused below the owner
  until an owner decides (`gate.unrestorableRefusal`) and its change is marked partial. `clone` and `place` are
  `partial` and do not ask: a clone's own writes come back, what flows or burns out of them does not; `place template`'s come
  back, the template's entities do not; what the other `place` commands generated is not recorded at all. What the command itself wrote (the TNT or lava block) is recorded as any write; what spreads from it is not.
  A blast inside a GM call (a command damaging an end crystal) is never recorded: no operation records it (`damage` copies players, no box), so an undo cannot put a chest back full beside its drops
  (`GmJournalGameTests.aBlastInsideACallIsNotUndoneAndDuplicatesNothing`). A falling block is ordinary building: undoable, and where it lands is kept
  (a conflict, never a duplicate; `fallenSandIsKeptAndNothingDuplicated`). A GM bot that lights or places an
  explosive, sets fire or empties a full bucket meets the same row at its act (`BotActs.useSpreads`).
  Creatures (`audit/CreatureState`, record type 14): what a command matched that is no player is read before and after it by the
  fields of `PlayerState` that are of it (place, tags, effects, attributes, name, health), however many a command reaches, and undone by the
  same `Part.restore`; the entry's `undoable.entities` says how much of it that is: journal (`tag`, `effect`), partial (`tp`, `rotate`,
  `spreadplayers`, `attribute`, `damage`, `data … entity`) or none (`kill`, `enchant`, `item|loot replace entity`, `ride`: nothing is read). One that died, or is dying
  as the undo comes (`Entity.isAlive`, the same as when it is recorded), stays dead (`aDyingOneStaysDead`), and one that somebody has since (its owner, whoever leads or rides it, its name: `CreatureState.people`) stays whole
  (`GmCreatureUndoGameTests.neverOneThatDiedOrIsSomebodys`; a name does not tell who gave it, so a later change of the game master's own counts too until it is undone), one led away over 16 blocks stays where it is.
  Another dimension makes a new body of it, on which the rest goes back (`oneComesBackFromAnotherDimensionWhole`). Where it stood partly in a block before, that block is no obstacle
  (`Place.within`, `oneGoesBackIntoTheBlockItStoodIn`). One that is not found though the chunk it was left in is there is dead or has gone on into a chunk that is not loaded,
  which nobody can tell: `missed.creatures_not_found`. The change then counts as undone (`undone_by`), so no list and no "undo the last" meets it again, its entry keeps how many
  (`creatures_not_found`), and undoing it once more by its number looks for them alone (`Journal.undone`, `oneThatIsNotFoundIsLookedForAgain`). A record that cannot be read, or not whole, of a mod that is gone, counts the same; what could be read
  goes back. `scope undo` names such changes in `creatures_left_in`. The file of a change a crash cut is taken back to its last whole record at the next start
  (`JournalFiles.mend`), or what an undo writes after the cut would not be read. The fields are read without saving the creature
  (`AttributesAccess`, `LastingModifiersAccess`, `HiddenEffectAccess`) and the records written out on the disk's thread (`Journal.Change.written`): an
  effect on 1000 creatures records in 12 to 20 ms of a call of 25 to 40, on 5000 in 48 of 64 (`aHerdIsUndoneOverTicks`); past the journal's size bound the
  change is `truncated`. The undo is a job within the tick budget (`CreaturesBack`; `creatures` in its description, `left` while it runs). It waits for the
  change's blocks before it sends anybody back; a chunk that is not loaded, where a creature was left or came from, it leases through `Areas`, in the
  background (`oneGoesBackToAPlaceThatIsNotLoaded`). Once one has not come within `ChunkWait` no other is waited for: the job fails, naming how many it did not
  reach, and the change stays revertible, without what is back already (record type 15, with its records: a herd is too many for its line in the index). Those that
  wait go in the order of their chunks, and a chunk is held only while the next of them needs it. An effect's time runs only while the
  creature's chunk ticks, so its clock is read loosely (`Running.loose`). A command that changes such a target (`EffectReader`'s
  `entityChanged`, leaving out where a teleport lands, a ride's vehicle, a damage's attacker and an item or loot
  source) reads no more than that, a GM bot `none`. Below the owner a mob's kill or move still runs without
  asking (`Effect.unrestorable`: entities are not others' things nor the world); another player's pet or a named mob
  (target `others`) asks the owner whatever of it comes back (`Effect.creature`) (`GmUndoKindGameTests.movedAndRewrittenMobsGoBack`). A command call that ran one marks its change partial (`effects`, below). What the change
  summoned is still removed by its undo (its tag), and what it summoned hurts as its requester's blow (G110, G118:
  the summoner of a vex, an arrow's shooter; a mob the GM only moved or angered is not attributed).
  Global settings (E3.2, `world/Globals`): a command the effect tables name a shared setting of (time, weather, a game rule,
  difficulty, the world border), whoever runs it (a call, a rule, a script), records (type 9, `CommandRecord.settings`) the fingerprint it left and the vanilla commands that restore the value
  before it (commands, not the settings' Java APIs, which differ between 1.21.1 and 26.x). Everything else a server shares is one list, `world/SharedSettings`:
  the world's spawn, the default game mode, the tick rate and freeze, the border's damage and warnings, teams and who is in them,
  objectives and where they are shown, boss bars, command storage by its top keys. Each field reads its values by kind (`team red color`) with what sets them,
  before and after a command that begins as the field says, whatever runs it (`execute … run`, `return run`); what differs is recorded, so a new setting is
  one entry there and no command has a case of its own. `execute store` into a storage or a boss bar is read the same way. A thing that came or went stands for all its settings (an objective for its
  scores as well, up to `MAX_SCORES`); one the change made stays when somebody has set it up since, joined it, counts in it or shows it (`used`). Records keep the order things happened in:
  a thing that comes or goes first closes every step held so far (`Journal.Change.setting`), and within one command what came is recorded before what is in or on things and what went after it, so walking back
  newest first always finds a team before its members and an objective before its scores and its place on the screen (`whatCameAndWentGoesBackInOrder`); where somebody made a new one in its place, what was in the old one stays out (`SharedSettings.in`).
  What an undo could not set back is known before the command runs (`SharedSettings.keeps`: an objective of more scores removed, a storage value past `MAX_BYTES`): its effect reads `undoable: none`, so it asks first.
  So do `tick` and `defaultgamemode` by the table, though recorded and set back: hunger, mobs and crops ran on meanwhile, and whoever first joined keeps the mode (`GmDecideGameTests.whatRunsOnWhileASettingStandsAsksTheOwner`).
  Cost, read twice a command: only the things it names, team members, and the storage values its paths begin with; measured in `whatIsTooLargeToKeepAsksFirst`: about 1 ms beside 100 objectives of 500 scores, 20 ms to remove one of 2000 and 50 to 150 to undo that,
  1 ms beside a storage value of 2.7 MB and 20 to 30 ms inside it (0.4 s to undo). An undo records what it
  sets back in the same way, so it can be undone too (`GmJournalGameTests.whateverIsSharedGoesBack`). An undo runs them newest first while the setting still holds what the change left (`globals.restored`,
  `conflicts`); a single score's name or number format, a sprint or step of the ticks and the harm of the border's damage make the change's undo partial by their table entries (`effects`), as do a clock paused, sped up or named (26.x); a setting neither knows (a mod's own of a shared kind, another dimension's clock) by `unrecorded`. A command call that ran an
  effect whose table `undoable` is none or partial (not a read or chat) marks its change partial too (`effects`, G59, `ApiCommands.markUnrestorable`;
  the receipt then says "not fully undoable"; `GmJournalGameTests.anUnrestorableEffectLeavesItsChangePartial`). A rule's
  commands and a script's are recorded as a call's are (`GmRuleGameTests.aRulesSettingsAreUndone`,
  `GmJournalGameTests.aScriptsGlobalSettingIsUndone`); a function's lines record theirs one by one; the border is per dimension on 26.x (`worldborder <dim>`), its size the target it moves to
  (`GmJournalGameTests.undoRestoresGlobalSettings`, `undoRestoresAFunctionsGlobalSettings`).
  Block-entity-only edits (E3.3): a command whose box copy finds a block entity changed under the same state
  (`item replace block`, `data merge|modify block`, `loot insert`) keeps the entity's data before the change's first
  edit there (record type 10, `Change.beforeEdit`; a loot chest before its loot rolls, since the copy saves it whole), and
  what the change's last edit left in it (type 11, read right after that edit: a rule's change stays open for a minute, in
  which a hopper may empty the chest); an undo
  replaces the entity with the data before (`Journal.replaceBlockEntity`: loading merges, so a name added since would survive;
  `BuildJob`'s own restore replaces too) only while it still holds exactly what the change left, so nothing taken or put in
  since is duplicated or lost; a block the change also wrote keeps the pre-edit data in its write's record; an edit in an
  unloaded chunk leaves the change revertible (`GmJournalGameTests.blockEntityEditsAreUndone`). Not recorded: a
  script's own Java edits, a mod's container edited by a command without a box. A command records each
  position once, with the state it left when it finished (a block that rewrites itself while placed, such as redstone
  wire, reverts exactly: any state of the same block passes). The index is saved at most every 5 s
  (tick end), one line per change, each serialized again only when touched, written by its own thread (50 000 changes:
  under a millisecond of the server thread); a change still running cannot be reverted; a revert is split into
  pieces of consecutive writes within 128×128 blocks (so spread-out changes stay within the chunk budget) that run
  one after another from the last writes back (`BuildJob.after`: pieces in reverse write order, each bottom up, `RevertPlan.bottomUp`;
  over 64 such pieces, as when writes alternate between far places, pieces are 128×128-block regions instead),
  all or nothing, and the change is marked undone only when every piece finished. A block whose mod is gone is never written as air: its positions
  are skipped as conflicts named in `missing_mod` and the rest reverts (E0.10, `JournalFiles.Records.missing`); the owner's
  force (`/almighty undo since … force`) also reverts positions whose new block is gone. `/almighty undo since <30m|12.30>
  [agent|all] [force]` (level 4, `Undo.undoSince`; a change with skipped blocks is not marked undone, so it stays revertible) reverts every change of that agent, its own `undo` calls included (G82; an undo whose target is in the window cancels out with it and both are left; all: every agent's,
  not the owner's own) since then, first closing the open minute-changes of rules (G4; a change still being
  written, as a running job, is named in the summary as `open`), newest first, each after the one before finished, with one summary line (conflicts,
  missing_mod, failed) (`GmJournalGameTests.undoSinceRevertsOnlyThatAgentNewestFirst`, `aMissingModsBlockIsSkippedTheRestReverts`).

- Rolling back what a logging mod recorded (#744, `audit/HistoryUndo`, `HistoryItems`; reading it:
  [bots-compat-voice](bots-compat-voice.md)): `undo {history}`, for `undo.any`. Not the logger's own rollback command: it
  overwrites what was built since, has no tick budget, and its undo is not ours. The logger marks the rows as rolled back
  and hands them over (`WorldHistory.Source.take`); blocks go back through `BuildJob.revert` (pieces: `RevertPieces`, as
  in an undo), then one `HistoryItems` job moves the container items with the logger's own code, both halves of a double
  chest recorded, each piece with its own lease (`LeasedRows`) and every row only where `getChunkNow` finds its chunks.
  A logger writes from a queue, and a mod that logs a collapse fills it with hundreds of thousands of rows at once:
  `WorldHistory.Source.unwritten` says whether rows of the query are still in it, and the rollback waits for them (30 s, then
  409), since a part of a place's rows leaves it as the rest made it and reads as changed since.
  Everything the jobs need is worked out off the server thread first. `HistoryPlan` joins the rows of a position into one
  step, from what its last row left to what stood before its first: taken back one by one, a chest placed, filled and
  broken in between came back full. Item rows apply only to the container that stands there afterwards; a gap (somebody
  outside the rows changed the block) ends the join, and older rows are left. Below the owner fire, fluids, explosives and
  `#almighty:never_build` are left out and waterlogged blocks come back dry; what stood before a fire does come back.
  A rollback and its undo are `BuildJob.strict`: a container is written only while it holds exactly the recorded contents,
  so one that was emptied or taken away is a conflict too.
  The marks are in the logger's database and the change in the journal, so either can outlive the other. The index entry
  holds the query (`history`, on disk before the rows are marked) with `state`: `taking`, `taken`, `done`; an entry cut
  off before `done` gets `half_done` (at load, or when a job failed or was cancelled) with "undo change N". A rollback
  that wrote nothing gives its rows back and leaves the list; a mark that comes after the call gave up (30 s) is given
  back too; nothing starts while a level's `noSave` is set, since the logger then waits without end. Undoing it
  (`Undo.revert`, then `HistoryUndo.reverted`) marks the change undone only once the log has its rows again. Giving rows
  back unmarks by query, so the queries of our other standing rollbacks that overlap are taken again and their rows
  dropped: without that, A, B, undo B and a new rollback doubled A's items. The price, on the safe side: rows of A inside
  a later standing B stay marked when only A is undone, until B is undone too. Marking work runs one at a time.
  A place the undo leaves because someone changed it since keeps its rows marked for the same reason (`kept` in the undone
  entry, at most 1000 places, else all rows: `kept_all`; with a double chest's other half, which the row may name). What
  the rollback only filled goes back in a leased job (`HistoryEdits`), since a rollback reaches places where nobody is.
  The containers put back are in the entry (`restored`, state `giving`) before the logger is asked, so an undo that did
  not reach everything, or whose marks failed, can be asked for again without taking its own work for a player's. A change
  the journal holds only in part, or undone while there is no logger, keeps all rows marked. The undo of the undo marks
  them again, except where it put nothing back: those places are in its entry (`left`), and it does not mark their rows
  (over 1000 places: all are marked, and none is in `left`; asked for again after the logger failed: what the first try
  marked there is given back), nor does another rollback's undo when it takes this one's rows again (`WorldHistory.Query.without`): marked and given back,
  they would count as rolled back for as long as the logger writes. A further standing rollback that holds them marks them
  by its own query. Neither runs inside a script, whose own edits share the change. A rollback
  has the method `undo` but is no undo (`Journal.isUndo`): its requester takes it back like any change. `beside`
  names the standing overlapping rollbacks, should the journal drop those first (no test: it takes a full journal). Rows
  already rolled back that no change of ours explains came from the logger's own command: refused, since our undo would
  make them stand again.
  (`GmHistoryUndoGameTests`, `HistoryJournalTest`, `GmLedgerGameTests`.)

- Consistency under parallel workers (`world/Consistency` with `Holds` for blocks, `world/GlobalChanges` with `GlobalLane` for shared settings): block work for
  one request holds its box while its journal change is open and `consistency.hold_seconds` (60) after it ends;
  `build` (plan bounds; claimed before the block quota is charged) and a `command`'s or `function`'s
  commands whose kind holds (E8.6, ADR-12: the effect tables' `holds`, vanilla's `blocks` and `world.explosive`, so a
  mod's or datapack's command joins by its own table; `CommandZones.shape`, the same Brigadier walk as the zone check:
  what it writes, else the hull of the coordinates it names, widened by the entry's `reach`; summons and moves hold
  nothing, entity holds deferred; boxes known only without a moving `execute`), held
  one hold per box (never their hull; at most 256 per change) and never dropped while their change is open, meeting
  another owner's hold (G13: below the owner, a script's or rule's command whose parsed box meets one does not run,
  `CommandRunner.run` (`Consistency.heldAgainst`), decided before it writes; a script call's result says `busy` with its change; a GM bot's
  break or placement there is refused at the world event, `Consistency.heldAgainst`; a script's own Java writes are
  neither recorded nor held; `GmConsistencyGameTests.scriptsAndBotsMeetHoldsToo`) are refused 409 `busy` with `holder` (player, agent, mind, what, where, change, `running`/`free_in_seconds`; never the agent's
  summary, V23) and write nothing. Owner (`Holds.owner`) = the mind (`Caller.principal`; a change's or a bot
  program's from its scope's root) whomever it serves, so one mind never waits for itself and two minds of one person
  do not overwrite each other (`GmConsistencyGameTests.holdsAreTheMindsNotThePersons`); an agent's own call: the
  requester, else the agent unasked. The same owner never blocks itself. The global lane below stays between people;
  in-process calls neither wait nor hold; `override: true` passes for the owner's work only (else 403). Undeclared
  writes (scripts, moving `execute`, macro lines) are held from the change's written bounds once it ends
  (`Journal.onEnd`) unless 128 blocks wide or more (writes far apart); a change that wrote nothing holds nothing; holds are
  off in GameTests but where a test turns them on (`SharedState`: tests share one agent and nearby places). Global settings (E8.6: a command of a kind the effect tables put in the `lane`,
  vanilla's `world.shared` and `world.rules` but scores, teams, storage, forceloads and waypoints, that names a value
  beyond the setting's own nodes: time set/add, weather, gamerule <rule> with a value (an entry's `"lane": 2`),
  difficulty with a value, worldborder but get, tick, the world spawn, the default game mode, and a mod's or
  datapack's command its table classifies so; parsed, the command `execute … run` runs; an `execute` whose
  condition ran no branch, `ran: false`, changed nothing) run one at a time on the server thread and are numbered in
  the lane as each line runs (`GlobalChanges.run`: a later line refused at run time loses none); each result gets `global {kind, lane, state}` at once, with
  `overrides` when it changed what another owner set within `consistency.global_window_seconds` (60); the mind whose change was
  overridden gets a note with the state and `then` at the end of the tick (`GlobalChanges.tick`, `GlobalLane.toNote`: one for all a
  tick changed, and of one setting once in the window; the mind that overrode its own change for another player read it in its answer; an agent without a mind reads the event); a feed event `global` names what it `overrides`; the earlier
  requester's receipt is followed by "After your request, Bob's request ran /time set midnight 0.1 s later: that is
  what holds now" (`almighty.global.overridden`), at once if the request was already answered: whether or not it
  makes a receipt (`GlobalLane.answered`, by ticket: its receipt, the agent's closing reply, a call returning with no
  receipt waiting, or a request dropped without one; `timeOnlyRequestHearsWhatHoldsWithoutAReceipt`). The same value again or the same
  owner's newer change is no override. Rules and `policy.toml` are not in the lane: rules are per name and bound to
  their creator, and policy edits already compare-and-swap (409). The recent changes view is not a second mechanism:
  workers read what the GM did from `changes` (their player's own with `changes {mine: true}`) and what the game
  masters kept in files. Load test: `analyze.py` reports 409 `busy` per request type
  (`busy_by_type`). Tests: `HoldsTest`, `GlobalLaneTest`, `EffectTableTest.shippedConflicts|conflictsAreData`, GameTest
  `GmConsistencyGameTests` (`dataKindsJoinTheLaneAndHold`).
