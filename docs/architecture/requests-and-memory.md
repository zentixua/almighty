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
  while the request is open (`Tickets.restore`). `requests` in `status`, `/almighty requests` (owner). The `requests.*` methods are read-only for the journal, audit and pause (they change the queue, not the world); node
  `knowledge`. Lease-bound rights (X2, `Dispatch.bindLease`): an agent's call carrying `lease` (other than the
  `requests.*` methods, whose subject it is) acts only as that request's player: `for` is the request's newest
  ticket, which lives as long as the request (a lease may always answer its player with their live rights;
  `Requests.bound` mints one if none lives; `lease` is dropped from the bound call, so a confirmed call runs after done); a `for` naming another player's message is 400 `wrong_requester`; an ended
  lease 409 `lease`, another agent's 403; G39: a `for` (with no lease or another one) naming a message of a request
  another lease holds now is 409 `lease` too, so a turn that lost its lease cannot answer twice by ticket (a queued
  request's ticket still answers; a confirmed call's rerun is the player's own yes; `DispatchTest.aTicketOfARequestAnotherLeaseHoldsIsRefused`);
  the runner hands its sessions the lease, never the ticket, and writes it into every Almighty tool call by a PreToolUse hook (G120, `sessions.with_lease`).

- What the game masters remember is files (gm-sessions WP5; [documents](documents.md#the-file-tree)): the
  server keeps no memory, transcript, agreements, privacy flags or log of its own. A request's `context` is only who
  and where (`Player`, `Where`) and a pointer to `file {action: "list", path: "memory/<player>/"}`; `language` beside
  take, follow-ups and heartbeats comes from the online player's client locale (`GmMessages.languageName`, no words
  read). What a holder said to the request's player (`say` with its ticket reaching them) joins the request's
  `notes` as `you: <text>` (newest 10, saved with the request), so a holder after a lost lease continues from what was
  already said (S4; `Requests.answered(ticket, to, text)`, `RequestsTest.whatWasSaidComesWithTheNextTake`,
  `GmRequestsGameTests.aTakenOverRequestCarriesWhatWasSaid`). Privacy is a file's `readers`, never a request flag
  (`keep_private`, `secret`, `prank` and `memory.*` are gone). MCP: `events {request: take|heartbeat|handoff|done,
  lane?, note?, worker?}`, `lease` on every tool beside `for`. Tests: `RequestsTest`,
  `DispatchTest.aLeaseBindsTheRequester`, `ToolsTest.requestsFoldIntoExistingTools`; GameTest `GmRequestsGameTests`.
