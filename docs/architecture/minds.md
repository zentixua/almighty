# Minds

A mind is one Claude Code session the GM host runs (gm-sessions WP3, contracts C1, C4, C5): its own brief, model,
budget and rights, an inbox stream `mind/<name>`, and a root scope `mind:<name>`. The server keeps the registry and
the deliveries; the host (`mcp/gm/host`, WP6) runs the sessions. Code: `mind/` (`Minds`, `Mind`, `Host`,
`MindMethods`; which mind takes a person's line is the rules', [scripts-and-rules](scripts-and-rules.md)).

## Registry and tokens

- `Minds` keeps the live minds and the 64 newest closed ones in `<world>/almighty/minds.json` (`platform/JsonFile`,
  owner-only file permissions, written whole within a second of a change and at stop). A mind has a name
  (`[a-z0-9_-]{1,48}`, unique among live minds), its opener (a principal: `agent:<a>`, `mind:<m>`, or `route` for the
  default route), the person it was opened for, brief, model (`opus|sonnet|haiku`), effort (`low|medium|high|xhigh|max`; the `mind` tool says to choose both by what the work
  needs), budget, spend, end time,
  delivery (`live` or `batch` every `batch_s`), the scope it was opened in, the host's session id and its live tasks.
- C1: each mind has one bearer token (256 random bits), minted at open, revoked at close. Only its SHA-256 is kept
  (in memory and on disk); `Minds.authenticate` looks the hash up. At a restart every live mind gets a new token: the
  host reads it from `host.minds` or from a `set` item with `token`. The bridge (`Bridge.MindTokens`) maps a mind's
  token to `Caller(host agent, address, null, null, mind)`: the host agent is `[minds] host_agent` (`gm`).
- `mind.open/set/close` and `minds` (the `mind` tool). `open` counts against the opener's `minds.open` row (rights
  table "max" row: guest `[minds] open_guest` 0, member 1, builder 3, admin and owner unlimited; a call `for` a person
  counts that person's minds); past it 429 `limit` naming the row. `set` changes brief, model, effort, budget, end time,
  delivery and drop (drop only grows). Only the opener, the mind itself (close) or a holder of `undo.any` changes or
  closes a mind. `minds` lists what the caller opened (everything for `undo.any`). Close revokes the token, tells each
  person whose line it never read (`almighty.gm.unheard`), sends the host a `close` item and stops `mind:<name>`
  (its rules, jobs, bots and the minds it opened). A mind past its `ttl_hours` closes the same way (`GmServer.tickEnd`).
- Scopes (C2): a mind opened inside a scope is that scope's item (`ScopeHolders`, kind `mind`): stopping the scope
  closes the mind and stops its tree. `/almighty minds` lists them for the owner.

## Rights

A mind's rights are its opener's (`Gate.capped`): the host agent's, or, for a mind an agent X opened, X's as the
table's subject (X's ceiling, floor, its own deny rows and quotas), each person it was opened for capping ceiling and
floor (`capPersons`), minus `drop` (`Gate.MindCap`, `RightsTable.Subject.drop`): a dropped node is missing from the
table for that subject, a 403 with no ask. A mind a mind opens inherits its parent's caps and drops. What a mind made
keeps its rights at each use: a rule's fires (`Declarative.Creator.mind`, from its scope's root) and a button it sent
(`Gate.holds(…, mind)`), nothing once it closed. `mind.open`'s result carries `unasked` (`Gate.unasked`): the role
the new mind acts as with no person's live line, the rights-table nodes it then lacks outside zones, those of them dropped (nobody gives them back), and who can
allow the first of the rest (`who_can_allow {node, who}`), so
its opener briefs it for what it can do (06.12 B4; `GmMindGameTests.aMindsTokenActsWithTheOpenersRightsMinusDrop`). `file:<path>` drops hide the file or folder from the mind
(`FileTree.hide`, WP5): reads 404, lists leave it out. Drop takes rights-table node ids and `file:<path>`.

Powers (#618): what the host enforces beside the bridge, as rows of the same table: `workspace` (the mind's whole
Claude Code runs in a box holding only its own workspace: shell, files, subagents) and `web` (WebSearch, WebFetch and
curl from the owner's IP; outside actions are audited, not undone), both `member` by default, and `engine` (the host
runs a mind unboxed only for a holder, and only when its owner set `isolation = "none"`). No bridge method needs them;
`Gate.powers` computes them like every right of the mind (`Gate.capped`: the opener unasked, at its floor, capped by
the persons it was opened for, minus drop), so they are dropped and capped like any node. A mind lends its box and web
to everyone it serves; a line tells it when the speaker lacks one (`lacks`, below). The name
`companion-<person>` is the default route's alone (`mind.open` refuses it; the route takes only its own).

