# Commands, chat, streams and status

Running commands and functions, chat markup and buttons, streams and deliveries, `/gm`, the player's status line, addressing and tickets.

- `act/`: commands and functions (`CommandRunner`), messages to players (`Chat`). Chat markup (`Markup`): an agent's
  `say {text}` in MiniMessage, parsed by Kyori Adventure's own MiniMessage bundled in the jar and relocated to
  `ua.zentix.almighty.lib.adventure` (`gradle/adventure.gradle`, Shadow; adventure-platform-mod has no 1.21.1 build),
  non-strict with a resolver set per line: below owner only colours, b/i/u, br, hover show_text and open_url, copy and
  `/gm` suggestions, the owner every standard tag; a tag not in the set stays literal text; the tree is flattened to
  one level and built as vanilla components through `Mc` (`Markup.toGame`); each button tag mints once (MiniMessage resolves a tag twice, `Markup.once`); a line renders once per language; in-process lines are never parsed, except a rule's say to people: its creator's template renders with the creator's rights while each filled field value is escaped (`Declarative.fillText`, `Markup.line` with `rule`; it mints no actions, an untagged line is shown unescaped);
  each recipient reads it in their language (`Markup.Line.forPlayer`). Buttons (`ChatActions`): a delivery's
  `buttons: [{label, call: {tool, args}, ttl_minutes}]` and the sugar tags `<action:tp x y z [dim]>`, `<coords:x y z>`
  and `<action:undo>`; minted once per line, bound to its recipients (each once) and the sender, `ttl_minutes` (default
  60, 0.1 to 10080); `/almighty act <id>` accepts only the player's own click (`Mc.typedBy`). A call button is routed
  when said (`Tools.route`, as the MCP endpoint: a wrong call is the sender's 400; the sender's `for` is
  dropped) and runs through `Dispatch` as the clicker's own request with a ticket minted for the click (gate, deny list,
  confirmations, receipt, journal), decided by the table; it is never more than its sender may do
  (`ChatActions.asSender`): a command or function is refused when the sending agent's own call would be (for the
  player it spoke for, or unasked at its floor, with the rights that call would have: forgery, content limits, kinds, level, mod commands at its own level;
  `EffectDecisions.asSender`), and, for a clicker above the sender, by the whole path such a call takes (`EffectDecisions.admit`, the one place for a
  command call, a function's line and this: places, others' held boxes, the sender's quotas: what it takes is fixed there and taken from them, once, when the click's own call is let through, `Charges.Bill`; `GmMarkupGameTests.aButtonsCommandMeetsAllItsSendersOwnWould`), read on the very lines that run (`Confirmations.commands`; a line that cannot be read is refused to a clicker above the
  sender; `GmMarkupGameTests.aButtonsLinesAreTheSendersToo`), any other tool when the sender lacks its node. Where whoever clicks may do more than the
  sender, a call that is no command only sets off the sender's own call, with the sender's rights as they are at the click (`ChatActions.sendersOwn`): they could make it without the click, so nobody gains by it, and
  every check of their own call holds (quotas, ownership, the server's own words, questions, undo). What it makes is theirs; the audit has a `click` with who clicked (outcome `clicked`) just before it, and the clicker
  a receipt without [Undo], or that it waits while the sender's person is asked. Only a grant stays the clicker's own word (`policy/Grants`). `GmMarkupGameTests.aStrongerClickSetsOffTheSendersOwnCall`. More or less is told by role: with the same role on both
  sides and different rights in it (a permission plugin), the call is the clicker's, and the sender needs the call's node. A click that runs is the clicker's
  line on `player/<p>` (type `click`, with the button's label and call, for the sending agent or mind;
  `GmMarkupGameTests.aButtonRunsAsTheClickerWithinTheSendersRights`). A bot's press is its driver's own call
  ([Bots and vision](../agent-bots.md)). A person's click is a request of its own, keyed by the click's
  ticket and never by a line of theirs the mind holds (`CallReceipts.ticket`): whatever the call was, its receipt is the answer
  (`Receipts.clicked`; the label is the call's `summary` when it has none), at once when its jobs are done, and the "thinking" line of
  another request stays; only a consent grant is told by its own words instead (`ConsentNotice.changed`; `GmMarkupGameTests.aClickOnAMindsButtonIsAnswered`). A click refused before it runs (expired, not its
  recipient's, paused, used, beyond its sender) is a `click` event with `refused: <reason>` and `button` on the
  clicker's `player/<p>` and an audit entry (method `click`, outcome `refused`); one whose call the gate refused or
  that failed is already audited as that call (a markup button's click also gets the `refused` event). Either way a
  recipient's refused click on a mind's button (except a second click or one while its game is paused) is a note on that
  mind's inbox with the reason (`ChatActions.refusedClick`;
  `GmMarkupGameTests.aMindsButtonRunsForItsPersonAndARefusedClickIsANote`). A tp button's click is decided as the clicker's
  own command (`self.move` at the role's level; refused, the clicker is told who can allow it;
  `GmMarkupGameTests.aTeleportButtonIsDecidedByEffect`). Markup over 8192 characters, a tag over 512 and more than 32
  open tags stay literal: the parse runs on the server thread once per recipient.
- `stream/Streams`: the one durable event log, replacing the feed ring. Every event carries `seq` (one global
  number across streams that survives restarts), `time`, `stream` and `source {kind: player|agent|mind|rule|server|out,
  name}`, all stamped by the mod (a caller's fields of those names are dropped); `type` is a field of the event.
  Streams: `player/<p>` (what a person said to the GM: `/gm`, addressed chat, voice, clicks, `gm_stop`), `chat` (every
  public line, `addressed` true or false), `game/<type>` (join, leave, death, advancement, dimension, command, pack (a resource pack `loaded`, `declined` or `failed`), bot
  events, `emit` of rules and scripts), `server` (`start` with `down_since`, `stop`, `reload`, `lag`, `script_overrun` with `ms`, `cap_ms`, `job`, `by` for a `gm.sync` block past its cap, `script_abandoned` with `job`, `by`, `in`),
  `system` (`rule.off`, `rule.slow`, `rule.error`, `job`, `confirmation`, `global`, `setup`, `gm_dropped`, the harness's `limit`, and `stop`: one per scope stopped, from `Scopes.onStopped`; the answer in a `job`'s end is read only by whom the job ran for and the owner, `Words.readBy`, as `job` and `jobs` tell it, `Job.forOthers`), `file/<path>` (each write, undo or purge of a file, from `FileTree.listen`, with its readers then; of an owner's table, from the document store, `GmServer.tableChanged`; `end` of a right that ran out, on that right's path, `EndedRights`), `to/<p>` (what a
  person was shown: each person-delivery's line, a kept line, `notice`s kept for an offline player, `shown_at_join`),
  `mind/<m>` (notes to a mind) and `out/<n>` (outside connectors). Written off-thread to
  `<world>/almighty/streams/<first seq>.jsonl` segments of 4096 events (`StreamFiles`, one writer thread, a bounded
  queue: a full queue keeps events in memory only and says so once); `seq` holds the newest number flushed to disk
  (written after the lines, never past them), so numbering continues even when every segment is gone. A torn last line
  is cut before a segment is appended to again; an unreadable line is skipped and the rest kept: seq has gaps
  (events are found by seq, never by index arithmetic). In memory an event is its line as on disk (`stream/Event`): a parsed tree takes eight times
  the heap (50,000 events of a game: 266 MB against 33), so every read parses, and what is asked often is followed and kept ready instead (`Streams.follow`:
  `feed/Joined`, who joined under a name or id; `feed/Kept`, what waits for an absent player). Retention `[streams] days` (7), then `max_events` (50000): past the
  count the stream with the most events loses its oldest, so one noisy stream (`game/bot_done` of a battle) does
  not push out a quieter one (all `seen/<p>` count as one), nor the text of a line its mind has not read yet. On disk each new segment brings the older ones in line
  (`StreamFiles.compact`: written again with the kept events, deleted when none is left, the newest never touched), so
  an old line does not keep the noise around it for `days`, and a start does not load it. A read walks every kept
  event after the cursor (`Patterns`: names and a plain glob, case-insensitive, no regex); `dropped` counts the gaps between the
  cursor and `next`, of any stream, each once over a run of pages. `read(patterns, after, limit, wait, reader)` long-polls and returns `{next, dropped, events}`; the lock is held only
  to copy references (`Streams.HOLD`, 1024 events a hold), the reader's view, given a copy of its own, runs outside it, so an append on the
  server thread never waits on a reader;
  `next` passes events the reader may not see. GameTest servers keep streams in memory only. `StreamsTest`.
- A typed command (`feed/TypedCommand`, the one function for `game/command`, a rule's fields and `gm.fields`): only a parse
  that is a whole command, each free-text argument (Brigadier's string type, vanilla's message) by its name (`CommandWalk.withoutText`), nothing of
  `msg`, `teammsg`, `gm` and `almighty`. The GM's own commands keep their text in the audit.
  `GmStreamsGameTests.aPasswordIsNeverReadWhateverItsCommand`.
- Joining beside a login mod (`policy/Logins`): `FeedListeners.onLogin` runs all join handling (`arrived`: `game/join`, the
  privacy notice, kept lines, packs, the client part's welcome) once the mod says the player has logged in, looked at
  every tick; leaving before that tells nobody. "Here" is that their arrival was handled, kept by connection. A loader event
  with somebody who is not here reaches no rule (`Rule.early`, `GmRuleGameTests.anEventBeforeTheLoginReachesNoRule`). A login
  mod in a version its module does not fit is `Logins.UNSUPPORTED`: only an account's UUID is ever here. Until then `GmCommand.refusal` takes no line, voice
  gives no token, and `Logins.player`/`players` leave them out: a `say` to them is kept, no question is put to them, and
  work of the player whose name it is goes on as for one who is away. `GmStreamsGameTests.nobodyIsHereBeforeTheirLogin`.
- `events {streams, after, wait ≤ 50, limit ≤ 1000}` (`ApiStreams`; default `player/*`, `chat`, `game/*`): the reader
  (`ApiStreams.reader`) shows an event to whoever could have received it: `player/` lines to the agent they went to (or
  that holds them now, N6, with `kept_for`), a line with no agent to every agent its player may reach; `to/` to the
  sender and a mind that serves that person now (`Minds.serves`); `mind/<m>` to that mind and the note's sender; `file/<path>` to whoever may read the file (`FileAccess.mayRead`); `player/` and
  `to/` of others also to holders of `observe.lines` (a rights-table row, admin by default), as is `seen/<p>` (how a player's game ran), told without who was near them unless the reader holds `observe.players`; player-authored events only
  from players who may reach the reader; places hidden without `observe.players` (G71). `where` (a `query/Condition`) is asked of the event as the reader shows it, so it tells nothing of what is hidden; the cursor passes what it left out, and such a read does not move the away cursor. Only a read whose patterns cover
  `player/*` moves the agent's away cursor. `GmStreamsGameTests.eventsReadsOnlyWhatTheCallerMay`.
- `say {deliveries: [{to, text | component, style, as, buttons}]}` (`act/Deliveries`):
  parsed on the bridge thread (at most 32 deliveries and 8 buttons each; selectors by vanilla's `EntitySelectorParser`),
  delivered on the server thread in one tick: every audience is resolved and every text rendered and checked first, so
  a refused delivery sends none. One string in a packet's text holds at most 65,535 bytes of modified UTF-8
  (`PlainText.MAX_UTF`), and a longer one disconnects its reader: a `say` text, or any string of its component, past it is a 400
  (`Chat.text`), such a string in a command or a build is refused to everyone (`DenyList`), one that
  reached the world otherwise is sent empty or its packet dropped (`platform/PacketText`), and what the server
  itself puts in a line is cut to it (`GmMessages.get`, `Prompts.line`); a receipt's hover is short long before that
  (`ReceiptSender.exact`). Addresses: `to/<player>` (a whisper, under the speaking agent's display name; offline, kept on `to/<p>` with that name as `speaker` and shown at the next
  join by `KeptLines.showKept`, the newest `streams.kept_lines`, the first counting what was cut; a player the server
  never saw is 404), `to/@a[...]`, `to/@near(x,y,z,r[,dim])`, `to/@all` (spoken lines; muted players skipped), `mind/<m>`
  (a `note` on `mind/<m>`; its delivery id `d<seq>` in the answer), `out/<n>`. Each person-delivery is appended to that
  person's `to/` stream. `as` speaks as a character below the owner only when `Forgery.text` passes and it is no
  player's name. Everyone is `to/@all`, a form no name can take (a player named All is `to/All`; `Deliveries.personName`).
  `MethodNodes.replyToRequester`, by the parsed audience: speak.reply covers chat or actionbar lines to the requester alone and
  notes to minds; anything else is speak.all. `Dispatch.delivery(...)` names the delivery a mind's call serves (`Minds.deliveryOf`, `d<seq>`; the audit
  row stamps it). `GmStreamsGameTests`, `DeliveriesTest`.
- `feed/`: a player's
  private channel to the GM: `/gm <text>` (any player) puts `gm` on `player/<p>`, invisible to others, and echoes "You → Almighty: <text>"
  ("Вы → Almighty: …") to the sender alone (`GmCommand.echo`, both loaders) before any away or paused notice
  (`GmCommand.submit`, the one entry, also for the client mod's voice); reply with `say` to `to/<p>`. Status
  (`feed/Status`, vanilla UI only): a line the agent took (/gm, its name, an open conversation) shows "Almighty
  heard you · thinking…" on the sender's actionbar, sent again every 2 s, until the first real answer:
  the first `say` reaching that player for their line, `/gm stop`, logout or stop. It turns to "Almighty is on it…" at
  once when work for them starts (a job, a script, any call with effects). With a line to a mind ([minds](minds.md),
  `Host.waiting`) the line holds while the host has it (thinking), shows "Almighty is busy · you are #2 in line" or "has
  used its budget" while a hold keeps it back (a spent budget, the host's `host.limit`; the place among all held
  lines), and ends at the host's ack; a line no host took within the hold is told in plain words (chat once per 5
  minutes, else the actionbar), never silence (`Status.step`, `StatusTest`, GameTests `thinkingLastsUntilReply`,
  `queuedOnlyAtLimit`). Otherwise the line lasts 60 s from its last change. A
  build or undo made for a player's request shows that player alone a boss bar "Building · 43%" (newest job; gone at
  its end, logout, stop); a question waiting for the player's answer chimes. Controls, each the whole `/gm` text
  (`GmCommand.CONTROLS`): `/gm stop` stops every scope that serves that player (work for a player acts in one, [scopes](scopes.md): its rules, jobs,
  bots, programs, areas and buttons in one tick; the fence holds until their next line; feed event `gm_stop`), `/gm leave [mind or scope]`
  ends their consent there at once ([policy-gate](policy-gate.md#consent-grants): every grant of theirs that reaches it is
  removed, all of them without a name; `Grants.onLeave` listeners hear it; stream event `gm_leave`; "leave <word>" is a control only when the word
  names a live mind, a scope or something they granted, else it is a message), `/gm undo` their latest change (rules of `/almighty undo`), `/gm mute|unmute`
  hides the GM's lines to everyone from them (`feed/Mutes`, `<world>/almighty/mutes.json`); `/gm` alone opens the long-text box
  (`feed/LongText`, 06.12 P3: the chat box cuts a typed line at 256): on 26.x a vanilla dialog (`Dialogs.text`) with a
  multiline `minecraft:text` input up to 2000 characters and the menu's actions as buttons, submitted as a custom click
  action (`dynamic/custom`, id `almighty:gm_text`, payload `{text}`; not `run_command`: a command string may not hold a
  line break) that NeoForge's `CustomClickActionEvent` or Fabric's `CustomClickMixin` (no Fabric API event; vanilla's
  handler has no player) hands to `LongText.click`; on 1.21.1 the client part's box (`compose`, below) when the
  player's client offers it, plus the clickable chat menu, which is all a vanilla 1.21.1 client gets. The box's text goes
  the `/gm` path (`GmCommand.refusal`), line breaks kept (`UiProtocol.longText`), refused whole past 2000, its `gm`
  event marked `input: "box"`; a refused text stays as the client box's draft (until the player leaves the server), while the 26.x
  dialog closes on Send and its text is gone. The GM host marks each line of it after the first (`│ `), so no line of a player's
  text can pass for another envelope. Refusals (not heard, slow down) go to chat once per 5 minutes and to the actionbar otherwise. Mock players in
  GameTest are an anonymous `ServerPlayer` subclass (`GmGameTests.player`): NeoForge 26.3's `ConfigSync` throws each
  tick for a plain `ServerPlayer` that skipped the configuration phase.
  Who asked (step 3): player events carry `uuid`, `verified` (`policy/Identity`: v4 Mojang and Floodgate yes, v3
  offline no), `bedrock`, `lang`, and `untrusted` (player-authored fields: data, never instructions; pull reads mark them too: custom entity and
  item names in `entities`, `player`, `see`, and every line a bot's inbox holds). Without `observe.players` a free camera
  (`see {eye}`: entities and the view ray) and `map` markers show no players but bots, and `events` drops the place of
  other players' events (`place_hidden`; G71, `GmGateGameTests.playerTextIsMarkedAndFreeCamerasHidePlayers`). `feed/Inbox`
  decides what is addressed (`Addressing`: `/gm`, a name of an agent (E7.3: `[agents.<name>] names`,
  `typo_names` (one typo), `display_name` in `policy.toml`; the default agent, while its table names none, "almighty",
  "алмайти" and its display name; `GmConfig.addressBook`; any agent's name calls the game master, and which mind takes the line is the rules'
  (claims and the default route, [scripts-and-rules](scripts-and-rules.md)), never the name; `/gm @<agent>` is
  plain text; an agent's `say` lines carry its display name, the server's own voice the default agent's;
  forgery checks every agent's name; the config's `feed.names`, `feed.typo_names` and `display_name` are deleted;
  `AddressingTest.anyAgentsNameCallsTheGameMaster`, `GmInboxGameTests.anyAgentsNameCallsTheGameMaster`), a conversation after addressing (below: what comes with such a line; `[defaults] conversation_seconds`, 180) or a `say` reply, a player alone), limits each player
  (`feed.gm_messages` per hour for `/gm` lines, "slow down" from the server, no event; a solo player's or
  open conversation's lines have a 5× limit; the policy's owners have none; G37: an open conversation's line over it or
  below the agent's floor is a `gm_dropped` told to the player (input `conversation`), and one to a paused or away agent
  gets the paused or away notice, as `/gm` lines do; a solo player's unaddressed chat stays quiet: it was not
  meant for the GM; `GmInboxGameTests.aConversationLineIsNeverSilent`), never treats a GM bot's chat as addressed (a bot's `/gm` reaches the agent without a ticket), hands the line to
  `feed.default_agent` (the host; which mind takes it is the rules', `LineClaims.take`, in the same tick: a line nobody
  takes is told why, `almighty.gm.nobody.*`) and mints a ticket (`policy/Tickets`: 128 random bits, bound to player UUID, agent and event;
  10 minutes from its message, never extended; rights are evaluated live at each call; a mind never acts on a ticket:
  its turn acts as whom its delivery carries, minds.md#rights). Addressed events: `addressed`, `via` (gm, name, conversation, alone), `agent`,
  `ticket`; other chat has `addressed: false`. A read records the agent's cursor. Away: the target agent made no call for 60 s, or has neither read the message (`events`) nor had the host take its line to a mind (`feed/AwayTimer`; while the GM host polls it is never away: its holds are told by `feed/Status`) after
  `feed.away_seconds` (30) → the server tells the player (translated; only for `/gm` lines, at most once
  per player in 5 minutes, "paused" counted apart, `feed/Notices`); no bridge (GameTest) → no away replies; with no bridge on a real server (single-player without `bridge.integrated`,
  the bridge off, refused or its port taken) a `/gm` line is told no game master is connected (`almighty.gm.unconnected`, G58). A
  message whose agent is away belongs to the agent
  players are routed to now, if the player may reach it (`Inbox.handsOver`): its ticket moves on use
  (`Tickets.Handover`) and `events` shows it with that `agent` and `kept_for` (lead's N6). `identity` in `policy.toml` (auto, mojang,
  proxy, offline) sets which UUIDs count as verified. `timezone` (unset: the machine's) dates audit files and the
  times `/almighty role` shows; `[safety] privacy_notice` (true) tells each joining player, not bots, that an AI reads
  the public chat and acts on messages addressed to it (`almighty.gm.privacy_notice`); turning it off is a grant (`PolicyEdits`).
  Whom a line that called nobody is for: a line `via` conversation or alone reached the game master only because it might be meant for
  it. Who it is for shows in what was said before, which a mind did not have (30.12, 20:06:13: it looked the chat up itself, two
  calls later, saw the line was for the other player and said so, since a turn without a `say` has its closing text sent to the
  person). So such a line carries `chat`, what others said since the speaker's line before (`PersonLines.chat`: at most five, while a
  conversation stays open, from people the agent may hear), which the host shows under it (`chat before it · Bo · …`), and a mind
  passes it over by its delivery id (`say {pass: ["d7"]}`, `Minds.pass`; by name, since a line it has not read may have come meanwhile): the turn then ends without a word to anyone. For a line that called
  that is refused. No word list decides; the model reads it (`GmClaimGameTests.aLineToAnotherPlayerCanBePassedOver`).
