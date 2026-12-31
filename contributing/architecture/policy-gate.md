# Permission gate and rights table

Who may do what: the gate, origins and confirmations, presets, zones, roles, quotas, claims, the owner's answer, grants, the rights table and consent grants.

- Who does what: `Gate` says whether a call may do what it asks; `Authority` on whose authority it runs (tickets, a mind's
  work, an admin's yes) and so its `Gate.Rights`; `Charges` how much it may take and the 429 over that; `OwnerAsks` who can
  allow what was refused. All of them read one table (`rights/RightsTable`), whose answer for one kind is `holds`.

- `policy/` gate (step 5): `config/almighty/policy.toml` (`Policy`, `Policies`: written with comments on first start,
  `/almighty reload`, a bad file keeps the last good policy with the exact error; at startup, with no last good one,
  `Policy.lockdown()`: public, no owners): `preset` (private | friends |
  public), `owners` (UUIDs), `identity`, `[agents.<name>]` `ceiling`/`floor`. `Node`: capabilities `almighty.<id>`
  registered with the NeoForge permission API (`Nodes`; LuckPerms decides when installed; all a non-default
  handler says of an offline player (`PluginValues`: nodes, kinds, `role`, `max_level`, quotas) is read as they leave
  (`Nodes.left`), asked again in the background and cached 30 s (`policy/OfflineAnswers`; a policy or role change makes it stale,
  a known "no" holds until the new answer, unknown → ladder without their op level), never waited for on any thread; default resolver = role
  ladder `Role`: policy owners (verified) → owner, op level ≥ 3 → admin, 2 → builder, verified → member on friends
  and guest otherwise, unverified → guest whatever a plugin says). `Gate` (the last of the `Dispatch` checks,
  `CallChecks`: call rate, deny list, pause, a stopped scope's fence, gate): every method maps to a node (`Methods`, one row per method with its pool and kind, parameters refine it: `see` a player, `rule.add` with
  script, creative bots, a mod's payloads, `file` writes); none → refused. Rights: no `for` → the agent's trust floor
  (private: = ceiling; friends: member; public: guest; or `floor`; the owner's kinds `world.rules`, `server.admin`,
  `code` never run unasked at a floor the preset gave, `EffectDecisions.ownersLine` for command calls and
  `ownersLineOfRule` for rules at the owner's level; code: `script` runs below the owner and `rule.add` refuses a
  script, `EffectDecisions.unaskedOwner`; asked means the ticket and every `with` carry a ticket, `asked`; the floor
  checked is the subject's, `floorSet(r.agent())`; hard-limits proposal; an explicit `floor = "owner"` keeps them,
  `GmDecideGameTests.theOwnersKindsActOnlyOnAPersonsRequest`); `for: <ticket>` → that player's rights, capped
  by the ceiling (a ticket only narrows); a mind's call → the person who asked for it, never above the
  mind's owner (`Authority.asking`, `Authority.bounded`, `RightsTable.Subject.also`; P1,
  [minds.md](minds.md#rights)); ending its own work and a look at its own player are not bound by them (`Gate.mindsOwn`,
  `requireEnds`, there too). `say` needs `speak.all` unless it is a chat/actionbar reply to the ticket's
  player alone; `entities` needs `observe.players` for the player type, for saved `data` (it names players in many places) and to choose by `vehicle`, `passengers`, `owner` or `team` (hidden, they would read as "none"), and leaves other players out of any other list without it (`GmGateGameTests.entitiesKeepWhatIsPrivate`); `undo`/`cancel` of another
  agent's job need `undo.any` (`Gate.require`); `Gate.requireOwn` is the one
  check of "made for someone else" for `cancel`, `undo`, `bot.remove` and a scope's stop, pause, resume and budget ([scopes.md](scopes.md)): the same agent and the same requester or mind (#577);
  driving another agent's bot needs `bots.admin` (`Bots.drivable`), and one agent's requesters share the driving of its bots,
  releasing another agent's prepared area `undo.any`, and a build's or bot's lease is never released by `area.release`.
  Below owner, `say` components keep only `open_url`, `copy_to_clipboard`
  and `change_page` clicks (JSON-level, translation arguments included; `show_dialog`, `custom` go too) unless a row lifts
  `speak.clicks` for the speaker (G36: markup's run and suggest clicks too; `GmLimitsGameTests.sayKeepsClicksWhereSpeakClicksIsLifted`), and may not contain `[Almighty]` nor a game master's name as a speaker (`Forgery.text`, the one check for shown text: say, a rule's say, a pack prompt, a bot's lines). Parameters are read
  null-safe (null = absent, as `Args`) and a malformed one is 400. The gate never reads server lists off the server
  thread: bot names (`Bots.isBotName`), ops (the whole list, #693) and online players (`Nodes.refresh`, once a second) are snapshots.
  `Identity`: with `online-mode=false` `mojang` verifies nobody (use `proxy` behind Velocity), and `auto` everyone a login
  mod lets in, nobody without one. `Logins` is the seam for login mods (`compat/mixauth`): whether one is at work, whether a
  player has logged in, vouching for a bot. `verified` is about the UUID alone; that somebody who only typed the name does
  nothing with it is `Logins`' part ([feed-and-chat](feed-and-chat.md)).
  Refusal 403 `policy` with `node` and `allowed`; `status` gives `rights` (with `for`: that request's) and `connection` (plan 9.1, `policy/ConnectionCheck`: preset,
  owners, identity, online mode, permission handler, claim mods, Bedrock, TLS, and `problems`, each with its plain fix). `command`/`function` need owner until step 6 runs them as the requester.
  In-process calls (`Caller.INTERNAL`: GameTest, the server) are not gated. Preset `private` with `gm` at ceiling
  owner is today's behaviour; unlisted agents default to ceiling admin. `/almighty whoami` (anyone) shows UUID,
  verification and role, and what concerns the player in the rights table (E10.1, principle 7; `RightsView.concerning`,
  `Gate.concerning`): every grant of a kind others may use on them (`others.*`; `observe.players` and `undo.any` lowered
  below the mod's default, G55), what a permission plugin gives the players online that concerns others (`Nodes.pluginLifts`:
  an explicit `almighty.kind.others.*` or a protecting node of `RightsView.PROTECTING`, `bots.disguise` included (G83), read per player online, never compiled), every click grant lifted for them, each
  with who it is for and its `source`, and the claim they stand in (theirs or someone else's)
  (`GmGateGameTests.whoamiShowsWhatOthersMayDoToYou`).

- Origins and confirmations (step 6): `command`/`function` run as `EffectDecisions.decide` says (`ByEffect.as`): in-process level 4;
  unasked at the floor's level (`Role.commandLevel`: owner 4, admin 3, builder 2, else 0); for a request as that
  player's own source (`withSource` keeps output captured and the feed quiet) at max(op level, role level) capped by
  the ceiling. A requester who is away (#693, `act/Absent`): the same decision, with a source that has their name but no
  entity, from the dimension and place vanilla saved as they left (zones and claims are asked about it), and their op level from
  the ops list. Vanilla answers the rest: `~`, `^` and distances count from where they left, `@s` and a target left out are nobody, and
  the result's `hint` says that they are offline. `EffectReader` judges both as theirs all the same (`attribute @s … base set` is
  `self.creative`, of nobody a `read`), counts a place in an unloaded chunk as deadly to take someone to, and `CommandWalk` reads on past `as|at @s`. Only what would do something else than while
  they are here is a 409 with the detail `away` before anything runs (`Absent.elsewhere`): a nearest or furthest
  selector that finds someone in their stead (`clear @p` would clear a bystander), `execute unless entity @s` (true of nobody), a predicate or
  function condition, `execute store` of a command about `@s` (vanilla stores 0), `anchored eyes`. A function's own lines, a mod's own
  selectors and a stored command with its target left out are not read. The same 409 answers any call
  while a permission plugin has not answered for them (`Gate.rights`; `Nodes` holds nothing for them until then, a rule skips its fires); the command nodes
  it or a mod denies them are kept by path as they leave (`Absent.left`), since both are asked nothing for a source without a player. No bounded wait for their return: two absent players would hold both script
  threads. `confirm_first` for an absent requester is the same 409. GameTest `GmAwayGameTests`. So node `command` is guest and vanilla's `requires` decide; a command that fails only for its level gets
  `needs_level` and a `hint` in its result (`CommandRunner.levelNeeded`: the lowest level at which it parses).
  `Caller.requester` (from a valid `for`, set in `Dispatch`) travels with the call: jobs record `requester`, and a
  receipt ("[Almighty] Done for you: … [Undo]") reaches that player once per request (`feed/Receipts` decides when, `feed/ReceiptSender` sends it: when every job
  its calls started has finished and no change of it is still open, after 5 s without a call or at once after the
  agent's reply with that ticket; bookkeeping such as `say`, `area.*`, `file`, `pending`, `events`, `cancel` never
  makes one; a failed or stopped job's call is left out, and so is a `command`, `function` or inline `script` that only
  looked: nothing in the journal and no call under its change that did more, `DecidedCalls.acted`, `GmStatusGameTests.aRequestThatOnlyLookedGivesNoReceipt`), with a soft sound; its [Undo] (and `/gm undo`) reverts every
  undoable change of that request, newest first, each after the one before finished (`ReceiptSender.requestChanges`; the group is kept in the journal's index (`group`),
  so [Undo] still reverts the whole request after a restart; the request's own `undo` calls are no members, G85: the newest change holds the list, members name it in
  `group_of`, E3.11); `/almighty undo
  <job>` works for that player or level 4, answering in their language, once (N7, N8). `policy/Confirmations` + `Decisions` + `Prompts`: the one requester
  question (ADR-4, E1.5; the old default questions, the teleport partner and the level pre-check are
  deleted) is the owner's `[safety] confirm_first`: effect kinds or methods (a command name is a parse error naming
  `/almighty check`, PURGE-345); a command call meeting it is asked where it is decided
  (`EffectDecisions.confirmFirst`, `Effects.listed` over the effects read: a kind or a kind beside it), a function only for its first line (a later one 409), a rule's command refused,
  other methods in the gate (`Gate.ownersConfirm`); never an owner's request or an unasked call (`ConfirmFirstTest`,
  `GmDecideGameTests.ownersConfirmFirstStillAsks`). Function macros are expanded in the prompt. → 202 `pending` with an id; the server asks
  that player in a sentence (`policy/Prompts`): the agent's optional `summary` (any call; `policy/Summary`: one
  line of at most 80 characters, no formatting, brackets or quotes, dropped when it spells the mod's name or its own
  labels in either language) in quotes, marked as the agent's words, then always the server's own facts
  (`policy/Facts`: the action in plain words and its target; a command's from the effects its decision read from the
  parse, `Effect.args`: whom it acts on (a player the command names by name, those a selector matched counted, so a
  requester is never told who stands where), the blocks its places resolve to, an `execute`'s as and at; a build's from its
  plan's effect, `ApiBuild.plan`, the one it is decided by; an ask made before the call is decided, or at a function's first
  line, has the rest read first, `Confirmations.Reader`; commands that could not be read are counted; other methods from
  their parameters), `[Allow]`/`[Deny]`/`[Details]` (the line ends there for clients that click; the typed `/almighty confirm|deny|show
  <nonce>`, 8 hex characters, five unknown ones in 10 minutes lock that player's lookups, and the exact call written
  out only without clicks: Bedrock, the console); the exact call on hover and behind `show`; the requester's question
  ends with "You can undo it." for a `build` or a command whose every effect is `blocks` (no `destroy`, no `execute
  store`; set by `EffectDecisions.confirmFirst`), nothing otherwise (`Confirmations.undo`; E3.8 makes it data per kind); on 26.x also a vanilla confirmation dialog with the same
  buttons and the exact call, `Dialogs.confirm`, except for Bedrock players). A call of any length is asked for: past
  `MAX_SHOWN` (1,000) characters every form shows its first page and names the command for the next (`Pending.page`,
  `/almighty show <nonce> <page>`), so nothing the decider would want to know may stand only in the rest: the facts name
  what is out of the ordinary wherever it stands (`Effect.Unusual`: blocks that burn, flow, explode, are never built for
  others or come with contents), what is only counted is told by verb, names and box (`Facts.Group`), a build by what it
  writes, clears and saves (`ApiBuild.question`), and wherever the facts leave something out (code, a message's words, a
  rule's value) the question says to read all of it (`Facts.whole`, `Facts.told`). A function's later lines are read
  before its first ran, so their selectors are told as written (`Effect.asWritten`). The limits come before the reading
  (`Confirmations.waiting`). A waiting question keeps its call as text, not as parsed JSON (`MAX_HELD` for all), and lets
  go of it when it ends; a long allowed call is parsed and run from the I/O pool, `onMain` carrying the yes along. Outcomes name the call the same way; a receipt shows the summary alone ("Done for you: <summary>
  [Undo]", lead's note) with the facts and exact call on hover, or the facts when there is no summary (`FactsTest`, `SummaryTest`,
  `GmConfirmGameTests.aQuestionShowsTheServersFactsBesideTheSummary`); only that player may answer; at most 3 waiting per player (no cap per agent, G81);
  2 minutes. A request above the player's rights (or the agent's own call above its floor, for methods; limited per agent
  the same way) whose kind is in `[safety] ask_admin` → 202 for an admin; the owners online are told every admin decision (for
  commands: when the player's own source cannot parse it; the decider needs `almighty.approve` and the call's own node): merged with an
  identical waiting one, 1 per player per 10 minutes, 20 per hour; put straight to the deciders online as a chat
  question with the facts and the exact call (`Decisions.direct`: at most 3 per admin and 1 per requester or agent
  every 10 minutes, never for a merged repeat; an admin joining later finds it in the inbox), the rest in one digest line at most every 10 minutes and
  `/almighty inbox`; it runs as the requester with the admin's rights for that one call (`Pending.decider`; no
  ticket is minted). Owners' requests apply at once. Below owner, commands may not carry
  clicks that act as whoever clicks, dialogs, or `[Almighty]` (forged prompts via tellraw, signs, books). Two halves
  (E2.10): `policy/ComponentCheck` reads every component the game's parse gives the command (`CommandContent`:
  `Component` arguments, an item's components, NBT and its strings of component JSON, a mod's JSON string argument),
  re-encoded canonical by `ComponentSerialization`: a click other than `open_url`/`copy_to_clipboard`/`change_page`
  and the `dialog` command are the content kind `speak.clicks` (refused by default, liftable by name, E2.6); parts that
  show the world's own text (a `selector` that can match non-players, `nbt`, `keybind`), translation format codes and
  shown text spelling the marker or the GM's name as a speaker are hard. `policy/Forgery` keeps the hard letters half,
  read on the command's parse where it is decided (`EffectDecisions.decide`, a button's `senderRefusal`, a rule's template
  and filled command): the marker in each argument's folded letters as written (messages, components, NBT, items,
  names; never a literal or a plain resource id, so `function almighty_test:god` passes) after undoing every escape
  (`\u`, `\U`, `\x`, `\N{}`), the speaker shape, vanilla say or me under the marker's name, behind `execute` too
  (`ComponentCheckTest`, `GmLimitsGameTests.forgedTextIsReadOnTheParse`, `GmSafetyGameTests.forgeryReadsTheParse`).
  A bot's chat and sign lines are text, not commands: the gate reads them whole (`Forgery.text`);
  function continuation lines are joined and lines trimmed as the game trims them
  (`FunctionLines.logical`, which the deny list reads too); an agent's function `args` must be a JSON object. `/gm` and
  `/almighty confirm|deny` accept only the player's own typing (`source.source == player`); `/gm` is on the deny
  list for GM commands (a GM bot's own `/gm` chat is allowed); a bot answers no question however its answer came (`Decisions`, `GmBotButtonGameTests.aBotsPressIsNobodysConsent`); `/almighty …` stays out of the feed. A mind hears
  the outcome as a note on its inbox `mind/<m>` when the question ends (`Decisions.watch`); another agent polls `pending
  {id, wait?}` on `/rpc`; every state change is a `confirmation` event on `system`. Refusals never shut a player
  out: each is a line of the audit, no more (`GmInboxGameTests.refusalsNeverCoolGmDown`). Both are read without the script
  right (`policy/Asked`): `asked` and `refused` give each person (known for sure, `Identity.verified`) their own, a principal asked by
  nobody what it did unasked, nothing of anybody's own where several asked in one work (`Caller.askers`: who asked, not the
  weakest the call is recorded as), a question also to whoever may decide it, all to the owner or an `audit` holder; `withdraw` takes back one's own
  question (`State.WITHDRAWN`), unless a merged one was asked by somebody else too
  (`GmConfirmGameTests.eachSeesWhatTheyAskedAndWereRefused`). `refused` reads the audit's last 1000 lines in memory; older ones are in
  `logs/almighty/`.

