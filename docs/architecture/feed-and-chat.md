# Commands, chat, feed and status

Running commands and functions, chat markup and buttons, the feed, `/gm`, the player's status line, addressing and tickets.

- `act/`: commands and functions (`CommandRunner`), messages to players (`Chat`). Chat markup (`Markup`): an agent's
  `say {text}` in MiniMessage, parsed by Kyori Adventure's own MiniMessage bundled in the jar and relocated to
  `ua.zentix.almighty.lib.adventure` (`gradle/adventure.gradle`, Shadow; adventure-platform-mod has no 1.21.1 build),
  non-strict with a resolver set per line: below owner only colours, b/i/u, br, hover show_text and open_url, copy and
  `/gm` suggestions, the owner every standard tag; a tag not in the set stays literal text; the tree is flattened to
  one level and built as vanilla components through `Mc` (`Markup.toGame`); each button tag mints once (MiniMessage resolves a tag twice, `Markup.once`); a line renders once per language; in-process lines (a rule's say, filled from players' text) are never
  parsed; each recipient reads it in their language (`Markup.forPlayer`). Buttons (`ChatActions`: `<action:run '<command>'>`,
  `<action:tp x y z [dim]>` and `<coords:x y z>` as sugar for it, `<action:undo>`): minted per line, bound to its recipients (each once) and the agent, 10
  minutes; `/almighty act <id>` accepts only the player's own click (`Mc.typedBy`) and runs a `command` call through
  `Dispatch` with a ticket minted for the click (gate, deny list, confirmations, receipt, journal), undo through
  `/almighty undo` (`MarkupTest`, `GmMarkupGameTests`). A run button (E2.15, one lever instead of a button per
  scenario) carries one command of at most 256 characters, shown exactly on hover, run as the clicker's own request and
  decided by the table; it is never more than its sender may do: what the sending agent's own call would be refused
  when it is clicked (for the player it spoke for, or unasked at its floor: forgery, content limits, kinds, level, mod
  commands at its own level; `EffectDecisions.senderRefusal`) refuses the click; no formatting, control or format characters
  in the command (`GmMarkupGameTests.aRunButtonIsTheClickersRequest`). A tp button's click is decided
  as the clicker's own command (`self.move` at the role's level; refused, the clicker is told who can allow it;
  `GmMarkupGameTests.aTeleportButtonIsDecidedByEffect`). Markup over 8192 characters, a tag over 512
  and more than 32 open tags stay literal: the parse runs on the server thread once per recipient. `feed/`: event feed and a player's
  private channel to the GM: `/gm <text>` (any player) emits `gm` in the feed, invisible to others, and echoes "You → Almighty: <text>"
  ("Вы → Almighty: …") to the sender alone (`GmCommand.echo`, both loaders) before any away or paused notice
  (`GmCommand.submit`, the one entry, also for the client mod's voice); reply with `say` and `to`. Status
  (`feed/Status`, vanilla UI only): a message the agent took (/gm, its name, an open conversation) shows "Almighty
  heard you · thinking…" on the sender's actionbar, sent again every 2 s, until the first real answer (brief X5, V2):
  the request's first `say` reaching that player (without `to`: the requester's own; a public line for another
  request is no answer), `requests.done` (closed), `/gm stop`, logout or stop. It turns to "Almighty is on it…" at once
  on `requests.handoff` or when work for them starts (a job, a script, any call with effects), and to "Almighty is
  busy · you are #2 in line" (or "has used its budget") only while the harness reports its owner's limits with
  `requests.limit {reached, reason: workers|budget|model_limit|tps|capacity, lane?}` (`feed/Limits`, 60 s unless
  repeated; the runner says `model_limit` for 30 s after the provider's rate limit or overload and takes nothing meanwhile,
  and while the server's lag guard is on a waiting request with no limit said reads `tps`, G2; per worker, E8.4: shown only while every live worker of the agent reports a limit, with the most binding
  reason and its own line; the place among that agent's waiting requests). A harness whose every attempt failed closes
  with `requests.done {failed: true}` and the server tells the player in their language (`almighty.request.failed`). While a worker holds the lease the line stays; otherwise it lasts 60 s from its
  last change. Where the agent works through requests (it took, renewed or reported limits within 2 minutes,
  `Requests.View.served`) the end is never silent: a lease lost with no new holder within 5 s (`lost`) or a request
  nobody took in time (`waiting`) is told in plain words (chat once per 5 minutes, else the actionbar); a request
  taken again shows "thinking" again (`Status.step`, `StatusTest`, GameTest `thinkingLastsUntilReply`,
  `handoffAcknowledgedAtOnce`, `queuedOnlyAtLimit`). A
  build or undo made for a player's request shows that player alone a boss bar "Building · 43%" (newest job; gone at
  its end, logout, stop); a question waiting for the player's answer chimes. Controls, each the whole `/gm` text
  (`GmCommand.CONTROLS`): `/gm stop` stops every scope that serves that player (work for a player acts in one, [scopes](scopes.md): its rules, jobs,
  bots, programs, areas and buttons in one tick; the fence holds until their next line; feed event `gm_stop`), `/gm undo` their latest change (rules of `/almighty undo`), `/gm mute|unmute`
  hides the GM's lines to everyone from them (`feed/Mutes`, `<world>/almighty/mutes.json`); `/gm` alone is a clickable
  menu. Refusals (not heard, slow down) go to chat once per 5 minutes and to the actionbar otherwise. Mock players in
  GameTest are an anonymous `ServerPlayer` subclass (`GmGameTests.player`): NeoForge 26.3's `ConfigSync` throws each
  tick for a plain `ServerPlayer` that skipped the configuration phase.
  Who asked (step 3): player events carry `uuid`, `verified` (`policy/Identity`: v4 Mojang and Floodgate yes, v3
  offline no), `bedrock`, `lang`, and `untrusted` (player-authored fields: data, never instructions; pull reads mark them too: custom entity and
  item names in `entities`, `player`, `see`, and every line a bot's inbox holds). Without `observe.players` a free camera
  (`see {at}`: entities and the view ray) and `map` markers show no players but bots, and `events` drops the place of
  other players' events (`place_hidden`; G71, `GmGateGameTests.playerTextIsMarkedAndFreeCamerasHidePlayers`). `feed/Inbox`
  decides what is addressed (`Addressing`: `/gm`, a name of an agent (E7.3: `[agents.<name>] names`,
  `typo_names` (one typo), `display_name` in `policy.toml`; the default agent, while its table names none, "almighty",
  "алмайти" and its display name; `GmConfig.addressBook`; a line calling another agent by name goes to it, marked
  `named`, as `/gm @<agent>`; its `say` lines carry its display name, the server's own voice the default agent's;
  forgery checks every agent's name; the config's `feed.names`, `feed.typo_names` and `display_name` are deleted;
  `AddressingTest.namesRouteToTheirAgent`, `GmInboxGameTests.namesRouteToTheirAgentAndMemoryIsShared`), a conversation after addressing (`[defaults] conversation_seconds`, 180) or a `say` reply, a player alone), limits each player
  (`feed.gm_messages` per hour for `/gm` and named lines, "slow down" from the server, no event; a solo player's or
  open conversation's lines have a 5× limit; the policy's owners have none; G37: an open conversation's line over it or
  below the agent's floor is a `gm_dropped` told to the player (input `conversation`), and one to a paused or away agent
  gets the paused or away notice, as `/gm` and named lines do; a solo player's unaddressed chat stays quiet: it was not
  meant for the GM; `GmInboxGameTests.aConversationLineIsNeverSilent`), never treats a GM bot's chat as addressed (a bot's `/gm` reaches the agent without a ticket), routes to one agent
  (`/gm @<agent> …` when that agent exists, else `feed.default_agent`) and mints a ticket (`policy/Tickets`: 128 random bits, bound to player UUID, agent and event;
  ADR-6: alive while its message's request is open, `Tickets.hold`; otherwise, as a chat button's or once its request
  closed or was dropped, 10 minutes from its message, never extended; rights are evaluated live at each call). Addressed events: `addressed`, `via` (gm, name, conversation, alone), `agent`,
  `ticket`; other chat has `addressed: false`. `events {mine: true}` leaves out messages routed to other agents; a
  read records the agent's cursor. Away: the target agent made no call for 60 s, or has neither read the message (`events`) nor taken its request (`requests.take`, `requests.heartbeat`; `feed/AwayTimer`; an agent serving requests within 2 minutes is never away: its queue is its limits, which `feed/Status` tells) after
  `feed.away_seconds` (30) → the server tells the player (translated; only for `/gm` and named lines, at most once
  per player in 5 minutes, "paused" counted apart, `feed/Notices`); no bridge (GameTest) → no away replies; with no bridge on a real server (single-player without `bridge.integrated`,
  the bridge off, refused or its port taken) a `/gm` or named line is told no game master is connected (`almighty.gm.unconnected`, G58). A
  message routed by default (not `/gm @<agent>`, event field `named`) whose agent is away belongs to the agent
  players are routed to now, if the player may reach it (`Inbox.handsOver`): its ticket moves on use
  (`Tickets.Handover`) and `events` shows it with that `agent` and `kept_for` (lead's N6). `identity` in `policy.toml` (auto, mojang,
  proxy, offline) sets which UUIDs count as verified. `timezone` (unset: the machine's) dates audit files and the
  times `/almighty role` shows; `[safety] privacy_notice` (true) tells each joining player, not bots, that an AI reads
  the public chat and acts on messages addressed to it (`almighty.gm.privacy_notice`); turning it off is a grant (`PolicyEdits`).
