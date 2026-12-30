---
paths:
  - "src/main/java/ua/zentix/almighty/act/**"
  - "src/main/java/ua/zentix/almighty/feed/**"
  - "src/main/java/ua/zentix/almighty/stream/**"
  - "src/main/java/ua/zentix/almighty/ApiStreams.java"
  - "src/main/java/ua/zentix/almighty/command/**"
  - "src/main/java/ua/zentix/almighty/GmServer.java"
---

# Commands, chat and the streams

Details: [feed-and-chat.md](../../contributing/architecture/feed-and-chat.md); minds, lines and the host:
[minds.md](../../contributing/architecture/minds.md); deciding a command:
[policy-effects.md](../../contributing/architecture/policy-effects.md).

## Pitfalls

- One log: every event goes through `Streams.append(stream, source, fields)`; never a second ring or a side list.
  `seq`, `time`, `stream` and `source` are the mod's own stamps (a caller's fields of those names are dropped); the
  source is who caused it (`Source.of(caller)`, `Source.player`, `Source.rule`), never a parameter.
- `Streams.Reader.view` runs outside the streams' lock (only references are copied under it, `HOLD` at a time), once
  per examined event: still no permission-plugin lookups or waits in it; ask such things before the read
  (`ApiStreams.reader` computes `observe.lines`, `observe.players` and the file reader first). Every read parses its
  events: a question asked on each call or join follows the stream and keeps the answer (`Streams.follow`, as
  `feed/Joined` and `feed/Kept`), never `Streams.stream`. Never index events by `seq - first`: seq may have gaps.
- Everyone is `to/@all`; `to/<name>` is always one player (even one named All). Classify an address with
  `Deliveries.personName`, never by string compare.
- An addressed chat line is on two streams: `chat` (as everyone saw it, `addressed: true`) and `player/<p>` (as
  delivered, with agent and ticket). Count player lines on `player/`, never on everything.
- `say` resolves every audience and renders and checks every text before the first line goes out: a refused delivery
  sends none. Name lookups for offline players go through `GmServer.knownPlayer` (whoever joined last, `feed/Joined`, else the name
  cache when that player has `playerdata/<uuid>.dat`). On the server thread ask only `Mc.cachedProfile`: vanilla's own
  lookup asks Mojang for a name it does not hold (`Mc.findProfile`, other threads) and invents profiles for unknown names
  (offline mode, a name Mojang knows, 26.x GameTest's mock), and 1.21.1's GameTest server has none.
- GM commands pass through `CommandEvent` (the streams skip them: only player commands, without private messages)
  and log an INFO line, "GM: /…"; operators receive no chat notification (`shouldInformAdmins` is false).
- Functions: `CommandFunction.fromLines` + `ExecutionContext.queueInitialFunctionCall`, like `/function`, without
  a file or `/reload`. JSON macro parameters: integers as `IntTag`/`LongTag` (`NbtOps` would turn a number into `5.0`).
- A command submitted inside ongoing command execution (a rule on an event from a command or function) is only
  queued by vanilla (`Commands.executeCommandInContext`): no result, runs after the rule exits, bypassing its
  reentry guard. `CommandRunner` temporarily clears `CURRENT_EXECUTION_CONTEXT` (reflection) for its commands
  and runs them immediately in their own execution.
- `game/command` records a command only if its source is the player itself (`CommandSourceStack.source`); otherwise
  `commandAs` as a player would look like that player's command. Its text is `feed/TypedCommand`'s alone, as is every
  other place a typed command is read: free text may be a password, and no list of command names knows them all.
- Who is online, for whatever listens to or speaks to a person, is `policy/Logins` (`player`, `players`, `here`), never the
  player list: beside a login mod somebody who only typed a name stands on that list. The list is for bodies in the world
  (a command's targets, inventories).
