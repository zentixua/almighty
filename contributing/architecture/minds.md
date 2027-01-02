# Minds

A mind is one Claude Code session the GM host runs: its own brief, model,
budget and rights, an inbox stream `mind/<name>`, and a root scope `mind:<name>`. The server keeps the registry and
the deliveries; the host (`mcp/gm/host`) runs the sessions. Code: `mind/` (`Minds`, `Mind`, `Host`,
`News`, `MindMethods`; which mind takes a person's line is the rules', [scripts-and-rules](scripts-and-rules.md)).

## Registry and tokens

- `Minds` keeps the live minds and the 64 newest closed ones in `<world>/almighty/minds.json` (`platform/JsonFile`,
  owner-only file permissions, written whole within a second of a change and at stop). A mind has a name
  (`[a-z0-9_-]{1,48}`, unique among live minds), its opener (a principal: `agent:<a>`, `mind:<m>`, or `route` for the
  default route), the person it was opened for, brief, model (any Claude Code alias or id, `Minds.MODEL` checks only the token's shape; empty: the opener's, else
  Claude Code's default; Claude Code refuses an unknown one and the host reports it as `host.limit failed`), effort
  (`low|medium|high|xhigh|max`; the `mind` tool says to choose effort by what the work needs), budget, spend, end time,
  delivery (`live` or `batch` every `batch_s`), the scope it was opened in, the host's session id and its live tasks.
- Tokens: each mind has one bearer token (256 random bits), minted at open, revoked at close. Only its SHA-256 is kept
  (in memory and on disk); `Minds.authenticate` looks the hash up. At a restart every live mind gets a new token: the
  host reads it from `host.minds` or from a `set` item with `token`. `opened` beside it tells the host a mind from an
  earlier one of its name (another world was started while the host was cut off): that one's session is not resumed. The bridge (`Bridge.MindTokens`) maps a mind's
  token to `Caller(host agent, address, null, null, mind)`: the host agent is `[minds] host_agent` (`gm`).
- `mind.open/set/close` and `minds` (the `mind` tool). `open` counts against the opener's `minds.open` row (rights
  table "max" row: guest `[minds] open_guest` 0, member 1, builder 3, admin and owner unlimited; a call `for` a person
  counts that person's minds); past it 429 `limit` naming the row. `set` changes brief, model, effort, budget, end time,
  delivery and drop (drop only grows). `set` is the opener's, and only while everyone who asked for the call is the person the mind
  was opened for (not whom it is recorded as, the weakest): a brief says what is done with that person's rights (#793, `MindMethods.mayChange`). `close` stops
  the mind's tree, so it asks whose that is by the rule of a scope stop (#755): the mind's own and an opening mind's whoever it serves; an agent without a mind
  closes what it opened unasked or for the mind's person, not on another's words (`GmMindGameTests.aHelperIsClosedOnlyForThePersonItWorksFor`). A holder of `undo.any` does both. `minds` lists what the caller opened (everything for `undo.any`). Close revokes the token, tells each
  person whose line it never read (`almighty.gm.unheard`), sends the host a `close` item and stops `mind:<name>`
  (its rules, jobs, bots and the minds it opened). A mind past its `ttl_hours` closes the same way (`GmServer.tickEnd`).
- Scopes: a mind opened inside a scope is that scope's item (`ScopeHolders`, kind `mind`): stopping the scope
  closes the mind and stops its tree. `/almighty minds` lists them for the owner.

## The server's own changes to a mind's work

When a mind's work changes by itself, not in reply to a call, the event's source marks it `unasked: true` beside its
`scope`: `rule.off` (budget, errors in a row, an event flood, an off-thread event), `rule.error` (when a rule begins
to fail or fails in another way; after each note the next waits longer: a minute, ten, up to a day), `work.held` (held
for a lost right; `rule.held` itself stays unmarked, so one hold is one note), `rule.resumed`, a `job` that ended with
no call waiting on it (below), a `bot` the server removed (kicked, its bot minutes spent), a prepared area that gave way (`area.released`), and a guard's first `rule.slow`. One listener on the streams
(`mind/News`) routes each marked event to the live mind whose tree holds its scope, as a note on `mind/<m>`
(`text`, the event under `event`) carrying nobody, and so without the fields the event marks `untrusted`: a failing
rule or job is told by the error's kind and line, never with its text, value or output, and `events` shows those. The text is built from the
event's own fields with no per-type table (`News.said`): the subject (`name`, else the field named after the type's
head; `work.held`, whose head has no field, names its `kind` and `id`), the scope, what happened (`state`, `event` or
the type's tail) and `reason` or `error` with its `line`: "rule chaos-autopilot in … off: 203.8 ms over 20 ticks",
"job 38 in … failed: NullPointerException … (line 5)". Replies to calls and planned ends (`Rule.end`: limit, expiry, a
stop someone asked for) and an owner's file's `rule.slow` carry no mark. A budget hold keeps the mind's deliveries waiting, so it stays
on `system` and the status line. Not marked yet, each a known gap: a held job acting again (its `job` description
shows it), a bot program the server ended, and a bot the mind's own `command` kicked (read as the server's). A
listener's failure is logged and never reaches the source's bookkeeping. A new kind of unasked change only marks its
event (game 07.12: a screen rule turned off for its budget, and its mind still said it ran).