- Presets, zones, roles, quotas, claims (step 9): a fresh install writes `policy.toml` with `preset = "friends"`
  (decision D1); GameTest gets `private` (its world is on a profile, see [testing](testing.md)). `[zones.<name>] dim, from, to, deny, agent_may` (`Policy.Zone`): below owner, a zone meeting a
  call's box and denying its node refuses it (`Gate.zone`, called by `build` with the plan's bounds, `area.prepare`,
  `bot.spawn`, and commands at their source position); unasked above the floor, `build`/`area.prepare`/`bot.spawn`
  pass the gate only with an internal marker (`Gate.ZONE_ONLY`, dropped from incoming parameters) and must lie
  wholly inside a zone whose `agent_may` lists the node. Below the owner `build` is also decided by kind as a fill is
  (G66, `EffectDecisions.decideBuild`: `blocks` over the plan's box, `world.explosive` and the `explosives` limit for TNT in
  the plan, through the allowance and kind zones; a zone-granted build keeps only the kind zones' denies; a bot
  placing TNT is `world.explosive`, `BotActs.explosivePlacement`; `GmDecideGameTests.buildsAndPlacedExplosivesAreDecidedByKind`). `deny` and `agent_may` take effect kinds too (E2.4, rows of the
  rights table keyed by kind): a command decided by effect is refused below owner where a zone denies a kind it has
  and meets the box it acts in (what it writes, `CommandZones.shape`: a fill across the zone counts; else the hull of
  its named coordinates, else its source; `Places.kinds`, layer `zone`; rules' commands too), and unasked a kind
  the agent lacks is held for that call when that box lies wholly inside a zone whose `agent_may` lists it and the
  command neither moves nor forks; a zone denying or granting a kind guards like `build` (moving `execute` refused;
  `GmDecideGameTests.zoneDeniesExplosivesAtSpawn`).
  A GM bot's world acts are the second decision point
  (E2.12, ADR-15): its block break and place, block and entity use and attacks are decided at the loaders' interaction
  events (NeoForge `BreakEvent`/`BreakBlockEvent`, `EntityPlaceEvent`, `RightClickBlock` and `RightClickItem` (cancelled with `FAIL`, so the held item is not used
  instead), `EntityInteract`,
  `AttackEntityEvent` at `HIGHEST`; Fabric's `PlayerBlockBreakEvents.BEFORE`, `UseBlockCallback` (a block in hand also decided as a placement where it lands),
  `UseItemCallback`,
  `AttackEntityCallback`, `UseEntityCallback`) with the driving subject's rights: the running program's requester under
  its agent's ceiling, else the agent unasked at its floor; a mind's program under the mind's own rows too, and a mind whose opener
  dropped `build` changes no block by a bot (`Gate.dropped`, `GmBotHandsGameTests.aMindThatMayNotBuildDigsWithNoBot`) (the console's and in-process programs act as the owner): the
  kind (`blocks` for break and place; hitting or using an entity that is someone's, read by `Whose.of` as a
  command's targets are (another non-bot player, their pet or vehicle, a named mob not summoned for the requester), is what the tables give `damage`
  and `ride` on others: `others.harm`, `others.move`; G33, `GmBotGameTests.aBotReadsWhoseAMobIs`) at that place in the rights
  table, zones denying `bots` (every act) or `build` (block and item acts), and the claims the requester may build in (unasked: unclaimed only; `others.claims`) (`BotActs.refusal`,
  `Gate.actorRefusal`); hitting another player, harm undo cannot bring back, also meets principle 5's row: below the
  owner (the requester's own role) it is refused unless the profile lifts `owner_decides_unrestorable`, since the event
  cannot wait for an answer (G5, `Gate.unrestorableRefusal`, `GmBotGameTests.aBotsHitOnAPlayerAsksTheOwnerFirst`); a refused act is cancelled and the bot's inbox gets a `refused` line saying why (one per
  refusal, not per repeat of a held key)
  (`GmBotGameTests.botActsAreDecidedAtWorldEvents`; about 2–3 µs per event). An item a creative bot takes out of nothing (`pick`) has no world event and is
  decided as `give` of that item (`EffectDecisions.botItem`: kind, `confirm_first` as a refusal, content limits, item quota; `GmBotHandsGameTests.aPickIsDecidedAsTheGiveOfTheItem`). Item use takes its kind from the item in hand (G62,
  `BotActs.useKind`, by item tags: lighting TNT `world.explosive`, a bucket or fire `blocks`; any `world.explosive` act, fire set and a full bucket emptied, `BotActs.useSpreads`, spread on their own and meet the `undoable.none` row as a command's would), and damage a bot deals by any means (its arrow,
  potion, lit TNT) is decided as its blow on that target at the loaders' damage events (`BotActs.damageRefusal`: NeoForge
  `LivingIncomingDamageEvent`, Fabric `ALLOW_DAMAGE`; G110: so is damage by whatever a GM change summoned, its mobs,
  their arrows, its TNT, decided as that change's requester's blow, `SummonedDamage.refusal`; G124: a bot's placement and explosive use charge the same quotas and limits a command's would, `BotActs.refusal`; G118: also what a summoned mob made (a vex's owner, an arrow's shooter), `GmServer.attributed`; a mob the GM only moved or angered is not attributed; an untagged blast is nobody's); a block use that
  explodes (a bed where beds do not work, an anchor where anchors do not, `Mc.explodesWhenUsed`) and hitting an
  `#almighty:explosive` entity are `world.explosive`, axes, hoes, shovels and bone meal `blocks` (G111); a refusal's inbox line names who can allow it and the player the bot works
  for hears it once a minute (G64, `almighty.bot.refused`; `GmBotGameTests.aBotsItemUseAndDamageAreDecided`). `[quotas] build_blocks, give_items`, and any effect kind in quotes (`Taken`: how many times: commands, builds, rules, scripts, speech to others (`Deliveries`, once nothing else refuses it) and bots' acts and words, a blow once, as its damage; not what a summoned mob or a datapack does by itself; the same key in a profile's `[limits]`; `TakenTest`, `GmDecideGameTests.anyKindMayHaveAnAmount`), per player per hour
  below owner (`policy/rights/Usage` holds what was used, the table's `rate` row decides; 429; a permission plugin's integer node `almighty.quota.build_blocks|give_items`, LuckPerms
  meta, sets one verified online player's own limit, `Nodes.quota`); F15 on profile worlds: the option
  `almighty.role` (meta; never owner, never for an unverified player, `Nodes.role`), `almighty.max_level` (0–3,
  `Nodes.maxLevel`) and a node per effect kind `almighty.kind.<kind>` (`Nodes.KIND_NODES`; default resolver = the
  world's profile at the player's role, so an unset node is the profile's answer; Fabric: an explicit TriState only)
  feed `Effects.allowance(…, player)`: precedence deny list > content limits > explicit handler value > `roles.json`
  grant > profile default, all under the agent's ceiling; `status.connection.permission_setup` gives placeholder
  `lp group <group> …` lines and `problems` names FTB Ranks (`NodesTest`, `GmLadderGameTests.handlerDecidesKind`); a grant scoped by the dynamic context
  `almighty:zone=<zone>` (NeoForge's permission API; Fabric's has no contexts) lets a request beyond the player's rights
  run wholly inside that zone (`Gate.ZONE_GRANT`, set by the gate only, checked in `Gate.zone`); per scope of an agent `calls_per_minute` (1200, any agent, `bridge/CallRate`; 429), under the agent's
  `agent_calls_per_minute` (unset: 20× that), standing feed polls (`Api.standingPoll`: `events` with `wait` whose `after` is the newest event, `Feed.caughtUp`) not counted, the GM host's `host.*` only under the ceiling, and
  `bot_minutes` (240 an hour for bots spawned below owner: spawn refused, a running bot removed). Below owner a
  script runs at most 50 ms. Product numbers are owner defaults (E2.8,
  principle 2): `policy.toml [defaults]` (`PolicyNumbers`, one row per number, `[quotas]` too; read live through `PolicyNumbers.live`, set with the
  policy; larger ones are a grant in `PolicyEdits`): `script_ms_below_owner` 50, `rule_budget_ms_below_owner` 2.5,
  `rule_ttl_days_below_owner` 7, `max_rules` 100, `max_timers_per_mind` 5, `max_areas_per_agent` 16, `conversation_seconds` 180,
  `admin_asks_per_hour` 20, `admin_ask_minutes` 10, `direct_asks_per_admin` 3, `owner_asks_per_hour` 6,
  `digest_minutes` 10, `norms_max_chars` 1000, `max_files` 2000 (G56) (`PolicyTest.defaultsParse`, `AddressingTest.conversationWindowIsTheOwnersDefault`,
  `ConfirmationsTest.adminAskLimitsAreTheOwnersDefaults`); stability caps stay constants, listed in
  docs/reference/policy.md. Role ladder without a plugin: `/almighty role <player> <role|clear>
  [duration]` (admins and the console, only below their own role, never past the granter's own time-bound role, G112; never owner; `config/almighty/roles.json`,
  `policy/Roles`); `/almighty owner add|remove <player>` (level 4) edits `owners` in place, validated
  (`policy/PolicyFile`). `Nodes.handler` stands in for a permission handler in GameTest (the LuckPerms path).
  Claims (`world/Claims`, `compat/opac/OpacClaims`, `compat/ftbchunks/FtbChunksClaims`, `compat/cpa/CommonProtectionClaims` on Fabric through
  Patbox's Common Protection API (any protection mod registered with it), compile only, loaded only when installed): below owner a build, a command's block edits (and, G95, the places a command summons, kills, explodes, takes or harms at: its entity targets' places, the effect tables' `claims`) and a rule's commands run only on chunks the requester (or
  creator) may build in (unasked: unclaimed only; with claims, `execute` moves are refused as with guarding zones),
  checked on the server thread through each mod's own read-only API. Others' claims are a liftable default (G30,
  `ClaimRights.refusal`): the content kind `others.claims`, which no default row grants; a row naming it lifts it at
  every check (build, commands, rules, bots), and the refusal names it (`GmLimitsGameTests.claimsAreALiftableKind`).

- One form for every right (`policy/rights/HeldRights`, method `rights`): the five places a right is written in stay apart (the
  defaults with profile and policy, `roles.json`, `kind-grants.json`, consents, a permission plugin), because they differ in who may
  write them and where they live; what is read is one shape, with `end`, the path of `file` that ends it, for whoever could have given
  it (`RoleChanges.clear` for a lift). A consent is shown to its two sides and the owner. What runs out is told by
  `policy/rights/EndedRights`, once a second: an `end` event on `file/<its path>`, so the readers of a consent, a role's player and the owner, and
  everyone for a lift hear it and a mind's drop holds; a line to whom it was for (of a role or a consent also as they come back, held in
  memory); a note by nobody to the mind of a consent, which may not act as the person by it. Ends while the server was off are told at its start (`down_since`). The files are not
  rewritten for it: an undo of a later change to them would conflict.
- Words propose rows (E2.14, L4 "words never grant rights"): `grant {kind, role, until|duration|always}`
  (`policy/RoleChanges.grant`, node `policy`) writes one time-bound row into `kind-grants.json` (the same rows as the owner's
  clicked grants: `until`, `by` as the row's source; never `Roles.NEVER_GRANTED`, never guests or owners). From the
  console, an in-process call or the owner's own request it applies at once and the owner always gets a server-rendered
  receipt of the row with [Undo] (`almighty.grant.receipt`; the call's journal change restores the file); from any
  other origin it waits for the owner's click on the server's summary (`almighty.policy.approve`)
  (`GmGrantGameTests.ownersWordsProposeATimeBoundRow`). This is the owner's policy (a row for a whole role) and stays
  apart from a person's consent ([consent grants](#consent-grants)): a role row is the owner's table, a consent grant only ever narrows to what
  one person may do to themselves.

- The owner's one-line answer (feedback F10, `OwnerAsks.ownerAsk`): on a profile whose `above_rights` is `ask_owner_now`
  (never public profiles or a public preset, single-player), a verified player's request beyond their rights
  (a node refusal in `Gate.check`, or the allowance layer in `EffectDecisions.decide`) goes at once to the owners online and
  the admins online who hold the right, its role and `approve` (`Nodes.onlineDeciders`), as one line
  (`Prompts.adminQuestion`): [Allow] runs it once with the decider's role and level as the asker's own source
  (`Pending.decider`; by effect, `EffectDecisions.decide` swaps the asker back in); [Members, tonight|always] (owners only,
  `/almighty grant <nonce> tonight|always`) also give the right to the requester's role (`Roles.grantKind` for a node
  up to a builder's, `Roles.grantEffect` for effect kinds a role up to a builder holds in the profile, never
  `Roles.NEVER_GRANTED`; never to guests; until 06:00 in the policy's time zone or until `/almighty grants clear`;
  `config/almighty/kind-grants.json`, keys node ids or `effect:<kind>`, a hand edit cannot add more), and the grant is
  written only when the ask's own decision counted; [Deny] quiets that right from that player until 06:00
  (`Confirmations.quiet`). The ladder reads node grants in `Nodes.roleHolds` (a permission plugin's value wins,
  unverified names never get them); `Effects.allowance` adds effect grants. Limits: the admin asks' (1 per player per
  10 minutes, 20 an hour, merged) and 6 lines per decider an hour (`[defaults] owner_asks_per_hour`). The agent gets
  the 403 with `asked`, `asking`, `id`. With nobody online who could allow it (E2.7, ADR-2) the ask is no wait for
  nobody: the 403 has `asked: false`, `not_online`, `inbox`, `id` and `plain` saying so; the ask waits
  in the inbox and digest; the server tells the player (`almighty.ask.not_online`), and ends their status line
  (`OwnerAsks.NotOnline`). The ask column (E2.7): `[safety]
  confirm_first` (`requester`, on allow), `ask_admin` (`admin`, on refuse) and the profile's `above_rights =
  "ask_owner_now"` (`owner_now`, `*`, on refuse) are rows of the rights table, and their readers take them from it
  (`OwnerAsks.confirmFirst`, `askAdmin`, `asksOwnerNow`, `RightsTable.askKeys`). Tests: `RolesTest`, GameTest
  `GmGrantGameTests` (`noDeciderOnlineSaysSoAndWaitsInTheInbox`), `RightsTableSwitchTest.asksAreRowsOfTheAskColumn`.

- `policy/rights/` (E2.1, ADR-1; E2.2: the one evaluator; E2.3: method defaults are data): `RightsTable`, one table of
  rows `who × kind × where × how_much × grant × ask × source × until` with one precedence (owner short-circuit on the
  ceiling-capped role, most specific `where`, refusal beats grant, no grant = refused, ceiling cap; an unclassified mod
  command is never refused by kind and a profile's `*` never reaches a method node, hard rules), indexed by kind (`holds`;
  the amounts apart: `limits`), its `trace` built only when asked; `RightsCompiler` builds it from the sources (method defaults, policy zones and quotas,
  the profile, kind grants, each agent's own rows), each row naming its `source`. E2.11 (layer 4, several GMs):
  `[agents.<name>] deny = [kinds or nodes]` (refused through that agent below the owner), `[agents.<name>.grant]
  <role> = [kinds]` (given through it to that role and up, content kinds too) and `[agents.<name>.deny_in] <zone> =
  [kinds]` are rows whose `who` is `RightsTable.ForAgent`; the ceiling cap keeps the agent, so its rows bound its
  ceiling too; an agent's own policy edit that refuses less or gives more is a grant, and so is answering to more
  names or typo names or a new display name (G72, `PolicyEditsTest.namesAreAGrant`) (`PolicyEdits`;
  `RightsTableSwitchTest.agentRowsArePerGm`, `GmDecideGameTests.agentRowsDecidePerGm`). 06.12 P1: every mind runs
  under the host's agent, so `[agents.<agent>.minds.<mind>]` (`deny`, `grant`, `deny_in`, `until` as a TOML date-time
  in the policy's `timezone`) compiles to rows whose `who` is `RightsTable.ForMind`, matching only a subject whose
  `mind` is that mind (`Gate.Rights.mind` from `MindCap.name`; the ceiling cap keeps it), each row with the section's
  `until`. Decisions by effect carry it too: `EffectDecisions.allowance`, `Places.kinds` and `consented` for command
  calls, builds, a button's sender and rules a mind made (`Creator.mind`, `RuleActions.subject`, `Gate.zoneDenies`)
  (`GmDecideGameTests.mindRowsDecideCommands`). A mind another agent opened acts as that agent: its sections sit
  under that agent's name. Widening one (more given, less refused, a later `until`) is a grant to `PolicyEdits`; `/gm who` shows a
  player the live sections that give or refuse them something (`GmCommand.mindRows`)
  (`RightsTableSwitchTest.mindRowsHoldThroughThatMindUntilTheirEnd`, `GateTest.aMindsRightsNameTheMind`). A permission plugin is a `RightsTable.Live` source read per
  player at evaluation (`Nodes.live`: the plugin's own value of a node or of
  `almighty.kind.<kind>`, null for what it leaves unset (NeoForge's API gives the default then; told by the default resolvers' own instances, `NeoForgePlatform.own`), so
  the rows, an agent's grants included, decide it, `almighty:zone` grants,
  quotas, `max_level`), above the rows of the same place and counter. Method defaults (`MethodDefaults`, `Node.defaultRole`): the mod's
  `data/almighty/almighty/rights/methods.json` (`{"defaults": {"<node>": "<role>"}}`, read from the class path, every
  node), then datapacks' `data/<ns>/almighty/rights/*.json`, then the owner's `config/almighty/rights/*.json` (later
  wins; only the owner's files lower a node whose mod default is admin or owner; a click grant's bound stays the mod's default),
  read again after `/reload` or an edit (every 2 s), named errors logged; `policy.approve` (owner) decides the agent's
  own policy and role changes, apart from `engine`. `LiveTable` is the server's table, rebuilt when `Policies.CHANGES`
  (policy, roles, grants, defaults), the policy or the profile changes; the gate (`Gate.holds`, `zone`,
  `zoneDenies`, `charge`; a `Gate` without the server's table compiles the policy alone), the allowance by effect
  (`EffectDecisions.allowance` → `Effects.allowance` over the table: kinds, `max_level`, the reset ask row; `Decide` reads it)
  and `/almighty check` (`rights:` lines, the deciding row per kind) use it. `RightsTableDiffTest` is the zero-diff gate
  over 1.29 million cases against a frozen copy of the decisions before the table (`BeforeTable`): a compiled table and
  the gate wired to the live table (120 000 calls), whole allowances (13 440) and quota charges; the one intended
  difference (576 cases each) is that a kind grant to a role reaches an agent whose ceiling is that role. Cost: about
  0.05 µs per kind, 0.1–0.3 µs for the gate's answer to an ordinary call, 4–5 µs for the allowance of a command call (once per call, not per fork;
  `GmDecideGameTests.tableDecidesAHundredForkExecute` logs it). GameTest `GmGateGameTests.dataRowsChangeMethodDefaults`.
  One decision path (#590): what was a direct role check is a row or reads the table. A rule that cancels an event with
  no place (chat, a command) everywhere needs `almighty.rules.everywhere` (owner by default; `rule.add` and each fire,
  `RuleActions.cancel`). An undo of a change that wrote files checks every document it wrote
  (`ConfigFiles.walksBack`): norms, roles and scripts by the area's `file.<area>` row at a request;
  anything else, a path the list does not name included, only the owner (a step back may grant). Whether the agent's ceiling allows a node
  (an ask can be offered; "beyond what this game master may ever do") is the compiled table's answer for the ceiling's
  role through that agent (`Gate.ceilingHolds`: its own `grant`/`deny` rows count; `GateTest.theCeilingIsReadFromTheTable`),
  and "who can allow it" names the lowest role holding the node or kind in the table (`Gate.lowestHolding`, kind
  grants and the owner's rights files included). "The owner's call" is `Gate.Rights.owner()` (the requester capped by
  the ceiling); who a player is, whatever GM they ask through, is `Nodes.role`. Kept as they are, with the reason in
  #590: a role's vanilla operator level (`Role.commandLevel`, the source a command runs at) beside the profile's
  `max_level` (what a request may run), and the owner's numeric limits below the owner (`[defaults]`, settings).
  One view (E2.13, `RightsView`): `/almighty rights [player <p> | role <r> | agent <a>] [kind]` (level 4) lists the
  compiled rows that apply (`RightsTable.applying`: who matches, not expired; that kind and `*`), each with what it does,
  who, where, how much, `source` and `until`; `status {rows: true[, kind]}` returns the same rows in `rights.rows`.
  A permission plugin's per-player values are read at evaluation, not compiled, so `/almighty check` shows decisions
  with them (`RightsViewTest`, `GmGateGameTests.rightsViewMatchesCheck`).

## Consent grants

A person lets a mind, or every mind of a scope, do to them what they may do to themselves, so a game acts on its
participants between their lines (a build battle, for example).

- **The file** (`policy/Grants`; storage in [documents](documents.md#the-file-tree)): `rights/grants/<person>/<name>.json`,
  text `{grantor, grantor_id, grantee, kinds, zone?, until, grantee_since?}`. The writer gives `grantee` (a mind's name, which is its
  tree `mind:<name>`, or a scope path), `kinds` (`self.*` kinds, `Grants.KINDS`, and `lines`, `Grants.LINES`: below), `zone` (a policy zone's name or
  `{dim, from, to}`) and `until` (ISO) or `minutes` (default 60, PLAN decision 6; at most 30 days, `Grants.MAX_MS`);
  the server writes the grantor from the request, an absolute `until` and, for a grantee in a mind's tree,
  `grantee_since`: when that mind was opened (`Minds.openedAt`, through `FileTree.minds`; 400 when no such mind is open),
  so a mind closed and opened again under the name is another mind and the grant does not reach it (`Grant.sameMind`)
  (`Grants.normalize`; a text naming another grantor is 403). Only the person's own act writes, changes or removes it (`FileAccess.mayWriteGrant`: their click on
  a button, whose ticket `ChatActions.request` marks `Tickets.own` for exactly the clicked call: the mind that sent
  the button and its parameters, so another call or mind reusing the ticket is not their act; or the console, or an owner): a mind serving
  their words never can ("words never grant rights"), not even a grant of `lines` alone: a turn their line woke acts
  as them, never as their consent. A join button is a `say` button whose call is that `file`
  write; the gate takes a mind's own button's click ticket as the clicker (`Gate.rights`, `Tickets.isOwnBy`). The grantor reads the
  server's own words of what they allowed (`almighty.consent.given`), never only the button's label.
- **Live index.** `Grants` keeps the files read in memory: the file tree's announcement of a write, undo or purge of a
  grant reloads it at once (`ConsentNotice.changed`), a journal undo that puts one back marks it stale (the document
  listener), so a deleted grant refuses the very next decision. Expiry is read at each decision.
- **The gate** (`EffectDecisions.consented`, in `decide` and `decideRule`): an effect that acts on other players and is
  classified as its table entry's plain `others` kind (never one the reader raised for what undo cannot bring back: a
  deadly move, a burial, a harmful effect, a shrinking border) is decided as that entry's `self` kind with target
  self when every player it acts on (a) has a live grant of that kind whose grantee the caller acts in (the call's
  scope, and for a mind its tree and the scope it was opened in, so a game's minds and the minds they open inherit
  it), (b) stands inside its zone (online; a removed zone holds nobody), and (c) holds that kind themselves (their own
  allowance under the agent's ceiling), and (d) the original kind is not explicitly refused to the caller (an agent's
  or a zone's deny, `RightsTable.deniedBy`: the owner's word stands above a player's consent). Entries the effect tables
  mark `"consent": false` (`kill`, `damage`, `attribute`) are never consented to. An effect consented to is the
  person's own act: one undo cannot bring back is decided as the self kind would be for them. The decision then runs on the caller's own allowance: never beyond the person's
  rights nor the mind's (intersection). A refusal of an act on people who could allow it names them: `grant_from`,
  first in `who_can_allow`, and the `plain` line (`EffectDecisions.grantors`). Cost: nothing unless an effect targets
  other players and a live grant reaches the caller (`Grants.anyFor`).
- **Lines** (`Grants.LINES`, `Grants.lines`): a person's join is their consent to the game hearing them. A live
  `lines` grant whose grantee the rule's creator acts in (its scope, its mind's tree, the scope that mind was opened in:
  `Grants.acting`, shared with the gate) lets `rule.add` claim `player/<that person>` without `observe.lines`, nor
  `observe.players` for where those lines say they stand (a claim fires only on its person's own lines) (`Api`,
  the claim branch; `Guard.linesGranted`) and lets that claim, not a copy rule, read their lines (`RuleActions.reads`). Such a claim
  (`Rule.byGrant`: its creator lacks one of those) holds only while the grant lives: `Rule.claimHeld`, read in
  `LineClaims.claimers` at every line, so a leave, a removal or the grant's end lets the next claimer (their companion)
  take the very next line, without turning the rule off; a new join (a live `lines` grant where none lived before)
  undoes an earlier take-back of the claims that grant reaches, never another game's (`LineClaims.joined`, from `ConsentNotice.changed`), a renewal never does.
  A zone does not bound `lines`, and the receipt (`ConsentNotice.changed`) says them after the zone, "wherever you are". The claim joins the creator's scope, so stopping the game removes
  it. A claim on everyone's lines (`player/*`) still needs `observe.lines`. A refusal
  names the person first (`grant_from`, `who_can_allow`, `plain`: `Grants.linesFrom`).
- **Leaving** (`/gm leave [mind or scope]`, [feed-and-chat](feed-and-chat.md)): every grant of the person whose grantee
  is the target, lies below it or reaches it (a mind's name also covers the scope it plays in) is removed; with no
  name, all of them. `Grants.onLeave` listeners hear each leave and each removed grant (`LineClaims.left` ends the claims
  on the person's lines there).
- Tests: `GrantsTest` (who writes, filing, reach, zone, end, leave), GameTest
  `GmConsentGameTests.aJudgeActsOnParticipantsWhoGrantedItUntilTheyLeave` (three participants clicked the join
  button; the judge at a member floor, where another player's mode is the admin's, sets adventure and teleports all
  three; a non-participant, an owner's deny of the kind, a participant who left and a grant past its end are refused),
  `TicketsTest.aClickTicketIsOwnOnlyForTheCallClicked`; lines: `GrantsTest.aGrantOfLinesReachesTheGranteesTree`,
  `TriggerTest.aClaimOnAJoinersLinesHoldsWhileTheirGrantLives`, GameTest
  `GmConsentGameTests.aGameHearsTheMembersWhoJoinedItUntilTheyLeave` (a builder-rights host claims two members after
  their click, words alone write nothing, nobody else; leave is final against an old ticket, a take-back outlasts a
  renewal, the scope's stop ends it).
