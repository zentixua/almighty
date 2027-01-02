# Scripts and rules

Groovy scripts and event rules.

- `script/`: Groovy scripts (`Scripts`: compilation with a deadline, execution; `ScriptGuard`, the accident guard on the
  parse), a `script` call's runtime (`ScriptJob`, `ScriptWorkers`, its `gm` variable `ScriptCalls`), rules' `gm` variable
  (`ScriptApi`, also a `gm.sync` block's second argument), values ↔ JSON (`Json`: position `[x, y, z]`, block string as
  in `/setblock`, NBT as SNBT, event via its `getX()`; an item stack as `item`, `count`, `name` and `data`, its custom_data, and a damage source with its `weapon`, so `when` tells a marked item). `Json.from` bounds what the GM reads (a script's value, events:
  4000 characters, 1000 items, 8 levels); `Json.exact` converts what a call is given (`gm.call` arguments, a `gm.sync`
  block's value, a bot program) whole, and refuses only past 64 levels (a cycle). Game 08.12: arguments went through
  the bounded path, and a settings text, two files and a 1 001-op build were cut while the calls answered success.

## Script calls: their own thread, the world through methods

Scripts once froze the world for 7–27 s: a script ran on the server thread, and its deadline stops
Groovy code only, never a Java call it made. A `script` call now runs on its own thread, never the server's. Prior art:
CC:Tweaked, whose Lua computers run on `computer_threads` and reach the world only through API functions marshalled to
the main thread under a per-tick time budget, with a monitor that aborts a computer that does not yield (soft abort at
7 s, hard 1.5 s later). Moving the old scripts off-thread as they were would have traded freezes for world corruption
(a game object touched from two threads; Paper's `AsyncCatcher` exists to catch that), so a script's access is split:

- `gm` (`ScriptCalls`) is the agent's tools: `gm.call(name, args)` with a tool's name is routed by `Tools.route` (as the
  MCP endpoint and chat buttons route it, with its argument checks; a `ToolError` is a 400 `CallError` with the tool's
  text; game 07.12b: 106 failed calls of scripts written with the tools' names). Tool names win where a tool and a
  method share one (`status`, `bot`, `job`, `file`, ...); a name that is no tool stays a bridge method (`players`,
  `changes`, `audit`, `pending`), and one that is neither is a 404 listing the tools. The call goes through `Dispatch.invoke` as the
  `script` call's caller (the gate, deny list, pause and audit on every call; a refusal throws `CallError` with
  `status`, `code`, `details`, its text ending with who can allow it), for the person the script was asked for (`for`, #745:
  without it an owner's script wrote files at the unasked floor; the person is on the calls' `Caller.acts`, not a ticket in their
  parameters: nothing to reuse, no second receipt; it lasts as long as the script, their role and the ceiling read at each
  call, and a `for` in such a call is refused; whoever allowed
  the script, the console too, lends it `gm.sync`, not their rights in its calls, and an owner's own `gm.sync` ends with their role), and the method touches the world on the server thread through `GmServer.onMain`, whose
  queue drains in the server's idle time and at tick end within `work.ms_per_tick` (shared with jobs, at least one call per tick).
  `gm.command(...)` is `gm.call('command', [commands: ...])`; `gm.emit(data)`, `gm.sleep(ms)`. Values in and out are
  plain data. Variables: `gm`, `args`, `out` (`println`); an approved script also `requester`. No `server`, no
  `state` (that map is the rules'; shared with another thread it would race). A method `gm` lacks (`gm.ships()`, a
  rule's) answers with the form a script may use, `gm.call('<tool>')`; one it has, called with arguments that fit
  none of its forms, lists them (`ScriptCalls.methodMissing`).
- Game objects only inside `gm.sync { server -> … }` (`{ server, g -> … }`: `g` is a rule's `gm`): the closure runs on the
  server thread through `onMain` with a deadline of `sync_ms` of computing (default 50, at most `Api.MAX_SYNC_MS` 1000; an approved
  script below the owner `[defaults] script_ms_below_owner`), and its value is converted to plain data there, so no
  game object leaves the server thread. Only the owner's code may: an owner's call, the console, or an approved script
  (`script {name}`, which runs as the owner, `Caller.INTERNAL`). Below the owner a script calling `sync` is refused
  before it runs (403 `owner_only`, read from the parse: `ScriptGuard.syncs`), and `ScriptCalls.sync` refuses again at
  run time. Outside `sync` a game class (the imported ones, any `net.minecraft.`/`com.mojang.` name) is refused at
  compile time and by the deny list (`ScriptGuard` with `offThread`, best effort: Groovy is dynamic, and a script
  needs `engine` anyway, which is the owner's by default and equals access to the host). The guard bans by thread
  (hard-limits proposal, 20.12.2026): sleeping, processes and file access block whoever runs them, so they are refused
  on the server thread only (a rule's script, a `gm.sync` block) and allowed on a script call's own thread (only in a
  script call with no `gm.sync` anywhere: a helper closure, an alias or a pointer to `sync` would carry the work into
  the block where the parse cannot follow it, review of #728); what
  outlives the call or breaks the world on any thread (threads, timers, executors, listeners, tickets, JVM exit) is
  refused everywhere, and each refusal names the way (`gm.command('forceload add ...')`, `gm.command('stop')`). A sync block past its cap by
  50 ms (a Java call the deadline cannot stop) says `script_overrun` on `server` with `ms`, `cap_ms`, `job`, `by`.
  Writing the running world's region files is judged where the file is written, by its place (`LiveRegions`, the
  metaclass of the ways to write a file): `RegionFile` keeps the sector table in memory, so an outside write corrupts
  the save. Reading them, and a copy of a world elsewhere, is free; code without Groovy's dispatch (`@CompileStatic`) passes.
- One way to compile: `Scripts.parse`, for a script and for the text it evaluates. Every script extends `ScriptBase`,
  whose `evaluate` compiles through it with the script's own guard, imports and stop checks (Groovy's makes a shell with
  default settings: the guard refused `System.exit`, `evaluate` ran it) and its classes as the parent. A `gm.sync`
  holds what is compiled with or after it to the server thread's rules (best effort: a closure compiled before keeps its own); text evaluated inside a block gets those of that thread.
  Groovy's other compilers (`GroovyShell`, `Eval`, class loaders) are refused by name.
- `script {path}`: `Api.scriptFile` puts the file's text into the call as `code` when the call is bound (`Dispatch.binder`),
  before the deny list, a question to a person and the run, so all judge one text and a change of the file between a
  question and its yes does not run. It is read through `Dispatch.invoke` as the caller's own `file` read, and
  must still be the `version` the caller names (a file somebody else rewrote is not the caller's code). Listeners get
  `path` and `version`, never the text (`Dispatch.heard`: a file may be private, and a purge leaves no copy).
- What a script reads of a Java class comes through one `MetaClassCreationHandle` (`ScriptMetaClasses`). A class Groovy reads is
  left to it. One it cannot read (a signature names a client-only class: Java's `getDeclaredMethods` fails whole; or
  Mixin refuses the lookup of `<Interface>BeanInfo`) gets `Partial`: the methods of every superclass and interface Java
  lists, their properties, public fields; a missing member names the class, the cause and the call by exact types.
- A script is a job (`ScriptJob`, kind `script`, `effects`): `Jobs.admit` bounds it per scope and agent, it joins the
  call's scope, and `job {id}` shows `calls` and `output` so far. It waits (`waiting`) to start while `scripts.threads`
  (default 2) others compute (`ScriptWorkers.start`); one in `gm.sleep`, waiting for a call's answer or held by a pause
  does not count (`ScriptWorkers.idle`), and a started script never waits for a slot again (taking it back after each sleep
  would stop a game loop behind two long computations). Its start and its end are taken in the server's idle time, as calls are
  (`Job.due`), not at the next tick's end each: `1+1` answers in about 22 ms, most of it the compile, where it took 100. `timeout_s` and `ms` count from the start. Below the
  owner, the rights table's `live_scripts` row (a profile `[limits]` key, per requester, 1 in every shipped profile)
  bounds how many exist at once, waiting ones included (429 `limit`), so nobody below the owner holds every slot. The call answers within `wait` seconds
  (default 30) with the result (`ok`, `value` or `error`+`line`, `output`, `ms`, `calls`, `change`, `tick_ms_max`: the
  most its calls took from one tick, idle time aside, `Change.onServer` timed in `onMain`: at most the budget plus two
  calls, the one running when the budget ran out and tick end's one; `call_ms_max`: its longest call) or the running job.
  `job {id}` answers all of it; a row of the `jobs` list leaves out `value`, `output`, `undo_partial` and the
  `*_ms_max` timings unless `detail` (`ApiDetail.jobs`).
- One change, one undo: the job holds the `script` call's change open while its thread lives (`Change.joinsCalls`), and
  `Dispatch.Around.begin` lets a call made on that thread join it (`Change.tryRetain`; `retain`/`release` are
  synchronized for this), so `undo {change}` reverts everything the script's calls recorded. Only a
  `sync` block marks the change partial (`script`).
- Stop: `cancel`, a scope stop (`/gm stop`, `scope stop`) and `timeout_s` end the job and set its thread's flag, which
  `Scripts.expired` reads at every Groovy loop, method and closure entry, and interrupt the thread (a `gm.sleep` or a
  call's wait ends); the next call refuses. A pause of its agent or scope holds the script before its next call
  (`Job.held`; paused time does not count toward `timeout_s`). `gm.emit` is held the same way and refused past a
  rule's `Rules.EMITS_PER_SECOND` a second. The job releases its own hold on the change before it answers, so an undo
  right after the result is never refused as running. The JVM cannot kill a thread (`Thread.stop` throws since JDK 20): a thread still running
  `ScriptWorkers.ABANDON_MS` (8.5 s) after its stop is abandoned, said once as `script_abandoned` on `server`, its
  change closed, its job failed (a `timeout_s` stop too), and it keeps its slot until its Java call returns. Server stop stops every script (daemon threads).
- Tests: `ScriptThreadsTest` (the guard, a stop reaches a spinning script, abandonment keeps the slot, a waiting script takes none and a started one
  never waits for one),
  `GmScriptGameTests.aLongScriptNeverRaisesATickAboveBudget`, `waitingScriptsTakeNoSlot`,
  `stopAndTimeoutEndAScript`, `undoRevertsAScriptsChanges`,
  `GmJournalGameTests.scriptWritesAreRecorded`, `GmLimitsGameTests` (the `live_scripts` 429).

Rules stay synchronous: a rule on a loader event decides `cancel` inside the event, so its script runs on the server
thread with `server`, `state` and `ScriptApi` as `gm`, under its per-fire budget (below).

- `rules/`: rules (`Rules`, the registry; `RuleSpec`, a parsed rule; `LineClaims`, whose rule takes a person's line; `Rule`, one rule's fire, counters and budget;
  `Trigger`, what `on` names; `Schedule` and `Cron`, clocks; `RuleState`, clock times, releases, what the server turned off and for whom a question was so; `NeverFires`, what is refused or noted as a rule is made because it could never come true; `RuleFiles`, the
  owner's rule files; `Declarative`, `when`/`then`; `Guard`/`RuleActions`, the per-fire rights and actions), saved with
  the world (`<world>/almighty/rules.json`, `rules.state.json`) or the server (the same two in `config/almighty/`, below); `neoforge/EventTypes`: all NeoForge and mod events
  from FML scan data.

## Triggers, claims and the default route

`on` (`Trigger`) is one of: a stream or pattern (`Trigger.Stream`: `player/<p>`, `player/*`, `chat`, `game/<type>`,
`out/<n>`, `file/<path>`, `system/<kind>`, `server/restart`, `to/<p>`, `seen/<p>`, `mind/<m>`; globs as `Streams.matches`; a
`{name}` part binds that part for `when` and `then`, so `player/{p}` fills `{p}`; a flat stream also matches
`<stream>/<type>`, so `system/rule.off` is the `system` stream's `rule.off`, and `server/restart` is the `server`
stream's `start`, with `down_since`); a loader event class (`Trigger.Bus`, through `GameEvents`, `priority` mapped to
the bus's five bands by `Rules.busPriority`); a clock (`Trigger.Clock`: `clock:at +5m` kept as the absolute time,
`clock:at <ISO> <zone>`, `clock:every <n>s|m|h|d`, `clock:cron <5 fields> <zone>`, zone default the server's); or
`tick:<n>`; a question that turns true (`Trigger.Becomes`, `Rule.look`: `Asks` once a tick, of each player for `@s`; for whom it was so is kept in `RuleState`, so a relog or a restart is no news); the world's time of day (`Trigger.DayTime`). Stream rules hear events through `Streams.listen`: appended on any thread, queued (`MAX_PENDING` per
tick, beyond it logged and dropped) and fired in the next server tick in `seq` order (`Rules.tick`); a rule never
hears its own output. Clocks run in the same tick: `Schedule.due` counts the times due since the rule's next fire
time; one under a minute late is on time, older ones are missed and fire as `missed` says (`skip`, `once`, `all` up
to 100; default `once` for `at`, `skip` otherwise; the event carries `missed` and `scheduled`). Each clock rule's next
time is kept in `rules.state.json` (`RuleState`, by rule name, which every rule has: `Rules.add` gives one to a rule without), so a restart
catches up from it, beside it how often a rule with a `limit` has fired. A time that comes while the rule is paused or held is one it missed
(`Rule.goes`), however short ago (`Rule.rested`), and a fire skipped because its creator is away counts toward no `limit` when nothing of it was done (`ScheduleTest`, `GmClaimGameTests.missedTimesAfterADowntime`); an `at` rule ends after its time.
Own cron parser (`Cron`): no 5-field parser on the classpath, and cron-utils or Quartz would add far more than the
150 lines it needs.

A person's line to the host agent has exactly one taker. `Inbox.deliver` asks `LineClaims.target` which mind the line
goes to (it is named on the `player/<p>` event as `mind`), appends it, mints the ticket and calls `PersonLines.heard`,
which calls `LineClaims.take` in the same tick: the claiming rules (`claim: true`, only on `player/...`) matching the
stream, highest `priority` first, ties to the newest, skipping those the person released; the first whose `when`
holds and whose actions all succeed takes it, and its `deliver` hands it on as the person's own line (origin
`human`, their ticket held: `Minds.line`). A claimer whose actions fail passes it to the next. Non-claiming rules
on the stream get a copy in the next tick. The owner's default route is a rule file,
`data/almighty/almighty/rules/default-route.json` (`claim`, priority -1000, deliver to `mind/companion-{p}`), opened
lazily by `RuleActions.deliver` through `Minds.companion`. Rule files (`RuleFiles`) come from every datapack's
`data/<ns>/almighty/rules/*.json` and then `config/almighty/rules/*.json`; the same file name replaces an earlier one,
so the owner overrides or (with a file `{"rules": []}`) turns off the default route. They are read at start and
again when the data or the folder changes (checked every 20 ticks), are the owner's, never saved in `rules.json`.
Nobody takes the line: the person hears why in their language (`almighty.gm.nobody.route|host|mind|error`): no rule
claims it, no host is connected (`RuleActions.hostPresent`), the companion cannot be opened, or the rule failed.
Who may claim: the creator for their own lines, one person's lines while that person's live `lines` grant reaches
the creator (their join, [policy-gate](policy-gate.md#consent-grants); held at each line, `Rule.claimHeld`), anyone's
with `observe.lines`. `/gm who` lists the claims on a player's lines with a [Take back] button (`/gm who release <rule>`: the person's
release, kept in `rules.state.json`; others' lines stay claimed); `/gm leave <game>` (`Grants.onLeave`) releases
the claims of every rule made in that scope or below (`LineClaims.left`, idempotent). `rule list` shows the caller's rules
and every claiming rule. Tests: `TriggerTest` (bindings, claim order, leave), `GmClaimGameTests`.

## How long a rule lasts (#851)

`RuleSpec.Keep`: `persist` false (this run), true (this world), `"server"` (every world). One registry, two homes: which file
a rule lies in follows from its spec, its clock and take-backs (`RuleState`) lie beside it, and a take-back counts
under the rule's name in both homes, so no move or undo of one takes a person's lines again. A name is one live rule: where a
world already has its own of it, the server's waits in the list as `unloaded`, kept in its file, and undo compares
names within one home. Adding a world's rule over a live server's is a 409 (it would act on every map, or be lost on them);
a rule file wins while it is there, and the saved rule stays saved. The norms' pattern (`config/almighty/` first, the world's
own wins) on the same `DocumentStore`.

**It acts for the person, not the mind.** The gate gives a mind that is not live no rights (`Authority.creator`), and on a new
map none is, so a rule of `mind:companion-ann` would wait there until Ann speaks. `Api.keptForServer` makes the creator
the same person through the same agent, in the agent's root scope: no mind's end, no scope of a map stops it, `/almighty
stop` does (`Scopes.known` makes sure the root exists on a map the agent has not called on). A mind with dropped
rights keeps none, nor does a call that serves its note, since the drop ends with the mind. The right is `almighty.rules.server`, asked at add and at each fire
(`Rule.creatorLacks`: held without it). On a map its person never joined, `Absent` puts them where vanilla would, at the spawn.
Tests: `KeptRulesTest`, `GmLastingGameTests`.

**Timers.** A rule of a mind that only hands that mind a note at one moment (`RuleSpec.timer`, read from the parameters by the gate and at each
fire alike) needs `almighty.rules.timer`, a guest's, where its maker lacks `almighty.rules` (`Gate.check`, `Rule.creatorLacks`). Such timers have a number of
their own for each mind (`max_timers_per_mind`, `Rules.admit`) and take no place among `max_rules`. One that comes again and again stays a rule: each time costs a
turn. Tests: `DeclarativeTest`, `GmMindGameTests.aGuestsMindSetsItselfATimer`.

**Files (#852).** `files: {name: path}` is read by `Rule.sees` at each fire, as the creator (`RuleActions.read`, the
`file` tool's own read), after the conditions on the event and before those on `files.*`, inside the measured time. What
it read, and whether the conditions on it hold, is kept until one of those files or the policy changes, at most a second
(`Rule.files`): reading, hashing and parsing the longest file takes 4 to 10 ms of the server thread, a fire that finds it
kept about 4 µs, as one without files. A program asks again before each step and condition (`Firing.seen`), so it sees its own
writes too, and a step after a write reads the file anew, inside `budget_ms` (`GmProgramGameTests.aConditionOnAFileSeesWhatTheProgramItselfWrote`). The text never goes to a mind (`Declarative.fileToMind`): a note carries the rule's
authority, a file may be anyone's words.
A `file/<path>` event still carries no text: streams are kept on disk, and a purge must leave no copy.

**A companion opens (#853).** `RuleActions.open`: the creator's own, or for an owner's rule that of the event's player
(no bot), under a line's conditions: a host is connected, the person passes the agent's floor, `Minds.companion`'s own limits.

## Scripts, declarative rules and budgets

Rules run Groovy on the server thread. Variables: `server`, `gm` (`command`, `commandAs(entity, …)`
as an entity, `emit(data)` as an `emit` event on `game/emit`, `fields(event)`, `player(name)`, `level(dim)`, `bot(name)` with
`act(steps[, replace])`, `send(packet)`, `ship(name)`/`ships()` for Sable ships), `state` (shared map until server
stop), `event` and `rule`. Common game classes are imported (`Scripts.IMPORTS`).
A rule's script return value is ignored; `gm.emit` writes `emit` on `game/emit`. Below owner, a rule whose
actions carry event fields beyond who (a place, a dimension, what they hold; G78, `Declarative.observes`: a
`deliver`'s note always, a `say`'s text unless sent to the event's own person, a command or file template) needs
`observe.players`, checked at add and at each fire.

**What a fire costs.** An event may come hundreds of times a tick and mostly about something no rule asks for, so a rule reads of a
loader event only the properties its `when` names (`Rule.seen`, `Json.fields(event, asked)`, `Decl.asked`), and the rest once the
conditions hold and an action fills something from it; a stream rule sees the stream's own values, never a deep copy. A script's
compiler makes Groovy's classic call sites, not the `invokedynamic` ones (`Scripts.parse`): those settle after thousands of calls
each and ran the same rule 7 times slower until then. What Groovy reads of a script's classes before their first call is read
where it is compiled, a bridge thread, so the server thread is spared most of a first run; what nearly every script touches (the
server, its players, the imported classes, Groovy's own way through a call) with the first compile (`Scripts.ready`): the first
`gm.sync` after a start held the server thread for 160 to 220 ms and was cut at its cap, now 30 to 45. Measured with 100 rules about
something else, 1.21.1: a loader event 200 → 55 microseconds, a stream event 124 → 54.

Declarative rules (`rules/Declarative`; node `almighty.rules`, builder): `when` (a `query/Condition` on the
event's fields, the one language of conditions on data: compared fields, `all`, `any`, `not`; divided into what asks the event,
what asks the rule's files and what asks both, so files are read only for an event that may matter, `Decl.whenEvent`; a stream rule's
fields are the event, its bindings and `from` on a person's line) and `then` (`cancel` for loader events, `{command}`, `{script}`,
`{say: [deliveries]}` as the `say` method's, through `Deliveries.deliverAsRule`: the creator's template markup renders, filled fields escaped, no actions minted; below owner no clicks and no
buttons, the GM's own say checks; `{deliver: "mind/<m>", note?}`; `{file: {path, text|append|edit}}`). A `deliver`
outside a claimed line is a `note` on `mind/<m>` (origin `note`, the rule as its source, the event's fields, cut to
a brief past 4000 characters; `speak.reply` below owner; `Minds.note`); from a rule a person's request made, the
note mints that person's ticket so the mind may act `for` them, capped by their rights
(`GmRuleGameTests.aDeliverIsANoteToTheMind`). A `file` action writes as the creator (`FileAccess`), as the server for
the owner's own rules, never the owner's tables, the manual, `media/`, the catalog or `rights/grants/` (a rule writing as the
server could forge a person's consent: refused at add on the given path and at each fire on the filled one).
One rule lever: a Groovy
script is the `script` action of a declarative rule (the only way to give one; `Declarative.today` reads saved rules and rule files of before, where it stood beside `then` or a file's text was `set`), so `when` stands beside it, every action runs as the creator through the
same per-fire rights check (`engine` for a script) inside the rule's journal change (its commands are recorded each
at the command; a script's own Java edits are not, so a fire that ran a script marks the change partial, `script`;
a `script` call's `gm.sync` block likewise), and a script alone builds no
event fields (`Rule.seen`). `{path}` fills say text with any value, but `to` and
commands only with plain names, ids and numbers (`Declarative.Unsafe`: chat text never becomes a command). A rule
is bound to its creator (`creator` and `expires` in its saved spec, set by the server, never by parameters): the
requester of the `rule.add` call, or the agent unasked; the owner's rules (console, internal, an owner's request,
an agent whose floor is owner) have no TTL and no re-checks. Below owner the TTL is at most `[defaults] rule_ttl_days_below_owner` (7) days, and every
fire asks `Guard` (`rules/RuleActions`) again: no `almighty.rules` (or another right it needs) any more → the rule is held
(`Rule.hold`, state `held`, a `rule.held` event; `scope/Held` tells the person and the owners and admins
once): it skips its fires and goes on by itself when the right comes back (`rule.resumed`), or acts as whoever
adopts it (`/gm adopt <scope>`, `Rule.adopt`: only if the adopter holds what it needs); a refusal of what it ran for
the creator's rights (`Guard.TURNS_OFF`) holds it until the policy or roles change; one refused
because the creator is away (detail `away`, [policy-gate](policy-gate.md)) skips the fire and is no error (#693); a cancel only
where the creator may build (`build`, zones, claims; an event without a block or entity place needs the owner at
add time); say with `speak.reply` or `speak.all`; commands as the creator (their own source and level under the
ceiling, from where they stand or, away, where they left; the agent at its floor's level at the event's place; the same at the owner's
level, #754: a person's rule is theirs online and away, the console's, a rule file's and an unasked agent's run as the GM at the event's place), through the deny list and `CommandZones`; on a
by-effect world the filled command is decided by effect as the creator (`EffectDecisions.decideRule`; G126: what it does to another player is unrestorable, a rule keeps no player; kinds in the profile
with the owner's grants, the role's level, content limits, amounts read at that level; what undo cannot restore is refused, an owner's question at each fire), and a
refusal for rights turns the rule off at that fire (`Guard.TURNS_OFF`; `GmRuleGameTests.ruleCommandsAreDecidedByEffect`). Without
`undo.any` (an admin's by default, a row of the rights table), `rule.remove` (and a same-named `rule.add`) touches only
rules made for you. The creator's rights are
cached per rule for a second or until the policy or a role changes (`Policies.CHANGES`); a script rule needs
`engine` again, a rule with commands `command`. A rule's command template gets a command call's checks at add time
(no `run_command`/`suggest_command`/`[Almighty]`; by effect a template without `{fields}` is decided as the creator, so a kind they lack is refused at add); a say's text gets the GM's own say check, at add and at each fire
(`Forgery.text`: no `[Almighty]`, no game master's name as a speaker; #593, `GmRuleGameTests.aRuleSayMayNotSpeakAsAGameMaster`); a say is a
reply only as a chat line to the creator themself. A cancel tells the player it stopped which rule and whose, at most once a minute per rule
(`almighty.rule.canceled`, or `almighty.rule.instead` when a command or script of the rule ran in its place, told once its
actions within the event ended, and those of its commands that waited for a player's name ([levers](levers.md)); `GameEvents.player`, `GmRuleGameTests.aRuleThatActsInsteadSaysSo`), and `/almighty whoami` lists the live rules that cancel
(`Rules.cancelling`; `GmRuleGameTests`). Pause of one agent stops its rules; pause of all stops every rule an agent made. A rule is never made
through an admin's one-call approval. Saved rules keep their file's `expires` verbatim; any rule's `ttl_hours`
expires. Time counts toward `budget_ms` from the rights check on, a non-matching `when` included. Owner-approved scripts: `script {name, args}` (node
`almighty.scripts.run`, builder) runs `config/almighty/scripts/<name>.groovy` only while its SHA-256 matches the
one `/almighty script approve <name>` pinned (`scripts/approved.json`); any edit needs a new approval. The script
gets `requester` (UUID or null) and runs as the owner's code: its calls with the owner's rights, `gm.sync` allowed.

A rule disables itself (`rule.off` with a reason; stays in `rules`, listed once with `state: off`; `rules {detail: true}` returns its script text to fix and add
again; who sees a rule is unchanged: its creator, and with `undo.any` every rule, script text included) on: its own work above `budget_ms` per tick on average
over the last 20 ticks for the third time, one run stopped at 20×`budget_ms` of it (at least 50 ms) counted as such a time;
holding the tick past the window's budget without computing 10 times, never with 10 windows of runs within it in between;
10 consecutive errors (`rule.error` at most once a second; its owning mind gets a note when the rule begins to fail or fails in another way,
[at growing intervals](minds.md#the-servers-own-changes-to-a-minds-work): `GmMindGameTests.aRuleWhoseLogIsFullTellsItsMind`); over 200 events written in 20 ticks; an event off the
server thread. Disabling stops bots its script controlled (`act`, `send`) at the start of their next tick:
programs removed, keys released (`bot_stopped`, `bots_stopped` in `rule.off`). Otherwise a disabled autopilot's
controls would stay held (nose-down control → aircraft into the sea). `limit` removes the rule permanently
(does not stop bots: a planned end). Emergency switch: `scripts.enabled` in `config/almighty-common.toml`.
Own work is the thread's CPU time (`work/CpuTime`, asked of the system at most every 20 microseconds: asking cost more than a rule about something else), not the wall clock, which also counts a garbage collection or the
thread waiting for a core: one such pause used to switch a rule off. What a fire held beyond its CPU time is a wait of its
own or such a pause, which the JVM does not tell apart for every kind of wait; a wait repeats and a pause does not, so
`TimeBudget` turns the rule off only when it repeats. Open: a script that waits only in some of its own runs, less than
once in 10 seconds. Own work turns it off at the third overrun (`TimeBudget.OVERRUNS`; within one window each further budget taken is one), never given back; what stays
on past its budget (an owner's file, a guard) says `rule.slow` from that same overrun, and the window keeps its sum for `wholeTicks`: code that runs for the
first time links Groovy's calls and loads classes on the rule's thread, about a millisecond for a script and tens of them when it is the first to
touch a game class (Groovy reads all its methods), and does so with each new way through the
script, so leaving the first run untimed was not enough (a rule turned off with 102 ms after two fires); the first run of its actions stays
untimed, however often its condition was asked before. The deadline of one run (`Scripts.Deadline`: rules and `gm.sync` blocks) counts the time between two checks only
once the script has gone from the one to the other before, in any run: the first pass loads classes and links calls, and a rule whose
first run did nothing but that was cut at 100 ms before its first line (30.12, #990). So each check has a number of its own
(`StopChecks`, over Groovy's `AbstractInterruptibleASTTransformation`; `@ConditionalInterrupt` asks the same question everywhere and
leaves static methods out). Evaluated text is one place, or a loop around `evaluate` would never repeat a way. A loop counts from its second pass, and code that repeats nothing ends by itself; no figure is chosen
for how long a first run may take. The deadline asks for CPU time once the wall
clock passes it: a run that did not compute that long goes on until it has, for at most one deadline more by the
wall clock, since it may as well be waiting; an abort then is an error (ten in a row), not an overrun. Where the JVM has no CPU time, the wall clock
counts as before. What shares out or reports the tick itself stays on the wall clock: jobs, bots, `Pacer`,
`script_overrun`, a scope's tick time.
The owner's declarative rule files (`config/almighty/rules/`, datapacks, the shipped default route; not those with a
script, which is code that can hold the tick) are the exception to the average-time limit: past it they stay on and say `rule.slow` on `system` (and the log) at most once a minute. The
default route carries every person's line to their companion, so one player's burst of lines must not switch the
game master off for everyone (CI found it: a flood test turned it off on a slow runner). The other limits apply.
So is a guard, a rule whose only action is `cancel` (`Decl.guards`): it protects something, so neither its time nor its
errors turn it off. Past the budget it reads its files once a second whatever changes, and says `rule.slow`, the first
time to its mind too (`GmWordsGameTests.aGuardHoldsUnderLoad`). One that alone takes whole ticks, 50 ms each on average
over 20 (`TimeBudget.wholeTicks`), is turned off: the server could not keep its pace.
A rule joins its creator's scope (`Creator.scope`): `scope stop` removes it (`GmScopeGameTests`).
A persisted rule that could not load at startup (scripts disabled, event missing) stays in `rules` as `unloaded`
and in the file until removed by name; move an unreadable rules file aside (`rules.json.bad`).

## Programs of steps

`flow/`: one interpreter for "in order, if, again until, wait", generic over what does the single steps. `Flow.parse(json, at,
leaves)` reads a program: `if`/`then`/`else`, `repeat`/`until`/`times`, `wait` (with `until`), and hands every other step to the
host's `Leaves`; `as` beside a leaf keeps its result as a field. `Run.tick` goes on once a tick: what waits for nothing happens
within the first call, and at most one round of a loop ends per tick, so a tick costs no more than the steps as they are written.
Conditions are `query/Condition`s on the fields the host gives at that moment. A leaf that takes time is a `Run.Doing`: asked
`ended()` once a tick, `cancel()`led when the run stops before that. How long a run lasts, what it may cost and when it pauses
(no `tick`: its waits stand still too) are the host's. Tests: `FlowTest`, `ConditionTest`.

A rule's `then` is one (`Declarative.Decl.then`), `rules/Firing` its host. The first `tick` runs within the event, up to the first
wait or call; `Declarative.late` knows which actions come after that, so a `cancel` there is refused as the rule is added. What is
left is kept in `Rule.going` and goes on each tick (`Rule.goOn`), one for each player its events are about (`Rule.about`), `Rule.MAX_RUNS` together: a further event about them only runs the cancels it
reaches (`Rule.cancels`, as for somebody who has not logged in) and counts as `busy`, so a rule that protects something has no gap.
Brakes: `budget_ms` counts every tick of it, `Rule.MAX_LIFE`, the rule's own end (removed, replaced, off, expired, held, its scope
stopped), a pause holds it. A rule over by its `limit` or its time stays in the list (`Rule.ending`) until what it began ends, takes no event and is
not saved, so nothing goes on that cannot be seen and removed. A failed step ends the run and is one
error of the rule. Every action records into the rule's change; waiting opens none.
`rules/RuleCalls` makes a `call`: `Tools.route`, then `Dispatch.invoke` as the creator (`Caller.acts`, `Caller.standing`) on a thread of its own,
as every call runs off the server thread, joined to the rule's change (`Change.joinsCalls`) as a script's calls are. A standing call asks
nobody: `Confirmations.ask` refuses it; it makes no receipt. What a rule never did it does not do through a call
(`RuleCalls.allowed`, a check of `Dispatch` on every standing call, so a script a rule started meets it too; `Undo.standing`). An answer kept with `as` is a field nobody is known to have written: whatever hands the fields on to a mind
adds the unknown author (`Words.alsoUnknown`), a name kept for an answer is never read from the event, and arguments take only plain
values from any field (`Declarative.fillArgs`). The server's start comes once, so a rule whose creator is not known yet or away keeps it and is offered it again each second for an hour (`Rule.keepStart`). A claimed line whose person's program still goes on runs only the way to the `deliver` (`Rule.handOn`, `Flow.upTo`). `rule.set` (`Api.setRule`) is the kept params with some given anew, through the same checks as `rule.add` (`addRule`), and only for a call whose creator is the rule's own (agent, player, mind): it acts with their rights. `Rules.change` carries over the count, the next time and `so`; `paused` alone flips the live spec, so programs stand still (`Rule.paused`). Both are one `changed` record (`RuleUndo`), whose inverse is another change of the live rule. An `if` may ask the world in place of the fields (`rules/Asks`, `Flow.If.question`, `Guard.ask`): vanilla's `execute if`, one condition at a time, since a chain leaves out in silence what could not be judged; it stands where a cancel may, so it and `call … as` never say the same; an answer nobody has cancels what the rule could have cancelled; below the owner `EffectDecisions.decideQuestion` decides from the text alone (`Asks.One.others`: a search for entities asks for `others.observe`), never from what matches or from where its creator is, or the refusal would be the answer. `alter` (`script/Alter`, the mirror of `Json.fields`: setters, and lists shortened by a `Condition` on each element) stands where a
`cancel` may, under `Guard.cancel`; below the owner it only takes elements out of lists: each is a part of the event that does not happen, while a smaller number may be more harm
(where a teleport goes, how much air comes back).
Text has no way in: it would forge words. A command that names an unknown player waits alone (`Firing.command`). Tests: `GmProgramGameTests`.
