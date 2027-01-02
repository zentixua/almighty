# Scopes: the ownership tree

What belongs together (the `scope` tool): every rule, job, bot, bot program, prepared area,
chat button, mind and journal change a call makes joins the caller's current scope, so one game or one task is listed,
paused, stopped or undone as a whole. Package `scope/`.

- **The tree** (`scope/Scopes`, nodes `Scope`, paths `ScopePaths`): a root per principal (`Caller.principal()`:
  `mind:<name>` for a mind's token, `agent:<name>` for an agent's own, `agent:internal` in-process), children by path
  (`mind:companion-Alex/war/battle`; names `[A-Za-z0-9_-]{1,32}`, at most 6 levels, a plain-token regex). Each scope
  keeps: when it opened, the agent whose call opened it, the person it serves (the `for` person at `open`, whose are also the parents it makes, inherited by
  its children; a companion root's is set by `Minds` through `Scopes.serve`: `mind:companion-<p>` serves `<p>`), its state (`live`,
  `paused`, `stopped`), spend (USD, `Scopes.spend` from the host's reports, `mind/Host`) and the tick time its rules and jobs used
  (`Scopes.ticks`, from `Jobs.run` and `Rules.fire`); totals roll up in the list. Each principal's current scope is
  its root until `open` or `use` sets another (`Scopes.current`). At most 1000 scopes; beyond, the oldest stopped leaf
  goes first.
- **A call's own scope** (game 07.12): a call may carry `scope` (every tool takes it, `Tools.route` passes it on;
  `/rpc` too). `Dispatch` resolves it on the bridge thread (`Dispatch.Scoper` → `Scopes.callScope`) below the caller's
  root or absolute in its own tree (400 in another's) and puts it on the `Caller` (`Caller.scope`: where the call acts,
  never who; rights still come from the token and the actors). `Scopes.acting` then starts from it instead of the
  principal's current scope (the `for-` rule still applies), and it stays in the call's parameters, so a call re-run
  after a confirmation acts there again, and a script job started by it keeps it for its own `gm.call`s (it holds the
  caller). Missing: made with its parents, `serves` inherited, marked `implicit`, nobody's current. Stopped: 409 for
  a call with effects (only `scope open` starts it anew; reads still read). `scope open` and `use` by such a call do
  not move the principal's current scope, and `scopes` reports it as `current`. Why: a mind's subagents share its
  token, so its GM host stamps each subagent's calls with a scope of its own and stops it when the mind stops the
  subagent (`mcp/gm/host/src/subscopes.ts`); its shell commands get it as `ALMIGHTY_SCOPE`, which `gm` sends. Prune also drops an implicit leaf that is live, empty, nobody's current
  and unused for an hour (`Scopes.IDLE_MS`: no call acted there and no rule or job of it ran; holders' live artifacts
  are read on the server thread only, so idleness stands in for them; an artifact of a pruned scope still stops with
  its parent, whose stop matches by path).
- **Work for a person** (`Scopes.acting`): a call made for a person (`for`, `Caller.requester`) whose current scope
  does not serve them acts in its child `for-<name>` (the name from the profile cache, `Scopes.names`; else
  `for-<28 hex of the UUID>`), made on first use and serving them. So work done for a player sits in a scope of its
  own, and their `/gm stop` takes exactly it. A stopped `for-` child opens again on the next call for the person once
  its fence lifted; while fenced, the call is refused. At the depth limit the call stays in its scope.
- **Persistence**: `<world>/almighty/scopes.json` (the tree, states, totals and current scopes), written
  whole through `AtomicFiles` on its own thread at most once a second (`ScopeFile`), never on the server thread;
  GameTest keeps it in memory. A restart ends fences (their calls are gone), and revives a stopped root; rules and minds
  come back stamped (below).