A job that ends unheard tells the mind that started it, so no mind asks for its jobs by the clock. `Jobs.news` decides,
once, as the job leaves the queue:

- A call that waits hears the end itself: no note (`Job.awaited`, counted from the moment the job is submitted; a call
  with `wait: 0` counts until it has answered).
- `failed` and `done` are told. `cancelled` is not: whoever cancelled it knows, and a stop cancels a whole tree. A gap:
  a mind hears nothing when someone else cancels its job.
- The job a call answered with is always told, so a script's own end is, whatever its builds do.
- A crowd is told as one. Of several jobs one call answered with (the pieces of an undo) the last to end speaks for all.
  What a running script starts (`Job.scripted`) is the script's business: it speaks only when it outlives the script and
  the rest. The journal change they share is the call.
- The first failure of a call is told at once, whichever job it is. So a call gives at most three notes: the first
  failure, its own end, and the end of what outlived it.
- What a rule's fire started (`Journal.Change.fires`) is nobody's call: only its failure is told, once per rule change.
- The text names the change beside the job: a mind knows it from the call's answer.
- A gap: a server restart ends every job, and nobody is told (the `job` tool says so).
- A closed mind is not live, so nothing is routed to it.

Tests: `JobsTest.anEndNobodyWaitedForIsNewsOnce`, GameTest `GmMindGameTests.aJobThatEndsUnheardTellsItsMind`.

Agents that are not minds read the same `job` event on `system`. A view or a search is on `system` only when no call
waited for it.

## Rights

One rule (P1): **a mind's call acts for the person who asked for it**, never for everything the mind has read. The server
records who asked; what those people may do is read live at each check, from their rights now.

- Every delivery records whose authority it carries (`Mind.Delivery.by`, `Gate.Actor`): a line its speaker; a note
  its writer (a `say` to the mind: whom the call acts for, or the agent's ticket person, else the agent at its
  floor, `PersonLines.actors`; a rule's `deliver` and `say`: its creator, plus whoever's words the firing event holds,
  `RuleActions.noteBy`; a refused click: the clicker and whoever the button was made for; a confirmation's outcome: whom the asked call
  acted as; the server's own change to the mind's work, or a global setting changed after it, `GlobalChanges.tick`, which quotes no command: nobody). A writer's limits travel with its words (`Gate.Actor.via`, `drop`: another agent's ceiling and floor, a
  writing mind's opener agent and drops). An actor's identity is `(person, via, drop)`; its name is only a label, so
  one person under two name strings (a confirmation's label) is one actor. A note nobody wrote (a timer, the server's own rule) carries nobody: the mind's owner.
