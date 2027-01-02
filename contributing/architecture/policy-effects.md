# Content limits, effects and the deny list

What a call does: content limits, effects read from vanilla's parse and decided by layers, and the built-in deny list.

- Content limits (step 7, `policy/ContentLimits`): below owner (the call's effective role), `build` takes block
  states only (any NBT → 403) and never a block in `#almighty:never_build` (command, structure, jigsaw blocks,
  spawners, barrier, light, bedrock, portals, end portal frame, reinforced deepslate); items for the
  requester are `command give @s` with their ticket (E2.16: the `give` method and its node `give.self` are deleted),
  never one in `#almighty:never_give` nor a spawn egg (any `SpawnEggItem`), within 128 items per player per hour
  (`policy/rights/Usage`); `undo` of a build
  made for someone else (agent or requester) needs `undo.any`, and undoing an undo (a redo, which replays block
  data) needs the owner; creative/spectator/unmarked/skinned bots and a mod's `payload` need `bots.admin` (step 5); a bot that looks like a
  player (unmarked, or a known player's name or skin) also needs `bots.disguise` (E10.2, principle 7: owner by default,
  checked in `BotLogin.check` on the server thread; `GmBotGameTests.disguiseIsARowSeenAtJoin`); a blank `[bots] marker` is the default `[bot]`, never an unlabelled server, G60, `BotLabels.marker`; a marker must be readable and never the server's (G96, `BotLabels.visible`, a string setting's own validator, checked where `settings.toml` is written and when read); a marked bot
  wears it over its head as the prefix of the scoreboard team `almighty_bots`, G76, put back once a second if a command empties the prefix or leaves the bot in no team, G90; a bot in another team stays there). A lifted default that
  concerns players (the disguise, `speak.clicks` and `undoable.none` rows lifted below the owner, whatever their source;
  `observe.players`/`undo.any` below the mod's default and a permission plugin's lifts to players online, G55;
  an `others.*` grant that is not a shipped profile's own: the owner's copy's rows say `profile <name> (owner's copy)`,
  G35; minigames' lifted `owner_decides_unrestorable` is a grant row of `undoable.none`, read by nothing that decides) is told to each
  joining player, not bots, and to players online when it is lifted, each row once a session (G130: `LiftedNotices`,
  `RightsView.toldAtJoin`; `/almighty whoami` lists it with its
  source). Profiles' unused `reach`, `floor` and `notify_victim` are deleted.
  Datapacks may add to the tags. `BuildPlan` keeps a refusal's status (403) and details instead of turning it into 400.
  Liftable defaults (E2.6): every refusal names a content kind (`content_kind`: `blocks.data`, `blocks.never_build`,
  `items.custom`, `items.never_give`, `items.spawn_egg`, `summon.never_summon`, `world.place`, `loot.table`,
  `entities.items`, `execute.passengers`, `content.unchecked`, `speak.clicks` (E2.10), `others.claims` (G30), `packs.server_text` (G92: a resource pack whose language files define `almighty.*` keys, `Packs.definesServerText`); `RightsTable.CONTENT`). No row grants one by default,
  so below the owner they are refused as described here; a row that names one (a profile role's `kinds`, the owner's
  copy) lifts it for that role and up, and a profile's `*` never does. The checks classify and the rights table decides
  (one decision path): `ContentLimits.collect` runs a check to the end and returns every kind it found with its line
  (block data is read as NBT, so what it holds keeps its own kinds and is charged per placed block). A command's
  effect carries them (`Effect.content`) and `Decide`'s first layer refuses the first one the allowance does not hold
  (`Effects.allowance` reads the rows of the kinds the call has, content kinds too); paths without an effect list (`build`, a call's quota
  read) refuse with `Collected.within(Gate.contentLifted(rights))`; a pack's classification takes every kind found. Cost: below the owner a check walks each command to its end (bounded by the call's commands and
  `MAX_FORKS`), and an allowance asks the table only for the kinds the call has. A redo passes where `blocks.data` and
  `blocks.never_build` are both lifted. The `never_*` tags stay the classifier's data (`GmLimitsGameTests.ownerRowLiftsCustomItemsForBuilders`).
  On every path (feedback F2): commands, function lines (macros filled) and rules' commands below owner are parsed by
  vanilla's dispatcher with their own source (raised to level 4 for the parse only) and every argument is read by
  type (`CommandContent`): `BlockInput` (never_build, block data), `ItemInput` (never_give, spawn eggs, and
  only survival components, `PLAIN_COMPONENTS`: enchantments up to their maximum level, names, fireworks …; bundle,
  container and crossbow contents checked as items), summon types in `#almighty:never_summon` (wither, ender dragon,
  command-block and spawner minecarts), NBT values (passenger and item ids, item components, block-entity and spawner
  data, never-built block states; passengers count as summons, item counts as items); `data merge|modify block`,
  `execute store … block`, an entity's item data (`Item`, `Items`, `Offers` …; only vanilla's reads pass: `data get`, `execute if|unless data`, a `from` source, `CommandContent.readsPath`), `place`, `clone` of a source holding a
  block entity or never-built block, `loot` from any source, `item` with a computed slot source (26.3: it may name another player's slots; `content.unchecked`), an inline value that rolls over `MAX_ROLLS` times (#888: `binomial`, `set_random_dyes`; a pack's JSON files are counted the same, #890), an `exploration_map` (`PackKinds.searches`: its search holds the tick) and `item … from` (G103: a roll or a copy is no item
  argument to check; G127: a named item modifier too), and `execute on passengers` need the owner; an inline `item modify` function is read as a pack's
  loot is (G104, `PackKinds.lootKinds`). `CommandWalk`
  walks the parse with each `execute` fork's own source (`as|at <selector>` resolved per step, at most 65 536 forks),
  shared with the effect reader: a line is parsed once for every check (`CommandWalk.parse`, at level 4) and walked
  once by both (`EffectReader.read`).
  Quotas (`build_blocks`, `give_items`, `summons` = 300) are charged by `Charges.charge` whatever the path (`build`,
  `setblock`/`fill`/`clone`, `give`/`item replace`, `summon`), times the entities an `execute as|at` runs it for,
  all or nothing (`Usage.charge`; whether a call fits is the row's, `RightsTable.HowMuch.fits`), once the call is decided to run (`EffectDecisions.decide`:
  a command above its level refuses the call; `GmDecideGameTests.memberQuotasChargedByEffect`).