- **Stamping, one source per artifact**: the scope a call acts in is fixed when its journal change begins
  (`GmServer`'s `Dispatch.Around.begin`: `Journal.begin(..., scope)`, `Change.scope`, the index entry's `scope`); whatever runs within the change joins it (`Scopes.here()`: the current change's scope, else
  the caller's). So: a rule's creator carries `scope` (`Declarative.Creator.scope`, saved with the rule), a job
  (`Job.scope`, `Jobs.submit`), a bot (`Bot.scope`, at spawn) and a bot program (`Program.scope`), a prepared area
  (`Areas.Lease.scope`), a chat button (`ChatActions.Action.scope`), and a rule's fires record into a change in the
  rule's scope (`RuleChanges.of`), so what a rule makes joins the rule's scope. A button's click acts in the scope
  the button was minted in (`Scopes.within`). List methods show `scope` (rules, jobs, bots, programs, areas, changes).
  Each kind has a holder (`ScopeHolders`) that lists its live artifacts by their stamp and removes those of a subtree;
  the tree never keeps a second copy that could go stale.
- **Methods** (`ScopeMethods`; the `scope` tool routes `action` to them in `mcp/Tools`): `scope.open {name}` (missing
  parents made; a stopped scope opens anew, empty; becomes the current scope when in one's own tree), `scope.use
  {name}` (existing, not stopped, one's own tree), `scopes {name?}` (read-only: one's own tree, or every tree for an
  in-process caller: per scope its items by kind from the holders, `running`, `current_of`, spend and tick time with
  totals, and `changes` from the journal index: count, undone, open, newest), `scope.pause|resume|stop|undo {name}`.
  Names resolve below the caller's root or are absolute; another principal's scope needs `undo.any`.
  Pause, resume, stop and a new budget on an open scope reach running work, so within one's own tree they also ask whose it is, by the rule of
  `cancel`, `undo` and `bot.remove` (`Gate.own`, #755; `Scopes.others`). A scope somebody opened is whose it serves (its adopters' too)
  with everything below it, so whoever a game was opened for ends it with everybody's part. The agent that opened it
  ends it unasked too: a person's ticket runs out before a game does. What nobody opened passes nothing on, each piece in it is judged by
  itself: a root, a scope a call's own `scope` made, a `for-` part. So an agent without minds, whose one tree holds `for-Ann` and `for-Bob`,
  stops neither for the other. A mind's tree is its own.
  `scope.undo` asks it of each change (`Undo.revert`). Nodes:
  `knowledge` for list, open, use, pause, resume and stop; `build` for undo. No receipt for the bookkeeping ones.
- **Stop** (`Scopes.stop`, server thread, one tick): every scope of the subtree turns `stopped` and fenced, then each
  holder removes its artifacts in that tick: rules end (`Rules.removeIn`: listener gone, bots they drove stopped,
  `rule.off`; their open minute-change closes, `RuleChanges.close(in)`), jobs cancel (`Jobs.cancelIn`; their
  changes close), bots leave (`Bots.removeIn`), programs on other bots end (`Bots.cancelProgramsIn`, keys released),
  prepared areas release (`Areas.releaseIn`), chunks the GM forced are unforced (`ForcedChunks.releaseIn`, kind
  `forced`; in memory, so after a restart vanilla still forces them but no scope holds them), buttons expire (`ChatActions.expireIn`); a removed mind's own tree
  (`mind:<name>`) stops too. What was changed stays until `scope undo`. The stop is told to `Scopes.Stopped`
  (a `stop` event on the `system` stream, one per stopped scope with `scope`, `person`, `by` and `removed`, from which the host interrupts the minds).
- **The fence**: (1) a new call with effects whose acting scope is at or below a fenced scope is refused 409
  `stopped` by a `Dispatch` check (`Scopes.fenced`); (2) a call already in flight is refused when it next reaches the
  server thread (`GmServer.onMain`: its change began at stop count `Change.scopeSeq` before a stop of its scope,
  `Scopes.stoppedSince`), whatever the fence's state since; so a build parsed before the stop and queued after it
  places nothing. Cleanup, undo and the scope methods pass (`Methods.passesFence`), and so does one `say` that only
  speaks to the person whose own stop it was, without buttons (`Scopes.stopper`, `Deliveries.onlyTo`). The fence lifts with
  `Scopes.lift(path)` (the host's `host.stopped`, `MindMethods`), with the person's next line after their `/gm stop` (`Scopes.heard`, from
  `PersonLines.heard`), or at once for `scope stop` and `/almighty stop` (the stopper knows; the in-flight check stays);
  `Around.begin` reads the stop count before the acting scope, so a stop between the two fences the call. A bot's
  login stages are futures with no current change: `BotLogin.spawn` captures scope and stop count itself and refuses (lease
  released) before preparing chunks and before placing when the scope was stopped since;
  on lift, those acting in a stopped scope move to the nearest live scope above, and a stopped root is live again.
- **Pause** (`scope pause|resume`): rules of the subtree skip their fires (`Rules.fire`), jobs with effects freeze
  (`Jobs.paused` takes the job: its agent paused by the owner or its scope paused), bot programs hold in place with
  keys released (`Bot.runPrograms`), buttons refuse clicks without using them up (`almighty.markup.paused`);
  deliveries to its minds wait (`mind/Host` asks `Scopes.paused`). The owner's `/almighty pause` stays per agent.
- **Held work** (06.12 P1, `scope/Held`): work whose principal lost a right it needs waits in place, never acting
  above them: a rule whose creator lacks it (`Rule.hold`, state `held`), a build whose requester (or, unasked, whose
  agent) lacks `build` (`Job.needs`, asked about once a second and at every policy or role change by `Jobs.held`,
  state `held`; only a build its requester held `build` for at submission is watched, so one the gate let through
  another way, a profile deciding by effect or a consent, is not held for lacking the node; an operator who is away keeps
  their level, `Nodes.refresh` reads the whole ops list, #693). Each re-checks where it acts and goes on by itself once the right is back. The first piece held in a
  scope for a person is told once (`Held.Notice` → `GmCommand.held`: a `work.held` event on `system`, the person in
  chat, the owners and admins online with [Adopt]). `/gm adopt <scope>` (`GmServer.adopt`, typed or clicked by the
  adopter, never a model's call) moves each held piece there and below to the adopter when their own rights cover
  it (`Rules.adopt`, `Jobs.adopt`; a build an admin approved then runs on the adopter's own rights). Only each
  moved piece's own scope then serves the adopter too (`Scopes.adopt`, `adopted_by`): their `/gm stop` reaches it,
  the person it served keeps theirs, and the rest of that person's tree stays theirs alone. A rule held for a refusal
  of what it ran is tried again after a policy or role change (or as its adopter) and released only once it runs,
  so a change that did not help holds it without a second notice. A `work.adopted` event lists what moved and what
  was refused. Known limit: a build admitted other than by the `build` node is not re-checked while it runs.
- **Undo** (`Undo.undoScope`): every change whose index `scope` is in the subtree and that `select` accepts
  (`audit/ChangeChoice`, `ChangeChoiceTest`: a box or a dimension and `since`, `until` in seconds back as `view history` takes them,
  and a `query/Condition` on `kind` (`rule` for any rule's fires), `name`, `for`, `players`, `mind`, `agent`, `scope`, `id`), not undone and not itself an undo, newest
  first through the chain `/almighty undo since` uses (`Undo.chain`), each with the caller's own right to revert it
  (another requester's change still needs `undo.any`: a scope never widens rights; refused ones are listed in
  `failed`). The choice is made once: both `scope undo` and `scopes {select}` ask `Undo.ofScope`, which closes the
  open minute changes of the scope's rules first, so they name the same changes (`GmScopeGameTests.aListNamesWhatTheUndoTakes`).
  Seconds back are counted once: the list answers with its `select`, the time as `between` (`<since ms>-<until ms>`, as `history`'s page) and people
  as UUIDs, and an undo given that takes the same however much later. The closing is part of that: what a rule does after the list is a change
  of its own, later than `between`. A call held for somebody's yes counts from when it was asked (`Confirmations.madeAt`).
  Where others stood decides only for a caller with `observe.players` (one's own place counts as one's own): without it a change that only
  that could put in the box is `undecided` wherever it was, or halving a box would find them (`aBoxNeverTellsWhereOthersStood`).
  A person given by name is looked up once and compared by UUID, so two who had one name are two. A place is asked of the index first
  (`area`, the chunks written; `acted`, the chunks of a block's data edited and of summons; `stood`, where the players it changed were before
  and after), then of the records of the changes near it, read off the server thread; a change that did anything in the box goes back whole
  (`anUndoTakesWhatWasDoneForOneInOnePlace`); a file or a setting is at no place. A change a crash cut has neither in the index, nor
  whom it changed: its records say. Never guessed: a change still being written is named in `open`, one whose records cannot tell (missing,
  cut short, from before places were kept) in `undecided`. An entry without `placed` does not say all its places, so its records are read.
  `scopes {select}` lists them and undoes nothing. The answer: `changes`, `reverted`, `failed`, `open`, and the changes' reports summed (`RevertReport.sum`,
  #753): `kept` and `missed` by part (`missed.unrecorded`: the changes recorded only in part), `conflicts` all of `kept`.
- **`/gm stop`** (`GmCommand.stop`): stops every scope serving that player (`Scopes.serving`: scopes opened `for`
  them, their `for-` children, companion roots), fenced until their next line; feed `gm_stop {scopes, removed}`.
  Others' work and the agent's own go on. **`/almighty stop [agent]`** (`GmServer.stop`): pauses the agent, then the
  same stop for each of its roots (`Scopes.roots`: the roots whose principal acts through that agent, the agent set on
  the first call even when `Scopes.serve` made the root; every agent's but `agent:internal`), then stops the bots it
  controls (`bot.control` hands a bot to another agent; `bots_stopped`).
- Tests: `ScopesTest` (tree, current scope, serving, `for-` children and their stop, fence and in-flight, lift, minds'
  trees, pause, list totals, persistence, select, whose a scope is), `ToolsTest.scopeActionsAreMethods`; GameTest `GmScopeGameTests`
  (`aScopeIsStoppedByWhomItServes`; stop in one tick removes the rule, job, bot and area of the subtree and not a sibling's; a build in flight after the
  stop places nothing; pause freezes a rule and a job and resume continues; a scope's undo reverts only its changes;
  `/gm stop` of A stops A's companion and not B's, fence until A's next line), `GmAuditGameTests.stopEndsJobsRulesAndBots`,
  `GmStatusGameTests.stopTouchesOnlyThatPlayersWork` (no scope opened: `/gm stop` cancels Alex's build, Bob's and the
  agent's own go on).