- Whose words an event holds is said where the event is made and read in one place (`stream/Words`): `untrusted` lists its
  fields of free text, `@authors` whoever wrote them when that is not the event's own player. A loader event's text
  (`script/Json` marks the properties that hold a string, a given name or an item's data), a death message, what a script
  emits, returns or prints, a command's output, a kick's reason and a file's text have an unknown author,
  `Gate.Actor.FLOOR`; a line on `out/`, `to/` or `mind/` its writer, with the writer's limits. So words handed on through
  a second stream keep their author. Ids, places, numbers and the names of accounts, files and rules are nobody's words.
  `@authors` is the server's record: neither `events` nor a note shows it, and no rule can name it. A note reaches a mind
  only through `Minds.note`, which keeps them on the event too. A string a script emits counts as text even when it reads like an
  id or a number: nothing says where the script had it from (an item's name an anvil gave looks the same). A new kind of event that can hold free text marks it
  (`Words.unknown`, `Words.by`). A type of the game or loader whose `toString()` is only ids and numbers is named in
  `Json.PLAIN` or `GameEvents.plain`; any other counts as text. Tests: `WordsTest`, `GmWordsGameTests`.
- A mind's owner (`Mind.person`) is the principal of the call that opened it (a companion's: the person it serves);
  no person (an agent at its floor opened it): `Gate.Actor.FLOOR`.
- Its current work holds requests side by side (`Mind.work`, `Gate.Request`: a delivery's authority, and whether it is a
  person's line, a note, or a rule's note), never merged. A delivery handed to the host while the mind is idle starts new work; while it is busy (a turn
  runs or a background task lives: `host.report busy`) each handed delivery's request joins
  (`Minds.handed`). The host says idle only after its turns and tasks have ended (`Mind.busy` in the host,
  told after half a second of rest, and for every mind when the host starts); no clock ends work. A note nobody wrote (the server's) adds nobody: while
  nobody asks anything, the work is the owner's own turn.
- A call that names nobody acts for the people who *spoke* to the mind in this work, for all of them at once when
  several did; when nobody spoke, for whoever's note started the work (`Authority.asking`). A note that arrives meanwhile
  informs: it changes nothing (game 29.12: one "for your information" took an owner's rights from five minds).
- What is the mind's own is not something the words that woke it ask for, so they do not bind it (#987; game 30.12: a
  stop announced by an operator's agent, and an owner's rule that read the world, left minds unable to end their own work
  or look at the player they serve). By the target, never by who spoke: a mind ends whatever stands in its own tree
  (`Methods.Trait.ENDS`: a job, rule, bot, area or a helper it opened, never itself, whose inbox holds other people's lines; `scope` stops and pauses always could) with no right
  asked, since the gate lets the call through and the method asks whose the target is (`Gate.requireEnds`; anybody else's
  needs the node, refused exactly as the gate would); and it looks at its owner (`player`, `see`) with the rights of its own
  turn, so a drop of `observe.self` holds. `for` its owner on such a call or on a `file` write or append, when they asked
  nothing, is left out instead of refused (`Gate.ownFor`): the call is still bound by the same people. Making, changing,
  undoing, scripts, commands and any look at others stay bound. A script is code, whatever it calls: a mind woken by a
  stranger ends its work with the tools. Residual: somebody else's words may talk a mind into ending its own work or telling them
  where its owner stands. Tests: `GateTest.whateverWokeItAMindKeepsWhatIsItsOwn`, `GmWordsGameTests.whateverWokeItAMindKeepsItsOwn`.
- `for: "<name>"` picks one person whose own request is in the work (`Authority.request`, by UUID; their own line first, then a
  note they alone bound, then a mixed one); anyone else is 403 `for`, the mind's owner included when they asked nothing in it. A rule's note
  is its maker's standing order: work it starts acts for them, but it is not their asking, so `for` cannot name them by it.
- Every one of a request's actors bounds the call, and so does the mind's owner when a person: it never acts above whoever
  opened it or whom it serves (`Authority.bounded`, `Gate.Rights.with`, `RightsTable.Subject.also`): a kind passes only when
  each of them is allowed it, each amount is the smallest of theirs. It is recorded as one of them (the requester:
  receipts, the journal, quotas, what it makes): the lowest role, a tie going to the newest.
- Whose request a call serves is worked out once, as it starts (`Authority.designate`, the `Dispatch.requester` hook), and
  carried on `Caller.acts` by a script and its calls, a button, a note and a waiting confirmation, so nothing that arrives
  later changes it. A rule, a job, a bot and a helper mind keep the person the call was recorded as, the weakest of those
  who bound it. An admin's yes lends rights to that one call; the mind it opens is the asker's. A click on a button runs
  with that click's ticket (`ChatActions`), and only what whoever the button was made for may.
- The result of every mind call names whom it acted as: `as: "Ann (member)"` (`"Ann (member) with Bob (builder)"` for
  several) (`Dispatch.As`, `Gate.as`), and so does every 403 to a mind (the error's `as` detail); `status` shows it too.
  A refusal for a missing right says in order whose words the work serves, whom the mind works for and which of them lacks it
  (`Authority.because`): "this work serves the words of Ann (owner), then somebody unknown (member); the mind works for Bob
  (owner); somebody unknown lacks it".
  When somebody who asked holds the right the call lacked, the refusal names them and the way (`Authority.narrowed`): `for`,
  or their own companion when the mind works for someone weaker.
- Residual risk, not prevented by code: while a person's own request is in the work, somebody else's words there may
  persuade the model to act on them as that person. The audit, receipts and Undo show it; an agent's `ceiling` and a
  mind's `drop` bound it for everyone. A mind's listing says `read_lines_from: N` when more than one person's lines
  reached it, and `acting_for` lists whom a call that names nobody acts as now.

The mind's ceiling: its opener's (`Authority.rights`): the host agent's, or, for a mind an agent X opened, X's as the
table's subject (X's ceiling, floor, its own deny rows and quotas), minus `drop` (`Gate.MindCap`,
`RightsTable.Subject.drop`): a dropped node is missing from the table for that subject, a 403 with no ask. A mind a
mind opens inherits its parent's ceiling and drops, and its owner is the principal of the call that opened it (a
helper opened by a newcomer's turn is the newcomer's). What a mind made keeps its rights at each use: a rule's fires
(`Declarative.Creator`), a button it sent and what its bots do in the world, nothing once it closed. What a lasting thing may do is said in one place:
it keeps who stands behind it (`policy/Doer`: the agent, the person, the mind, and `via`, the other agents the request came through), and
`Gate.rights(Doer)` works that out at each use, for a rule, a bot's program, a program on a client, a job and what a change summoned, as
`Gate.rights(Caller)` does for a call (`Authority`, both by the same helper, where limits add up). `mind.open`'s result carries `own_turns` (`Gate.ownTurns`): whom its own timer, job and rule turns act as
(`as`), the rights-table nodes they then lack outside zones, those of them dropped (nobody gives them back), and who
can allow the first of the rest (`who_can_allow {node, who}`), so its opener briefs it for what it can do (06.12 B4;
`GmMindGameTests.aMindsTokenActsWithTheOpenersRightsMinusDrop`). `file:<path>` drops hide the file or folder from the
mind (`FileTree.hide`): reads 404, lists leave it out; so is what the
`file` tool hands to a method of its own, `packs/`, `client/`, `rights/roles/`, `rights/lifts/` (`Drops.hold`, `DropsTest`),
what a hidden program reports on `client/<name>` (`ApiStreams`, `RuleActions.reads`) and a hidden file under `media/` in the mind's own programs (`FileTree.served`; `GmClientGameTests.aDroppedProgramIsHiddenWithItsStream`);
the norms still reach a mind that dropped `norms.md`, since they bind it;
a drop of `catalog/` hides nothing and is refused. Drop takes rights-table node ids, effect kinds and `file:<path>`.
A dropped effect kind (`Kinds.DROPPABLE`: all but words and looks, which go by their nodes) is refused before anything else is asked,
so no role, grant, consent or yes gives it back, the owner's own request through that mind neither (`EffectDecisions.undropped`:
commands, functions, builds and their entities, rules at adding and at each fire, chat buttons, a bot's acts, commands and items, what a
summoned mob does to others). What is not read before it runs may do any kind, so with it go `engine`, `scripts.run`, `packs.write` and `mods` (a pack's
function, a mod's unknown command), laid structures, blocks with data of their own, command blocks and spawners, and unreadable data (`EffectDecisions.UNREAD`), a rule that
gives events values, and a redo. The lines of a call are read again each at its turn. What it summoned stays bound after it
closed (`dropped` of the change, `SummonedDamage`); on the words of a mind kept from more than itself, a mind makes no rule, button or
bot program, and one it opens is kept from the same (`GmMindGameTests.aMindKeptFromAKindDoesItNoWay`). Words that came through other agents (`Gate.Actor.via`) are
refused nothing for it: whatever is made on them keeps those agents (`PersonLines.limits`, `Mind.via`, `Creator.via`, `Journal.bounds`, over a restart too; the calling agent among them where the thing names another as its own, as a rule of a mind another agent opened does), each of
which bounds it with its ceiling and floor; a change of a rule adds those of the words that changed it. Only a mind's brief, which would not say whose words it is on, is
written by nobody who may less than the mind or is kept from something it is not (`MindMethods.instructs`): the way is a note, which does (`GmMindGameTests.theLimitsOfARequestGoWithWhatIsMade`).

Powers (#618): what the host enforces beside the bridge, as rows of the same table: `workspace` (the mind's whole
Claude Code runs in a box holding only its own workspace: shell, files, subagents) and `web` (WebSearch, WebFetch and
curl from the owner's IP; outside actions are audited, not undone), both `member` by default, and `engine` (the host
runs a mind unboxed only for a holder, and only when its owner set `isolation = "none"`). No bridge method needs them;
`Gate.powers` computes them like every right of the mind (its owner's rights under the opener's ceiling, minus drop),
so they are dropped and capped like any node. A mind lends its box and web
to everyone it serves; a line tells it when the speaker lacks one (`lacks`, below). The name
`companion-<person>` is the default route's alone (`mind.open` refuses it; the route takes only its own).

## Lines and notes

- A person's line addressed to the host agent goes to a mind through the rules (the claiming rule
  of the highest priority, else the owner's default route rule to the person's companion `companion-<name>`, opened
  on first use by `Minds.companion`; a companion is one person's, by UUID: `Minds.companionOf` finds theirs whatever they
  were called when it opened, and names it `companion-<uuid>` while somebody else's has the name (#794); opened with the owner's per-person budget `[minds] person_budget_usd` on its
  root, its root serving the person so their `/gm stop` stops it). The line is appended to `mind/<m>` as `type: line,
  origin: human` (its delivery id is `d<seq>`; its ticket only keys the line's receipts, `Minds.lineTicket`), and the
  `player/<p>` event names the `mind`. A say to `mind/<m>` and a rule's `deliver` to it are `note`s on its inbox,
  each carrying its writer (Rights, above). Each line also carries `touching` (`mind/Touching`,
  `PersonLines.touching`): the claiming rules on the person's lines (not the owner's route) and the live scopes serving
  them or reached by their live grants (path, owner mind, paused), the receiving mind's own root left out, at most 6
  entries then `{more}`. It names games, not their fragments: a scope the server made by itself (a subagent's, a
  `for-<name>` child) is told as the nearest opened scope above it (`Scopes.opened`), a scope below another entry is
  left out, and so is a bare mind when a game of it is named; one whose paused state differs is told by itself (game 29.12:
  1,807 of 2,008 entries were `for-` children, each under another parent);
  the host renders it as `in: …` in the envelope, so a mind sees which games run for the
  person without asking (`TouchingTest`, `ScopesTest`, `GmClaimGameTests`, the host's `config.test`).
- Each line carries where its person stood and what was under their crosshair as it came (`PersonLines.place`: `dimension`,
  `x`, `y`, `z`, `looking_at`, the same `Observe.crosshair` as `status {player}`; an entity with the `scope` of the bot
  or of the change that summoned it). Only what the mind could read by its own call: nothing without `observe.self` for
  that person (a mind's drop counts), no other player without `observe.players` (as `see`), no scope
  without `observe.world`. The host renders `at …` and `looking at …`; a
  mob's name never enters the head, since a player wrote it. A block's scope is not told: the journal's index knows
  a change's chunks, not its blocks. A spoken line has the place and look of the moment its text arrived
  (`GmClaimGameTests.aLineSaysWhereItsPersonStandsAndLooks`).
- A mind's own jobs and changes stay its own to `cancel` and `undo` whoever they were made for
  (`ScopePaths.ofMind`). A mind's own rules are its own whatever person they were made for (`Api.sameCreator`). The
  delivery a call serves (the principal's newest handed delivery, `Minds.deliveryOf`) is stamped on the call's audit
  and journal entry (`Dispatch.Delivery`, `Journal.begin`), and each call with effects is remembered on it
  from its beginning (`MindWiring.began`, `Minds.began`, at most 20): a redelivery names those that ended and, with their jobs,
  those that still run (a call is over with its change: when it and every job of it have ended). Only a call that ended in an error is left out
  (refused, waiting for a yes, failed; a job of it that goes on keeps it); a script that does not compile, a job that failed and
  one a stop cancelled are named without their outcome, which `job` and the journal tell. Past the bound the oldest that ended
  give way and are counted; what a script calls belongs to the script. After a restart of the server, whose jobs are gone, a call that had not ended
  at the last save is named as not known to have ended. Other agents still pass a line's ticket as `for`.

## The installed host

The mod starts the host that is installed and ends it with the server; what the two know of each other is in
[harness](harness.md), "The installed host and the mod that starts it".

- `HostRunner`: one thread that looks every 500 ms and no server work: finds `host.json`, starts it, notes what it starts (a host
  that is killed leaves its Claude Code running), starts it again. Whether it is connected it reads from `Host.seenAt`; calls
  from before its own child started are not its child's. One that connects without being started here is a service: from then on
  nothing is started in this run, even after it leaves, as it comes back by itself. `GmServer.stop` closes the host's input, `GmServer.stopped`
  waits for its end, so the save of the world lies between and two worlds never have a host at once.
- `HostStatus`: what people are told. `/almighty minds` and the console have it in English like their other lines. An owner's client gets
  `host {state, detail}` (`UiProtocol.host`) after its hello and at every change; only `missing` opens the window (`client/HostScreen`),
  the rest changes one that is open. It is sent by `server.execute`, never at a tick: the window pauses a single-player game, which then runs no ticks.
  No window and no line where an agent app plays: an agent with a token of its own, or a call with the host agent's.
- While an installed host is on its way a person's line is taken and kept (`RuleActions.hostPresent`). Where none is installed, what someone alone
  says in chat is not answered with "nobody is listening"; `/gm` is.
- `policy/InstallAnswers`: the installer's two answers, taken in when `policy.toml` is first written.
- Tests: `HostRunnerTest` (a program of the test's own as the host), `HostStatusTest`, `InstallAnswersTest`, `BridgeStartTest`; on a real client
  `WorldTests`: the window, and worlds B, A, B with a host each.

## The host protocol

`host.poll/minds/session/ack/report/stopped/limit` on `/rpc` only, for the host agent only (a mind or another agent is
refused; no MCP tool reaches them). `host.poll {after, wait ≤55}` returns `{next, items}`: control items first (`open`,
`set`, `close`), then each mind's `stop` items (they pass every hold), then its deliveries unless held. A live
mind's deliveries also wait while a person's line to it came less than `[minds] quiet_s` (default 0: off) ago, at most 4
windows from the first (`Host.gathering`): lines a person sends in quick succession (a thought typed as several
256-character lines) go out in one poll, and the host hands one person's adjacent lines over as one message, one turn
(each line its own envelope, text unchanged). Items stay
until the host's cursor passes them; `host.minds` (the host started) sends every unacked delivery again,
`redelivered: true` with its `effects`, and every unconfirmed stop. `host.ack {delivery, also?, reply?}` ends a
delivery and the lines handed over with it (`also`, at most 64); the person is answered once for all of them. A person's line that its turn left with nothing for them (no `say` of the mind
reached them once the host had the line, `Minds.spoke`, whatever its `for`; no call made for it, empty `effects`) is answered all the same (`Host.Unanswered`, `MindMethods.reply`): the host's `reply` (the
turn's last text) goes to the person as the mind's own `say` `for` them through `Dispatch.invoke`, as a plain-text
component cut at `MAX_REPLY`; with no reply, or one the gate refuses, the person reads `almighty.gm.unanswered`. A line
never ends in silence, whatever path the model took (#618 live: a refusal written as text); `host.report {tasks,
spend_usd, busy, egress?}` keeps the live tasks (`/gm who` shows their descriptions to a person whose work alone the mind does, and to the others it serves only that it works: `Minds.doing`) and adds spend to the mind, its root and the scope it was opened in (spend rolls up
the scope tree); `busy` (a turn runs or a task lives; default: tasks are live) is the host's word on whether the
mind's work goes on (P1, Rights above) and lifts a limit without a named end; a task without `busy` is work that waits
to go on (the host's `waits-to-go-on`): it keeps whom the work acts for and lifts nothing; `egress: [{host, allowed, denied}]` (`MindMethods.egress`) is what the mind's box reached outside
since the last report, written after the tasks and spend as one audit entry of the mind (`Audit.egress`: method
`egress`, destinations summarised in `params`, `undoable: none`). It never sinks a report: at most 64 entries, a host
of at most 255 characters, counts whole from 0; an entry whose host cannot be shown and every entry past the bound fold
into one `other` entry with the counts summed (a refused report would leave every budget cap unheld).

Powers on the wire (#618): every `open` item and every mind `host.minds` lists carries `powers: string[]`, the subset of
`["workspace", "web", "engine"]` the mind holds now (`Minds.info`). When they change while it lives, the host gets a
`set` item `{mind, powers, allow}`: at once for a `mind.set` drop, and within `Host.POWERS_MS` (2 s) of anything else that
moves them (a rights-table edit or reload, a role or permission change of its opener or a capping person), since each
poll compares them (`Host.powers`); a mind loaded from disk was never told, so the first poll after a restart sends its
`set` too. Beside `powers` goes `allow: {power: sentence}`, for each power the mind lacks who can give it, the
last sentence a refused call would carry (`Gate.canAllow`, `OwnerAsks.canAllow`; a dropped power gets the drop
refusal's own words, `Gate.DROPPED`: nobody can give it back; principle 4, a refusal says who can
allow it; the host puts it in the mind's instruction). A person's `line` item carries `lacks?: string[]`: those of the
mind's `workspace` and `web` the speaking person does not hold themself (`Gate.personHolds`: their own request through
the host agent), with `allow` for them (`Gate.canAllowPerson`: owners and admins online, never the person), absent when
none and on notes, kept on a redelivery; the mind treats it like `for` and says who can allow it. Holds: a paused scope (the mind's root or the scope it was opened in), the mind's own budget, a
scope's `budget_usd` with everything below it (`scope open {budget_usd}`; opening again changes it); a budget hold is
written once to `system` as `limit` (reason `budget`, the scope). `host.limit {reason: budget|model_limit|limit|failed|workspace,
mind?, detail?, until?}` goes to `system` and shows on the person's status line until an ack of that mind (a global one
until any ack), a busy report of it (a turn or task runs again; an idle report, sent after a turn the provider refused
and every minute for egress, lifts nothing: game 08.12), or its end: `until` (epoch ms, capped at 8 days) when the host
names it (the provider's reset, the hourly budget's free time), else 30 minutes. A busy report lifts a named hold only
once its end has passed. A hold with an end more than a minute away (`Status.HOLD_MS`, no setting: a provider's per-minute limits end within it) is also told once in chat to each person
whose line waits, with how long (`Status.tellHeld`, `almighty.status.held*`). `workspace` (#618; `detail`: why no box can be built and the fix) holds no
line, since the minds keep the bridge: it shows in `/almighty minds` (globally in the header, per mind as
`workspace_limit` in the listing), and the mind reads it in its first note (the host's). It stays until the host
clears it, `host.limit {reason: workspace}` with an empty or no `detail` for the same mind or none (told on `system`
as `cleared`), or, for one mind, that mind closes. It is kept in memory only, and `host.minds` does not clear it: the
host sends it again after every gap or restart.

A stop (`scope.stop`, `/gm stop`) of a path inside a mind's tree, by anyone but that mind, is a `stop` item with its
text; the scope's fence holds until the host confirms with `host.stopped` (`Scopes.keepFence`: the person's next
line does not lift it before), then lifts.

## Status line

`Status` reads `Host.waiting(person)`: thinking while the host has their line, `busy · #N` with the reason while a
hold keeps it back (budget, capacity), and plain words when no host took it within the hold. Never silent.

Tests: `SavedMindsTest` (`minds.json` and `scopes.json` of the released version), `MindsTest` (tokens, `for`, drops, redelivery, budget hold, stops, restart), `PowersTest` (powers on
`open`/`host.minds`, `set` on a change, `lacks`, `allow`, the workspace limit), `GateTest.aWithheldPowerSaysWhoCanAllowIt`, `EgressTest`, `GateTest.aMindsPowersAreItsRights`, `DispatchTest.theBinderResolvesAMindsForBeforeTheRequester`,
`TicketsTest`, `StatusTest`, `ToolsTest.mindActionsAreMethods`; GameTests `GmMindGameTests`, `GmStatusGameTests`
(thinking and holds), `GmRuleGameTests.aDeliverIsANoteToTheMind`, `GmClaimGameTests`, `GmScopeGameTests` (`/gm stop` and the
host's confirmation), `GmMindGameTests.aMindsPowersComeFromTheRightsTable` and `egressIsAuditedAndAWorkspaceLimitIsShown`.

What the game masters remember is files ([documents](documents.md#the-file-tree)); privacy is a
file's `readers`.