- Effects (feedback F4, `policy/effect/`; deciding since F5 on a world with a profile): every command call is read into `Effect`s from
  vanilla's parse (`EffectReader` over `CommandWalk`, with the source it runs with): the literal path of the command
  that runs (aliases resolved: tp → teleport), its kind from the data tables `data/<ns>/almighty/effects/*.json`
  (`EffectTable`: longest prefix, kinds by target self|others|entities|none, later files and datapacks override; `"consent": false` marks an entry no person's grant reaches, [policy-gate](policy-gate.md#consent-grants);
  vanilla's in `data/minecraft/almighty/effects/vanilla.json`; none → `mods`), whom it targets (selectors and game
  profiles resolved per fork: the requester and their pets or vehicle, another player and theirs, a named mob counts
  as someone's (an entity like an unnamed one when a change made for the requester summoned it with a name and nobody
  changed it since, [journal](journal.md); never `self`, whose kinds claims do not guard;
  `GmSummonGameTests.aNamedSummonIsItsRequesters`, `aNamedSummonMeetsClaims`), else entities; bots are entities), its arguments in plain words for questions, receipts
  (`Effect.args`, `policy/Facts`; never a decision; the effects each call was
  decided on are described by its change, `DecidedCalls`: bounded facts, not the effects), places, quota amounts, explosives (`#almighty:explosive` summoned: TNT, crystals, fireballs, wither skulls, lightning (G86); G65: a block in the block tag
  `#almighty:explosive` placed by setblock or fill, and an entity's NBT that explodes: explosive `Passengers`, `ignited`,
  `ExplosionRadius`/`ExplosionPower` as the size, `Hazards.explosiveNbt`), a
  move of another player to a deadly place (G74, G94: below the floor, into lava, fire or a wall, a fall of 20 blocks;
  the teleport's destination only, read through `getChunkNow`) as `others.harm`, the places of the non-player
  entities it targets (`targetPlaces`, G95: the claims they stand in, per dimension), what an `execute store result|success` writes
  into as the command that writes there (G102, G106: `data modify entity` on that entity, `scoreboard players set`, `data
  modify storage`, `bossbar set`; only the store's own first argument, `EffectReader.storeInto`), a function an `execute
  if|unless function` runs as `function` (G107), whose scores a command names (#576: the online players and entities among its
  score holders, in `others`; the kind stays `world.rules`, which no role holds without `others.take` while members of
  creative-friends hold `others.take` alone), another player an `execute as` makes run a command as acted on (G109,
  G113: an entry's `as_others` kind; `say`, `me`, `teammsg`, `msg` as another player `others.prank`, `trigger` `others.take`), every fork's destination and an entity destination's place for a
  fall (G105), making someone an operator as
  `server.op` (G100: in no template, as `server.restart`), a world border set, grown less or moved so another player
  stands outside it as `others.harm` (G110), lava, fire or a solid block written where another player's feet or head
  are as `others.harm` (G114; clone and build too, G117; an absolute destination in an unloaded chunk is not known safe, G116), lowering another player's experience as
  `others.take` (G77), a reading another player's data (`data get entity`, and G122 an `execute if|unless entity|items entity|data entity` condition on them; a `data get block` of a container in someone's claim meets the claim) as `others.observe` (G78: admins in every template, as `observe.players`),
  a harmful effect on another player as `others.prank` (≤ 30 s, not in the mob-effect tag `#almighty:harm` (instant
  damage), not one in `#almighty:harm_above_one` (wither, poison) above I, not one in `#almighty:lifts` (levitation)
  lifting to a deadly fall) or `others.harm`; a summoned living type counts toward the live-mob limits unless it is in
  `#almighty:not_a_mob` (armor stands), the content limit that refuses it (an entry's `caps`, G101: an argument's maximum over the forks,
  below the owner; `particle` `count` 10 000, its kind by who sees it), `box` (the two coordinate arguments of the box it
  writes: the tick's volume bound and the blocks quota), and `undoable` (E3.8, ADR-2: `journal|partial|none`, what an
  undo of its change brings back; a kind's default in the tables' top-level `undoable`, an entry's own value or values
  by target win; an unnamed kind is none; shown in `/almighty check` and each command's result line;
  `world.explosive` is none; what of a player comes back whole is journal (items, experience, a given effect), in part partial (a move, a mode, damage: `audit/PlayerState`, [journal](journal.md)); of any other creature a tag or an effect is journal, a move, an attribute, a hurt or its data partial, what it holds and its death none (`audit/CreatureState`); an effect taken from someone or one that acts at once
  on them none, and `self.move`, `self.state`, `self.creative`,
  `others.move` and `others.prank` default to none: below the owner, what is none or partial on another player asks the owner, one's own
  does not, nor does a visit, where the other player is only named as where it lands, what it faces or rides
  (`Effect.visit`: `EffectReader`'s `othersChanged` leaves out `NOT_CHANGED` arguments;
  `GmPlayerUndoGameTests.whatComesBackInPartStillAsks`); and any command that summons or places an explosive, or places fire, a fluid (a source or
  a waterlogged block), is none whatever its entry says, `Hazards.spreads` (a falling block is ordinary building:
  undoable, where it lands is kept; but one whose `BlockState` NBT, or a passenger's, carries fire, a fluid or TNT lands
  as that block, #562, `Hazards.carriedBlocks`, also when `data modify entity … BlockState[.Name] set value` writes
  it; a `clone` whose source box holds one copies it, #574: `CommandContent.cloneSource` reads every fork's own source
  box in its own dimension (`clone from`) in the same pass that looks for block entities and never-built blocks, honours
  `filtered`, and hands what it found to the reader as `Amounts.copies`; loaded chunks only, as vanilla's clone refuses
  an unloaded source; cost: one block-state read per source position, a box past `CommandVolume.MAX_PER_CALL` is not
  read and counts as spreading (the call is refused for its size anyway);
  `GmDecideGameTests.spreadingCopiesAskTheOwner`): what explodes, spreads or flows on later ticks is no write of the GM's own operation; such an effect, `Effect.spreads`, lands
  on the world whoever runs it, so below the owner it asks the owner, `GmDecideGameTests.whatUndoCannotRestoreAsksTheOwner`). An entry's `reach` (blocks, at most
  512, none when absent) widens the box its command holds for its request (`CommandZones`, `world/Holds`). `clone` and
  `place` are `partial` in vanilla's table: their own writes come back; what flows or burns out of what `place`
  generated does not, and it does not ask (a clone of fire, a fluid or TNT is read as spreading above).
  Every kind marked journal somewhere has a GameTest that performs and reverts it, marked `@UndoCase`
  (`GmUndoKindGameTests.everyJournalKindHasATest` reads each marked command and fails on a kind without one;
  `EffectTableTest.shippedUndoable`). `Decide` is the pure decision by layers (content limits →
  allowance by kind in the profile → command level: the role's `max_level`, never below the player's own op level,
  under the ceiling; `mods` only at the player's own level, which takes the whole call with it; a refusal of a `command` call of
  several commands names the refused ones, and the mod command that lowered the call with the way out, a call of its own
  (`Effects.levelsNeeded`; 06.12 B4, `DecideTest.aBatchRefusalNamesTheRefusedCommands`) → owner limits → undo cannot restore (principle 5, E3.9,
  ADR-2: below the owner, an effect whose `undoable` is `none` and that lands on another player or the world (a move, a mode or a hurt of another player if `partial` too; an effect on another and levels taken from them are `none`), a world kind
  with no entity target, `Effect.unrestorable`, asks an owner first: the rights table's row `undoable.none`, compiled
  from the profile's `owner_decides_unrestorable`, which minigames and single-player lift; never the owner's own request;
  a cow killed or `time set` runs at once; chat kinds never, G57: a message, title or sound to another player or everyone runs within the speaker's rights) → run). The ask goes to the first owner online, whose yes runs that very call
  (`EffectDecisions.askOwner`); with none online it is a 403 naming them in `who_can_allow` with `not_online`, a player's
  request kept in the owners' inbox (an ask only an owner decides) and the player told, their request closed
  (`OwnerAsks.ownerDecidesOffline`; `GmDecideGameTests.whatUndoCannotRestoreAsksTheOwner`, `CheckCommandTest`). The owner's own tables `config/almighty/effects/*.json` load after the data ones and win (read again when a
  file changes). Every world decides by effect from its profile (ADR-4); a world without one gets setup's suggestion
  at start (`WorldSetup.fresh`), and an unreadable or unknown profile is the built-in `locked` one (only the owner
  acts). A command above the decided level is refused before it runs (403 with `needs_level`). The `legacy` template, policy.toml's `version`, `[compat]`, the migration offer and the v1 replay
  gate are deleted (PURGE-345: the mod is in alpha, no compatibility paths). One path (E1.6): an agent's `command`/`function` call is
  always decided by effect (the `BY_EFFECT` marker, `Gate.byEffect`, `askAdmin` and the shadow log are deleted; an
  in-process call runs at level 4). `[safety] ask_admin`, keyed by effect kinds or methods, is the one admin-ask outcome: a call it lists that `Decide` refuses at the allowance or level layer waits
  for an admin (`OwnerAsks.askAdmins`, 202; `GmDecideGameTests.askAdminByKindOnAProfile`), other methods by their node in
  the gate; `/almighty check` shows the decision in the world's own profile and whether `confirm_first` or `ask_admin`
  lists it. No requester is asked anything but what the owner listed in `[safety] confirm_first` (the default
  questions are deleted, E1.5); a `command` call is decided by `EffectDecisions.decide` in the server task that then
  runs it (selectors resolved once), as the requester's own source at `Decision.level` (a chat button's own tp too:
  the clicker's request, kind `self.move`, E0.7); a `function` runs line by line (at most `CommandRunner.MAX_LINES`; `FunctionRun`), and a `return` that is reached ends it
  (`CommandTree.line`, `GmDecideGameTests.aReachedReturnEndsAFunction`); the owner's is parsed, checked and decided as a whole first
  and runs whole in its call's tick, but for the lines after a structure, which wait for it and are decided at their turn. Below the owner, past the GM's share of
  the call's tick the rest goes on as a job, in order, `GmDecideGameTests.aLongFunctionGoesOnOverTicks`; it ends when
  its caller loses the right to commands, and is never held or adopted; each line is
  decided at its turn: a refused first line refuses the call, a later one stops the rest and the call answers with
  what ran (`ok: false`, `stopped` with `ran_lines`); what undo cannot restore asks an owner once (only the owner's yes to
  that call passes), never after other lines of a function (409). Refusals are 403
  `policy` with `layer`, `kinds` and F10's `missing` (the kinds in plain words, `Effect.words`), `who_can_allow` and
  `plain` (every 403 `policy` does, G18: one raised without them, a zone, a content limit, a claim or a node, gets the
  owners and a plain line filled in at `Dispatch`, `OwnerAsks.explain`, `DispatchTest.everyPolicyRefusalSaysWhoCanAllowIt`).
  Methods other than command and function keep their nodes. `/almighty check <player> <command>` shows the
  effect, today's answer and every layer. Tests: `EffectTableTest`, `CheckCommandTest`, `DecideTest`,
  GameTest `GmEffectsGameTests`, `GmDecideGameTests`.

- `policy/DenyList`: built-in deny list, refused for every agent and harness. Commands are read on vanilla's parse
  (`CommandWalk.parts`, nothing resolved): the command that finally runs after `execute … run` and `return run`,
  aliases named by their target, its numbers and coordinates as parsed; a text vanilla does not parse as a whole
  command never runs and is not refused (`minecraft:save-off`; but any spelling of the bare word `stop`, `STOP` too, is
  refused rather than left to fail, E6.1), and words that only mention a command (`say
  stop the server`) pass. Lines are read as vanilla reads them: one leading `/` dropped, and trimmed as a function
  line is (control characters too). Refused by their literals (`DenyList.DENIED`): `stop` (but as its own line
  of a command call, a script's `gm.command` or a rule's command, which `CommandRunner` hands to the restart wrapper,
  E6.1 and the hard-limits proposal), `forceload add` (but a plain line of a command call, which `world/ForcedChunks` runs
  the safe way: the box leased through `Areas`, forced in one step once full, recorded per chunk as a journal global
  `forceload <dim> <x> <z>` that undo unforces while still forced, each chunk joined to the call's scope, a stop
  unforcing it; `GmUndoKindGameTests.forceloadLoadsFirstAndUndoRemovesOnlyItsOwn`, `GmScopeGameTests.stopUnforcesTheScopesChunks`), `gm` (a GM bot's own `/gm` chat is allowed), `almighty
  …` (agents and policy are the owner's; a bot's `almighty act <id>`, a press on a button sent to it, is allowed), `reload` and `datapack enable|disable` (E6.2, but a plain line of a command
  call, which `act/Reloads` runs off the tick), `locate biome|structure` (but a line of a command call without `execute
  store`, which `act/Searches` runs off the tick); numbers saved in the world that would stop it at every start
  (G98: the game rules in `DenyList.RULE_CAPS` keyed by the folded name, so 1.21.1's `randomTickSpeed` and 26.x's
  `minecraft:random_tick_speed` are one entry: random ticks > 4096, about one per block per tick,
  `GmSafetyGameTests.randomTickSpeedAtTheCap`; chain length and forks > 1 048 576); an argument or a build's
  block with a string over `PlainText.MAX_UTF` (`ContentLimits.sendable`, #806: the game can neither save nor send it) or a name or id over `PlainText.MAX_NAME` (not sent). `save-off`, `save-all flush` and
  `tick rate` are rows of the rights table (`server.admin`, `world.rules`), not bans: no failure of the server stands
  behind them (#724); far commands
  (their coordinates where `execute positioned` moved them), builds, areas and bot spawns in a region a compat module declares unsafe (`world/UnsafeRegions`, set
  at start from `Compat.unsafeRegions`: Sable's plots, |x| or |z| ≥ 20 000 000, `compat/sable/SablePlots`, only while
  Sable is installed; E2.9), bot chat commands; script accident guard (tickets, `getChunk`, threads and deferred tasks,
  bus listeners, sleeping, file IO (Java's file classes, Groovy's Path and File shortcuts, `getWorldPath`; refused for the
  owner's approved scripts too, and in-memory uses of `NbtIo` with it), JVM exit, processes), read from the Groovy parse (`script/ScriptGuard`, a compilation
  customizer at conversion, so a comment or string naming a call is not refused; E2.9). Below the crash cap, `tick
  rate` is decided by effect as any command (kind `world.rules`). Checked in `Dispatch` (403 `denied`; scripts,
  builds and spawns on the bridge thread, `DenyList.commands` for command, function and bot.act lines on the server
  thread before anyone is asked), again for every GM command at run time (`CommandRunner.run`: scripts and rules),
  for every line of a function vanilla runs whole (`CommandRunner.function`) and in `Scripts.compile` (rules loaded
  from a file).
  An accident guard, not security.

- The kinds (`policy/effect/Kinds`): one source for the vocabulary (`Profiles.KINDS`, `EffectTable.KINDS`), each
  kind's refusal words (`Effect.words`) and setup words (`Setup`), and its traits: `READS` (the journal records
  nothing: `EffectTable.readLike`), `PLAYERS` (the journal diffs what it keeps of the targets), `NEVER_GRANTED` (`Roles`: no click
  gives it). Java, not the tables: the vocabulary is closed (a table naming another kind is an error) and the traits
  name the mod's mechanisms and a safety floor no datapack may lower. What a table may tune per kind is data: its undo
  default, `lane`, `holds`, and `claims` (G95: the kinds whose commands' entity targets and places claims guard,
  `EffectTable.claimed`; vanilla's: spawn, explosives, taking, harm, pranks; like `undoable`, `lane` and `holds` it needs the shipped table: with none loaded claims guard blocks only). A bot's use of an item is read from item
  tags (`BotActs.useKind`): `#almighty:lighters` (flint and steel, fire charge; listed, not `#minecraft:creeper_igniters`, which is for creepers), `#almighty:explosive`,
  `#almighty:changes_blocks`; buckets by class (every fluid's bucket). Kept in Java, each with its reason beside it:
  the deny list's literals, rule caps and far commands (a guard for every caller that no data may lift), the forgery
  guard's `say`/`me` (how vanilla prints a source's name), `ContentLimits`' literal checks and `EffectReader`'s reads of
  teleport, world border, clone, fill and experience arguments (parse rules over vanilla's own arguments). Tests:
  `KindsTest`, `EffectTableTest.claimsAreData`, `GmEffectsGameTests.harmfulEffectsAreReadFromTags`.
