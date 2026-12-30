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
- A unit test of plain Java (no game class) that takes tens of seconds carries `@Tag("same-everywhere")`: a PR runs it on the two GameTest nodes
  only (Java 21 and 25), a full build on all.
- `GmGameTests.call` goes through `Dispatch`; `direct` bypasses it for tests of the layers below.
- One batch per test (job clock and GM tickets are shared server-wide). Batches run one after another on every version, the tests of one batch
  together. `SharedState` puts back before each batch what all tests share (policy, profile, difficulty, clocks, limits, pauses, jobs, rules, bots,
  players); new state of that kind goes there. The test world decides by effect on
  `survival-friends`; a test needing another profile uses `GmGameTests.useProfile` and puts the default back with
  `restoreProfile`.
- Turn the job clock on with `Ticks.testClock(true)` for per-tick slices without wall-clock timing, and off after.
- A limit in real time (a budget, a pause, a rate) is tested on a clock the test moves, passed in (`PackKinds.classify`), never by how fast the
  machine is. A script test that is not about the cap of `gm.sync` (50 ms of computing) passes `sync_ms`: a server's first block also loads classes.
- A GameTest tick is not 50 ms: never assume async work finishes within N ticks. A `thenWaitUntil` or
  `succeedWhen` on real-time work checks with `GmGameTests.inRealTime`, its timeout in ticks being at least that many
  milliseconds. Where a test measures something on the move against real-time work, every tick waits for that work
  (`PathingBehavior.awaitSearches`). `wait: 0` answers in the call's own tick; await job completion by ticks and a response with a timed `get`. Snapshot responses complete off the server
  thread (`thenApplyAsync`).
- A method called on the server thread (GameTest) runs immediately (`server.execute` does not enqueue on that
  thread); `join` on a future waiting for a tick deadlocks the server thread.
- Tests load build chunks themselves (`level.getChunk`); background loading cannot keep up with GameTest ticks.
- A test takes back its rules, bots, players and policy at its end. When it fails half-way, `SharedState` does that before the next batch;
  only a test whose batch holds others needs its own clean-up on every way out (`h.runAtTickTime` just before the timeout).
- A call's own change is not always the newest: rule fires during it open rule changes; find it by method and agent after a mark (`GmUndoGameTests.commandChange`).
- Platform: the GameTest structure block is below the template (`floor`, 16×16 blocks inside barriers, or `field`, 64×64); `absolutePos` counts from it, so floor
  stone is at y=1 and standing height at 2.
- Mock players are an anonymous `ServerPlayer` subclass (`GmGameTests.player`); they need all mod channels
  (`Platform.configureMockConnection`). On 26.x they report their level loaded as a client would
  (`connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket())`).
- Every effect kind marked `journal` needs a GameTest that performs and reverts it, marked `@UndoCase`.
