---
paths:
  - "src/main/java/ua/zentix/almighty/script/**"
  - "src/main/java/ua/zentix/almighty/rules/**"
  - "src/main/java/ua/zentix/almighty/query/**"
  - "src/main/java/ua/zentix/almighty/neoforge/EventTypes.java"
  - "src/main/java/ua/zentix/almighty/fabric/FabricEvents.java"
  - "src/main/resources/data/almighty/almighty/notes/scripts_and_rules.md"
---

# Scripts and rules

Details: [scripts-and-rules.md](../../contributing/architecture/scripts-and-rules.md).

## Pitfalls

- A `script` call runs on its own thread (`ScriptWorkers`), never the server's; its world access is `gm.call` through
  `Dispatch.invoke` (rights, budget, journal) and the owner's `gm.sync` blocks. Never hand it a game object or the
  rules' `state` map: off the server thread that is a data race on the world. Rule scripts stay on the server thread
  (they decide `cancel` inside the event). Never `join` a script's future on the server thread: its job starts in a
  later tick (GameTests wait with `succeedWhen`).
- Groovy 4 ships as a nested jar (`jarJar`; dedicated NeoForge servers load it into the game layer, exposing game
  and mod classes). Gradle runs do not read nested jars: 1.21.1 adds Groovy by
  `additionalRuntimeClasspath`, for 26.x the `implementation` dependency is enough. Each script has
  its own `GroovyClassLoader` over the mod's loader; call `Compiled.close` after the last run, or classes never unload.
- Scripts reach Java classes through one `MetaClassCreationHandle` (`ScriptMetaClasses`), global to the Groovy copy.
  Groovy's fast call path takes only its own metaclass classes, so a subclass goes to the classes that need one, never to all.
- Script deadline: `@ConditionalInterrupt` with `Scripts.expired()`, checked at loop, method and closure entry
  (except static methods; the transform leaves them alone, as does `@TimedInterrupt`). The deadline is `ThreadLocal`,
  present only while `Scripts.run` executes on that thread. Nested runs (a rule triggered by a script command) have
  their own deadline, then restore the outer one. `@TimedInterrupt` measures from instance creation and is unsuitable:
  `DistanceManager.purgeStaleTickets` calls a closure given to the game as a ticket comparator (`TicketType.create`)
  after its deadline: `UndeclaredThrowableException` in `Ticket.compareTo`, "Exception ticking world". The deadline
  cannot interrupt Java code called by a script (waiting, `level.getChunk`).
- Script calls must finish within the script. Never give script closures or objects to the game (tickets,
  comparators, bus listeners, deferred tasks): later game calls run without a deadline (an infinite loop trips the
  tick watchdog), errors crash the tick, and the script loader never unloads. This cannot be reliably prohibited
  (a closure coerces to any Java interface), so it is a rule in the `script` tool description and the `scripts_and_rules` note; use rules (`rule.add`) for
  reactions. Scripts must not load chunks (custom `TicketType`, `level.getChunk`); prepare distant locations with
  `area.prepare` (mods loading their own areas do not need this).
- Code that runs for the first time links Groovy calls: about 1 ms for a script's first run, tens of ms when it is the first to
  touch a game class, again for each new way through it. Rules therefore omit the first run from timing, average over 20 ticks and turn off at the third overrun. Charge a rule or script only with `CpuTime`, never `nanoTime`: a GC pause is not its work (`TimeBudget`, `Scripts.Deadline`).
- FML scan data (`EventTypes`): `module-info` (present in many mod jars) has no parent, so `ClassData.parent()` is
  null. Without a null check, every `rule.add` crashes (absent in the cloud with only the GM mod, present on a modpack server).
- Rules attach to the loader's static bus (`NeoForge.EVENT_BUS` through `GameEvents`): remove them in `GmServer.stop` (the bus outlives singleplayer
  worlds). Reentry into the same rule (its script triggers the same event) does not run it again.
- Beside a login mod a loader event with somebody who has not arrived (`Logins.here`) fires no rule (`Rule.early`): only its
  plain cancel holds, and the join's event waits for the login. `Logins.here` is "their arrival was handled", never "the
  login mod is waiting": `EntityJoinLevelEvent` and early `PlayerLoggedInEvent` listeners run before it knows that it waits.
- A person's line is claimed synchronously (`Inbox.deliver` → `PersonLines.heard` → `LineClaims.take`), in the tick it was
  said, unless its rule's command waits for a player's name (then `take` answers late, once): the status line and "nobody
  is listening" hang on its answer. Only copies to non-claiming rules go through the
  stream queue (next tick). Do not move claims onto the queue.
- Exactly one taker: every path that hands a person's line to a mind goes through `LineClaims.take`; the default route is
  a rule file (`data/almighty/almighty/rules/default-route.json`), not code. Rule files are the owner's, re-read on
  change, never written to `rules.json`.
- A `Rules` copy (tests) keeps its clock state in `rules.state.json` beside its store: give it its own folder, not
  `<world>/almighty/`, and `stop()` it (it unlistens from the streams).
- A rule's `file` action never writes `rights/grants/` (a rule writing as the server could forge consent):
  checked on the given path at add and on the filled path at each fire.
