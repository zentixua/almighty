---
paths:
  - "src/main/java/ua/zentix/almighty/act/**"
  - "src/main/java/ua/zentix/almighty/feed/**"
  - "src/main/java/ua/zentix/almighty/command/**"
  - "src/main/java/ua/zentix/almighty/GmServer.java"
---

# Commands, chat and the feed

Details: [feed-and-chat.md](../../docs/architecture/feed-and-chat.md); requests and memory:
[requests-and-memory.md](../../docs/architecture/requests-and-memory.md); deciding a command:
[policy-effects.md](../../docs/architecture/policy-effects.md).

## Pitfalls

- GM commands pass through `CommandEvent` (the feed skips them: only player commands, without private messages)
  and log an INFO line, "GM: /…"; operators receive no chat notification (`shouldInformAdmins` is false).
- Functions: `CommandFunction.fromLines` + `ExecutionContext.queueInitialFunctionCall`, like `/function`, without
  a file or `/reload`. JSON macro parameters: integers as `IntTag`/`LongTag` (`NbtOps` would turn a number into `5.0`).
- A command submitted inside ongoing command execution (a rule on an event from a command or function) is only
  queued by vanilla (`Commands.executeCommandInContext`): no result, runs after the rule exits, bypassing its
  reentry guard. `CommandRunner` temporarily clears `CURRENT_EXECUTION_CONTEXT` (reflection) for its commands
  and runs them immediately in their own execution.
- The feed records a command only if its source is the player itself (`CommandSourceStack.source`); otherwise
  `commandAs` as a player would look like that player's command.
