---
paths:
  - "src/test/**"
  - "src/devtest/**"
  - "src/fabric/test/**"
  - "src/fabric/devtest/**"
---

# Tests

A test supports a promise made in a comment, tool description or README; what cannot be tested says so beside it. What
each suite covers: [contributing/architecture/testing.md](../../contributing/architecture/testing.md). Running GameTest, reading its
report and adding a test class: the `gametest` skill.

- Unit tests in `src/test` need no world; GameTests in `src/devtest` run on a headless server with this mod and the
  mods its node adds as `devtestRuntimeOnly` (Immersive Aircraft, Sable, Ledger, Common Protection API).
- `GmGameTests.call` goes through `Dispatch`; `direct` bypasses it for tests of the layers below.
- One batch per test (job clock and GM tickets are shared server-wide). The test world decides by effect on
  `survival-friends`; a test needing another profile uses `GmGameTests.useProfile` and puts the default back with
  `restoreProfile`.
- Hold the job clock with `Ticks.testClock(ticks)` for per-tick slices without wall-clock timing, and release it.
- A GameTest tick is not 50 ms: never assume async work finishes within N ticks. A `thenWaitUntil` or
  `succeedWhen` on real-time work checks with `GmGameTests.inRealTime`, its timeout in ticks being at least that many
  milliseconds. Where a test measures something on the move against real-time work (a follower and its search), every tick
  takes a few milliseconds: `GmGameTests.pace`. `wait: 0` answers in the call's own tick; await job completion by ticks and a response with a timed `get`. Snapshot responses complete off the server
  thread (`thenApplyAsync`).
- A method called on the server thread (GameTest) runs immediately (`server.execute` does not enqueue on that
  thread); `join` on a future waiting for a tick deadlocks the server thread.
- Tests load build chunks themselves (`level.getChunk`); background loading cannot keep up with GameTest ticks.
- Remove rules in `finally` (the server shares the bus), bots and mock players at test end; in a sequence, also when a step's
  check fails or its wait times out (`h.runAtTickTime` just before the timeout), or the rule fires into later tests. The same
  for a policy or profile: one left behind fails dozens of tests after it.
- A call's own change is not always the newest: rule fires during it open rule changes, and on 26.x tests running
  beside it open changes too; find it by method and agent after a mark (`GmUndoGameTests.commandChange`).
- Platform: the GameTest structure block is below the `almighty:floor` template; `absolutePos` counts from it, so floor
  stone is at y=1 and standing height at 2.
- Mock players are an anonymous `ServerPlayer` subclass (`GmGameTests.player`); they need all mod channels
  (`Platform.configureMockConnection`). On 26.x they report their level loaded as a client would
  (`connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket())`).
- Every effect kind marked `journal` needs a GameTest that performs and reverts it, marked `@UndoCase`.