## Lines, notes and `for` (C4)

- A person's line addressed to the host agent goes to a mind through the rules (gm-sessions WP4: the claiming rule
  of the highest priority, else the owner's default route rule to the person's companion `companion-<name>`, opened
  on first use by `Minds.companion` with the owner's per-person budget `[minds] person_budget_usd` on its
  root, its root serving the person so their `/gm stop` stops it). The line is appended to `mind/<m>` as `type: line,
  origin: human` (its delivery id is `d<seq>`), its ticket held for `[minds] ticket_minutes` (30), and the
  `player/<p>` event names the `mind`. A say to `mind/<m>` and a rule's `deliver` to it are `note`s on its inbox;
  a note from a rule a person's request made carries that person's ticket only when the fire was that person's own
  line (`Minds.noted`; a timer's never renews it). Each line also carries `touching` (`mind/Touching`,
  `GmServer.touching`): the claiming rules on the person's lines (not the owner's route) and the live scopes serving
  them or reached by their live grants (path, owner mind, paused), the receiving mind's own root left out, at most 6
  entries then `{more}`; the host renders it as `in: …` in the envelope, so a mind sees which games run for the
  person without asking (`TouchingTest`, `GmClaimGameTests`, the host's `config.test`).
- `for` on a mind's call names a person: `Dispatch.Binder` resolves it to the ticket of that person's newest line
  delivered to the mind while its hold lives (`Minds.resolveFor`), else 403 `for`, naming who can allow more. A mind's
  call that names nobody while it holds live lines of exactly one person binds to that person's newest ticket
  (`Minds.serving`; the result carries `for: "<name> (default)"`, `Dispatch.FOR_DEFAULT`): the same ticket naming them
  would bind, so nothing widens. Several persons: the call stays unasked and a policy refusal names them
  (`Gate.serving`); `for: null` is the mind acting on its own (kept by `Tools.route`, dropped by the binder before the
  gate). A default-bound call is the person's like a named one (their `/gm stop`, quota, receipts, delivery effects); the
  `for` marker is added to object results only. A mind's own jobs and changes stay its own to `cancel` and `undo` whoever
  they were made for (`ScopePaths.ofMind`), so a lapsed ticket never locks it out of its work. A mind's own rules are its own whatever person they were
  made for (`Api.sameCreator`: listed and removable unasked). Other agents still pass the ticket. The delivery id is stamped on the call's audit and journal entry (`Dispatch.Delivery`,
  `Journal.begin`), and each call with effects is remembered on its delivery (`Minds.effect`, at most 20).

## The host protocol (C5)

`host.poll/minds/session/ack/report/stopped/limit` on `/rpc` only, for the host agent only (a mind or another agent is
refused; no MCP tool reaches them). `host.poll {after, wait ≤55}` returns `{next, items}`: control items first (`open`,
`set`, `close`), then each mind's `stop` items (they pass every hold), then its deliveries unless held. A live
mind's deliveries also wait while a person's line to it came less than `[minds] quiet_s` (3 s; 0: off) ago, at most 4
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
spend_usd, egress?}` keeps the live tasks and adds spend to the mind, its root and the scope it was opened in (spend rolls up
the scope tree); `egress: [{host, allowed, denied}]` (`MindMethods.egress`) is what the mind's box reached outside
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
mind?, detail?}` goes to `system` and shows on the person's status line until an ack or report of that mind (a global
one until any ack), or 30 minutes. `workspace` (#618; `detail`: why no box can be built and the fix) holds no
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

Tests: `MindsTest` (tokens, `for`, drops, redelivery, budget hold, stops, restart), `PowersTest` (powers on
`open`/`host.minds`, `set` on a change, `lacks`, `allow`, the workspace limit), `GateTest.aWithheldPowerSaysWhoCanAllowIt`, `EgressTest`, `GateTest.aMindsPowersAreItsRights`, `DispatchTest.theBinderResolvesAMindsForBeforeTheRequester`,
`TicketsTest`, `StatusTest`, `ToolsTest.mindActionsAreMethods`; GameTests `GmMindGameTests`, `GmStatusGameTests`
(thinking and holds), `GmRuleGameTests.aDeliverIsANoteToTheMind`, `GmClaimGameTests`, `GmScopeGameTests` (`/gm stop` and the
host's confirmation), `GmMindGameTests.aMindsPowersComeFromTheRightsTable` and `egressIsAuditedAndAWorkspaceLimitIsShown`.

What the game masters remember is files (gm-sessions WP5; [documents](documents.md#the-file-tree)); privacy is a
file's `readers`.
