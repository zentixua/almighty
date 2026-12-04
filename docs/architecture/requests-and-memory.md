# Requests, leases and memory

Requests and leases for many workers, lease-bound rights, and the GM's memory and privacy.

- Requests and leases (scaling X1, `feed/Requests`): every addressed message (not a GM bot's) joins its player's open
  request with that agent, else opens one at the end of the queue (`GmServer.heard`, from `Inbox.deliver`). A worker
  takes one (`requests.take {lane?, worker?, wait? ≤25}`: first a follow-up to a request this agent and worker hold,
  then the oldest queued one it may take: its own agent's, or one a default-routed message hands over, never a named
  one; only players its trust floor hears) with a lease (128 random bits) and gets the player, newest ticket, `rights`
  (the gate's answer for that ticket), `norms`, flags (`private`) and `context` (below). `requests.heartbeat {lease, seen?}`
  renews it for 60 s (`Requests.LEASE_MS`) and brings follow-ups; its `seen` (sent by the runner after each turn) counts what
  the holder answered at once, so a lease lost before done never makes the next holder answer a follow-up again (G9); `requests.handoff {lease, lane, note}` puts it back in
  another lane with the note; `requests.done {lease, seen?}` closes it, except that a follow-up its holder never
  got (or, with `seen`, the count of messages from the first it answered: one never answered) stays open. A lease not renewed in time ends (`tick` every second): the request goes back at its place (its order), the
  whole request goes to the next holder with `answered` (E0.5: messages from the first that a `say` with the request's
  ticket to its player, up to what the holder's take gave it, or a `done` answered, each marked `answered: true`, saved with the request; the runner answers
  only the rest, and closes at once when nothing is new), `attempts` counts lost leases, `acted` says a call with effects other than `say` succeeded under one of its leases (G129:
  `Dispatch.leaseActed`; saved; cleared by a handoff to another lane or a `done` that leaves follow-ups; the runner
  prefixes its "interrupted" line for it), and calls with the old lease are refused, so
  a killed worker's late reply never reaches the player twice. Queued requests idle for an hour are dropped (the hour restarts when a request is restored at start, G69; a drop
  whose player is offline is told at their next join, `GmServer.tellMissedDrop`, kept in `requests.json` under `untold`
  and bounded by `feed.max_open_requests`, G75; G87: so are a receipt and the GM's reply to a requester who left, the
  newest `feed.kept_lines` (8) per player, the first of them counting what was cut (`almighty.request.kept_cut`, G132), the request's [Undo] group recorded all the same, and `say` answers `kept_for_join`; one whose every message was answered closes quietly instead, and is the
  first to make room at the cap, G49: `RequestsTest.anAnsweredRequestNeverClosedIsClosedQuietly`); at most
  512 open (both owner defaults: `feed.request_idle_minutes`, `feed.max_open_requests`; job bounds `work.jobs_per_*`) (the oldest queued one dropped for a new one; with all 512 leased the new message is); a leased request is
  never dropped, and every drop is told to its player in their language (`almighty.request.dropped.capacity|idle|trimmed`: a request keeps its newest 50 messages, and an unanswered line pushed out is told, G10; a rule's wake with every open request leased is dropped at once, G1,
  `GmServer.tellDrops`, through the notices' throttle; `dropped` by reason in `status.requests`). Open requests are saved to `<world>/almighty/requests.json` (within 200 ms of any change, `Requests.changed`:
  G40, G131, `RequestsTest.aNewRequestIsWrittenWithoutWaitingForTheTick`, `anAnswerIsSavedAtOnce`; at stop; no ticket
  on disk) and restored queued, each message's ticket minted again with its original time and held
  while the request is open (`Tickets.restore`). `requests` in `status`, `/almighty requests` (owner). The `requests.*` methods and
  `memory.search` are read-only for the journal, audit and pause (they change the queue, not the world); node
  `knowledge`. Lease-bound rights (X2, `Dispatch.bindLease`): an agent's call carrying `lease` (other than the
  `requests.*` methods, whose subject it is) acts only as that request's player: `for` is the request's newest
  ticket, which lives as long as the request (a lease may always answer its player with their live rights;
  `Requests.bound` mints one if none lives; `lease` is dropped from the bound call, so a confirmed call runs after done); a `for` naming another player's message is 400 `wrong_requester`; an ended
  lease 409 `lease`, another agent's 403; G39: a `for` (with no lease or another one) naming a message of a request
  another lease holds now is 409 `lease` too, so a turn that lost its lease cannot answer twice by ticket (a queued
  request's ticket still answers; a confirmed call's rerun is the player's own yes; `DispatchTest.aTicketOfARequestAnotherLeaseHoldsIsRefused`);
  the runner hands its sessions the lease, never the ticket, and writes it into every Almighty tool call by a PreToolUse hook (G120, `sessions.with_lease`).

- Memory (`memory/`, the memory study's E′; `Memory` ports its `memstore.py`; `MemoryJson` writes and reads its files: a person's, the shared one and the action log, a damaged one set aside): `<world>/almighty/memory/`
  (`players/<uuid>.json`: transcript of the player's messages and the GM's lines to them; dated
  observations; how many of each, the context's exchanges, the log and the projects are owner settings `[memory]`
  `transcript` 200, `observations` 100, `exchanges` 10, `log` 2000, `projects` 200 (G38, `Memory.Sizes`, read at each
  write, each maximum the stability bound; a server-wide trim is counted in `status` and logged at most hourly,
  `MemoryTest.sizesAreTheOwnersAndTrimsAreCounted`); `shared.json`: agreements (`[memory] agreements_per_player`, 30, their newest kept; only a stability bound of 30×1024 server-wide;
  either eviction logged at most hourly and named in `memory.share`'s and `memory.consolidate`'s `evicted`, G50,
  `MemoryTest.agreementsPerPlayerAreTheOwnersAndEvictionsAreNamed`; a request's context and a search rank others' server-wide ones among the newest 512, G14:
  `MemoryTest.aHundredPlayersKeepThirtyAgreementsEach`), projects; `log.json`: the action log), written on a thread of
  its own at most every 2 s, never on the server thread. Each file loads on its own (#578): a damaged one is moved aside
  as `<name>.damaged-<time>` with a warning and never read again (the loader reads `*.json` only), so the rest loads and
  the next save cannot overwrite it; putting a repaired one back replaces what was written since (no merge). A damaged
  `shared.json` keeps its `next_agreement` when that much reads, otherwise new ids start past any old one (seconds
  since the epoch), so an undo naming an old agreement never hits a new one (`MemoryTest.aDamagedFileLosesOnlyItself`,
  `.aDamagedSharedFileNeverReusesAgreementIds`). Written by: `GmServer.heard` (a message), the `say` listener
  (the requester's transcript, or each player in `to`, at most 8), the action listener (`GmServer.remember`: an
  agent's successful call with effects, not bookkeeping, `requests.*`, `memory.*`, `file`, `role`: who it was for,
  the agent's `summary` or the server's facts, the exact commands, where: `pos`, a build's first point, else the
  requester's last message's place; personal when `memory/Personal` says so: from the effects the call's commands were decided on
  (`EffectDecisions.decided()`, `DecidedCalls`: by change, kept once nothing more can stop the call), each one's targets the requester's own alone and its kinds `self.*` or `chat.reply`), and `memory.consolidate {player, observations ≤20, agreements ≤10 [{text, scope:
  self|players|server, players (names as written, also unseen), secret?}], drop?}`: the harness's background
  consolidator, unasked (never with `for` or `lease`), one writer per player (409 `busy`); node `notes.write`; it
  reads what to write with `memory.backlog {player?}` (unasked, node `notes.write`, players the agent's floor hears:
  without `player` who has lines no consolidation covered; with it those lines, `upto` to pass back to
  `memory.consolidate`, the log, own agreements with ids, the GM's acts, other known names). During a turn
  `memory.share {text, players | everyone}` (with `lease` or `for`, node `notes.write`; the study's `remember_for`)
  records the requester's agreement for others at once: a permission, relay or promise to named players, or a rule
  about their own place or things or an announcement for everyone. Every agreement for others, from `memory.share` or
  `memory.consolidate`, passes `memory/SharedCheck`, rule 0 only (ADR-11, E7.7): a secret request's is never
  shared, not even with the players it names, and stays the requester's own (share answers "kept as this player's own
  agreement (secret request); not shared"; `SharedCheckTest`). What an agreement says (a reason, a personal fact, a
  private nickname, a quote) is the harness's to judge: the study's RU/EN stems are gone; the shipped runner has an
  optional model gate (`agreement_gate`, its README "Privacy"). A request's `context`, in a fixed order: the game
  language ("This player's game is in X: reply in the language of their own words", `Privacy.language` from the
  client's locale, no words read; kept until another locale arrives; also `language` beside take, follow-ups and
  heartbeats), agreements that concern the player (own; `players` naming
  them; of others' `server` ones the 6 most relevant: naming the player, made by a player whose last act was near
  them, sharing words with the message, near-duplicates dropped; secret ones only for their owner), observations, the last 10 exchanges verbatim, what the GM did within 150 blocks,
  the last 8 log entries, 5 related memories (search on the message), the 3 most related projects. `memory.search
  {query, limit?}` (with `lease` or `for`): the player's own transcript, the log as they may see it, agreements that
  concern them, projects; tokens of 3+ letters cut to 5, names with a digit or `_` whole (`Tokens`). Secrecy
  (V7, V23, ADR-11; `Privacy`): the agent's contract parameter, never read from words (E7.7: the stems went after
  spike Q11 measured the model's flag alone at the same 5 of 143 leaks): `secret` (the entry is theirs alone, others
  see one "something private" line per request) or `prank` (the act is seen, its author hidden), set by
  `memory.keep_private {kind}` or `keep_private: none|secret|prank` on `say` and `requests.done` with a lease or
  `for`; none or absent leaves the flag as it is; nothing lowers one; a flag covers the request's acts and projects, a
  prank also hides the author of the player's own acts of the last 30 minutes (a secret looks back no further than its
  request: the study's E3, a public greenhouse hidden by a later secret), and a secret makes their agreements written
  within 30 minutes secret. Others see a command's own text, never the agent's summary of it. `memory.project {name, text}`
  (node `notes.write`): shared multi-day notes; a secret request's is its writer's alone and not overwritten by
  others. What `memory.share`, `memory.project` and `memory.consolidate` write is undone with their change (G7): each write
  lists its inverse in `changes/<id>.memory.json` (`audit/ChangeLists`, the one lever-list mechanism, rules' too), and
  `undo {change}` applies them newest first (`memory {removed, restored, conflicts}`, ids and project names only): an
  added agreement, observation or project goes, a dropped agreement or replaced project comes back (a project written
  since is kept), never less secret than its request has become since; `/gm undo` never picks a memory change
  (`MemoryTest.aChangesMemoryIsUndoneByItsInverse`, `GmRequestsGameTests.aSharedAgreementIsUndoneWithItsChange`). MCP: `events {request: take|heartbeat|handoff|done, lane?, note?, worker?}`, `notes {memory | keep_private |
  project+text | share+players|everyone}`, `lease` on every tool beside `for`; consolidation through `call`. Tests: `RequestsTest`,
  `MemoryTest`, `PrivacyTest`, `DispatchTest.aLeaseBindsTheRequester`, `ToolsTest.requestsAndMemoryFoldIntoExistingTools`;
  GameTest `GmRequestsGameTests`.
