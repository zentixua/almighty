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
(`Gate.holds(…, mind)`), nothing once it closed. `file:<path>` drops hide the file or folder from the mind
(`FileTree.hide`, WP5): reads 404, lists leave it out. Drop takes rights-table node ids and `file:<path>`. The name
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
  delivered to the mind while its hold lives (`Minds.resolveFor`), else 403 `for`, naming who can allow more. Other
  agents still pass the ticket. The delivery id is stamped on the call's audit and journal entry (`Dispatch.Delivery`,
  `Journal.begin`), and each call with effects is remembered on its delivery (`Minds.effect`, at most 20).

## The host protocol (C5)

`host.poll/minds/session/ack/report/stopped/limit` on `/rpc` only, for the host agent only (a mind or another agent is
refused; no MCP tool reaches them). `host.poll {after, wait ≤55}` returns `{next, items}`: control items first (`open`,
`set`, `close`), then each mind's `stop` items (they pass every hold), then its deliveries unless held. Items stay
until the host's cursor passes them; `host.minds` (the host started) sends every unacked delivery again,
`redelivered: true` with its `effects`, and every unconfirmed stop. `host.ack` ends a delivery; `host.report {tasks,
spend_usd}` keeps the live tasks and adds spend to the mind, its root and the scope it was opened in (spend rolls up
the scope tree). Holds: a paused scope (the mind's root or the scope it was opened in), the mind's own budget, a
scope's `budget_usd` with everything below it (`scope open {budget_usd}`; opening again changes it); a budget hold is
written once to `system` as `limit` (reason `budget`, the scope). `host.limit {reason: budget|model_limit|limit|failed,
mind?, detail?}` goes to `system` and shows on the person's status line until an ack or report of that mind (a global
one until any ack), or 30 minutes.

A stop (`scope.stop`, `/gm stop`) of a path inside a mind's tree, by anyone but that mind, is a `stop` item with its
text; the scope's fence holds until the host confirms with `host.stopped` (`Scopes.keepFence`: the person's next
line does not lift it before), then lifts.

## Status line

`Status` reads `Host.waiting(person)`: thinking while the host has their line, `busy · #N` with the reason while a
hold keeps it back (budget, capacity), and plain words when no host took it within the hold. Never silent.

Tests: `MindsTest` (tokens, `for`, drops, redelivery, budget hold, stops, restart), `DispatchTest.theBinderResolvesAMindsForBeforeTheRequester`,
`TicketsTest`, `StatusTest`, `ToolsTest.mindActionsAreMethods`; GameTests `GmMindGameTests`, `GmStatusGameTests`
(thinking and holds), `GmRuleGameTests.aDeliverIsANoteToTheMind`, `GmClaimGameTests`, `GmScopeGameTests` (`/gm stop` and the
host's confirmation).

What the game masters remember is files (gm-sessions WP5; [documents](documents.md#the-file-tree)); privacy is a
file's `readers`.
