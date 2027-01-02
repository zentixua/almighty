# Server levers: reload, restart, datapacks, resource packs

The levers that act on the server as a whole.

- Reload lever (E6.2, spike Q2, `act/Reloads`): vanilla's `reload` and `datapack enable|disable` hold the server thread
  for the whole reload (`reloadResources` ends in `managedBlock` there: 0.45–2.5 s bare, 9 s once on a modpack). A GM
  command line that is one of them (read from vanilla's parse, `Reloads.asked`) is run by `CommandRunner` through the
  wrapper instead: vanilla's reload started from its own thread (the tick waits only for the steps vanilla schedules on
  it, 67–426 ms measured), one at a time, coalesced (what arrives while one runs shares the next); the line answers `reload: started` and the run ends in a `reload` feed event
  (`ok`, `applied_ms`, `packs`, `errors`). Behind `execute … run` or in a function they would run vanilla's way, so
  `DenyList` refuses them there; kinds stay `server.admin` (vanilla table). Rules survive (the bus is untouched)
  (`GmRuleGameTests.reloadRunsOffTheTickAndRulesSurvive`, `GmSafetyGameTests.deniedAndAllowedCommands`).

- Searches (`act/Searches`): `locate biome` and `locate structure` search inside one tick (an absent biome looks
  through 6400 blocks: 9 s measured on a modpack; a structure search loads each candidate chunk it cannot rule out,
  about 1 ms each, 33-45 s for all 40 401 of them where structures are off). A `command` call's line that ends in one
  is run by vanilla on the server thread, `execute` included, but its last command is replaced in the parse
  (`CommandTree.run`'s `last`), so vanilla hands over the search with the source of each fork; the search itself,
  vanilla's own code, runs on one thread of its own as a job of kind `search`, one per call (jobs take turns, one
  search each), and the call answers when it is done (past 30 s with the job). Safe off the thread: the biome source
  is what world generation samples on its workers; a structure search asks `StructureCheck`, hash maps the server
  thread writes as chunks load, so the search thread has a second one of its own (`StructureCheckMixin`,
  `StructureManagerMixin`; it is a cache, no lock shared with the tick), and it waits on its own thread for the chunk
  that confirms a find (`ChunkGeneratorMixin`, `Searches.chunk`), held by a ticket at that status' own level
  (`Areas.hold`, one chunk and nothing around it): vanilla's ticket for one request lasts a tick, and a slower chunk
  would be given up. Refused by `DenyList` where the caller cannot wait: a function, a rule, `gm.sync`, a bot,
  `execute store`. Not covered: `locate poi` (server thread only, saved chunks within 256 blocks), a loot table's
  exploration map and a pack's or player's own `locate`, which vanilla runs. A cancel begins no further search and
  ends a structure search at its next candidate, as 60 s do (a world without structures would load all 40 401
  candidate chunks; off the tick one takes about 3 ms idle, one held at a time, and about three ticks on an overloaded
  server, so 60 s reach some 18 000 or some 400); a biome search under way runs its few seconds to the end, as
  vanilla's loop has no way out (`GmSearchGameTests`).

- Structures (`act/Searches`, the same way): `place jigsaw` and `place structure` find the pieces and write them inside one
  tick. Finding them is nearly all of it for a village (shape joins that grow with every piece, the terrain's height from
  noise): depth 20 held 11 s with Lithium and 64 s without, past the watchdog. Vanilla's own world generation does this on its
  workers, and so does the handed-over command here, on a thread of its own (`assembler`; searches do not wait behind it).
  It reads the generator, the templates and the seed, no block; whether the place is loaded it asks the chunk map's visible
  copy. Where it would write, `StructureStart.placeInChunk` (one chunk of a structure) and
  `PoolElementStructurePiece.place` (one jigsaw piece), a mixin keeps that step instead (`Searches.instead`), and the job
  (kind `place`) takes the steps on the server thread in vanilla's order, within the budget, the whole box leased first. A
  tick so passes its budget by one step at most: 50 ms at worst for a cold stronghold's chunk, mostly under 15. Vanilla's answer
  is told once the structure stands, with `pieces`, `from` and `to`. The lines after it in a `command` call run in the job
  (`Searches.Call.then`), each decided again at its turn from where people are then, as a function's are, and taken from the quotas
  once, with the call (a teleport among them may find its place let go by `act/Landings`; the sender of a button is asked at the click only); a function's next line waits (`FunctionRun`), the owner's too; a rule's or `gm.sync`'s line is
  answered with the job. A cancel ends the search at the next piece (`JigsawPlacerMixin`) and leaves what stands. Undo is
  as before: not recorded. The commands are named, as the game has no sign to go by: why stands at `Searches.COMMANDS`. Vanilla's way still: behind `execute store` and `return` (the number is needed within the
  tick), a pack's function, a player's own command. Not split, since each is one call of vanilla's: `place feature` (about
  25 ms), `place template` (`build` lays one in portions), `fill` and `clone` (0.15 to 0.5 s at vanilla's 32 768 blocks;
  `build` is the way for more), `fillbiome` (14 ms). A script that calls the game's assembly itself in `gm.sync` holds the
  server: no Java call can be cut, which its note says (`GmPlaceGameTests`).

- Player names (`act/ProfileNames`): a game profile argument (`whitelist`, `op`, `ban`, `pardon`, a mod's own; read
  from vanilla's parse by its type) asks the server's name cache as the command runs, and that asks Mojang for a name
  it does not hold, on the thread that runs it: measured with 1.21.1's authlib, 0.2 s for an answer at once and 16.5 s
  for none (three tries of 5 s). Whoever begins the work asks for such names before it decides anything, on an IO
  thread through the same cache, and then starts over: a `command` or `function` call in `Dispatch` (`bridge/Waits`),
  its checks, rights and approval read again, so a pause, a stop or a right taken away meanwhile reaches it; a rule's
  command (`Firing.command`), which alone runs then, if the rule still may, while the rest of the rule goes on. Vanilla
  finds the names in its cache, an offline-mode server's own profiles too. Nothing changes when the names are known. A
  name nobody has is not cached, so vanilla would ask again: the call is a 404 and nothing of it ran (503 past 30 s),
  a rule's command is that rule's error. A script's line on the server thread (`gm.command` in a rule's script or
  `gm.sync`) is in the middle of its work: it answers with a job of kind `command` that runs it once its names are
  known, unless the rule or the script may no longer act. Our own lookups on the server thread (`Mc.cachedProfile`,
  `People.knownPlayer`) read the cache's map and never ask. Not covered: a pack's function (level 2 by default, too
  low for these commands), a bot's or a player's own typed command, which vanilla runs (`GmProfileNamesGameTests`).

- Teleports (`act/Landings`): on NeoForge an entity moved into a chunk that is not loaded loads it there and then
  (`Entity.setPosRaw`): 1.1-3.5 s of the server thread measured where nobody had been. A `command` call that was allowed
  such a `teleport` waits for the place as it does for names, after the decision (`Dispatch` starts it over, at most once
  for names and once for places), held with its ring as a counted lease until 10 s after it loaded; 503 past 20 s. A place
  that moved on meanwhile, or that the areas have no room for, is run as vanilla runs it. The place comes from the decided `Effect`.
  Not covered: an `execute`'s other forks, a function, a rule's or script's teleport, a call in-process, and
  `spreadplayers`, which picks its places as it runs (1.8-2.5 s measured where nothing is generated)
  (`GmSearchGameTests.aTeleportWaitsForItsPlaceOffTheTick`).

- Restart wrapper (E6.1, ADR-8, `work/Restart`): an agent's `command` call whose only line is `stop` is decided as any
  command (kind `server.restart`, in no template: the owner's, liftable by an owner's profile copy; never given by a
  click) and then runs `GmServer.stopServer`, not vanilla's `stop` at once: a translated countdown line to every player
  (`[restart] countdown_seconds`, 10), vanilla's `halt(false)` (saves and fires the stopping events, so rules, requests
  and the journal close as at any stop), and with `[restart] supervised` a non-daemon thread that joins the server
  thread and exits with `[restart] exit_code` (75; `System.exit` on the server thread deadlocks against its shutdown
  hook). The result says whether the server comes back by itself (`supervised`, `plain`); who restarts a process is
  invisible from inside it, so the lever never pretends a restart. Only on a dedicated server (409 on GameTest and
  single-player); one at a time. `stop` anywhere else (a function line, under `execute`, beside another line, a script,
  a rule, a bot) stays on the deny list. Trial: 41–67 ms from halt to exit, restarted by a shell loop and a systemd
  unit with `Restart=on-failure`; unsupervised it exits 0 and stays down (`GmDecideGameTests.stopIsTheOwnersThroughTheWrapper`,
  `GmSafetyGameTests.deniedAndAllowedCommands`).

- GM datapacks (E6.3, ADR-8, `packs/DataPacks`): `file {path: "datapacks/<name>"}` reads and writes a pack as one
  document of the world's store, `<world>/almighty/datapacks/almighty-<name>.json` (`{"description"?, "files":
  {"data/<ns>/…": text}}`, at most 512 files and 1 MB; its history lives there, outside the pack, where vanilla would
  load it); the reloader writes it out to `<world>/datapacks/almighty-<name>/` with the running version's
  `pack.mcmeta` and, while the pack is enabled, reloads off the tick (E6.2), a removed pack disabled first. Writing
  needs `almighty.packs.write` and, below the owner, the kinds the pack defines decided with the writer's rights (G91, `EffectDecisions.decideKinds`: content kinds unless lifted, effect kinds by the allowance; `content.unchecked` refused; G121: a line that changes anything is the row `undoable.none`, the owner's first, since a pack's functions are never recorded; G125: function lines meet the deny list for every writer; G127: item modifiers and advancements' rewards are classified) (owner by default: a pack's functions run every tick at level 2; a request holding the
  row, or the owner's; the agent unasked never). The fence refuses Almighty's own data (`data/almighty/…`: every
  classifier tag, the base, notes; `data/<ns>/almighty/…`: effect tables, rights, profiles) and anything outside
  `data/`. Start-up data (G99, `DataPacks.startUp`: anything outside `DataPacks.LIVE`, the functions, recipes, loot
  tables, advancements, predicates, item modifiers and tags of static registries that vanilla's reload replaces live)
  is allowed and may act only from the next start of an enabled pack (on 1.21.1, tags of the data-driven registries reload live); `PackKinds` reads it as kind `code` (never granted below
  the owner), and the write's answer lists it under `at_next_start` with how to recover from a start it breaks
  (vanilla stops with its own message; removing the pack folder recovers). Hard-limits proposal G99: it was refused for
  the owner too, a result with no agent way. Enabling is the reload lever's `datapack enable "file/almighty-<name>"`; a pack written but not enabled is put on the
  world's disabled list, since vanilla enables a world pack in neither list by itself at start and on `/reload` (G11). The call's change points at the
  document, so `undo {change}` takes the pack away (or back). What its functions do on the tick is not recorded (undo
  reverts what the GM's own operations recorded; a pack's function is vanilla's work on the tick), so every line that
  changes anything reads `undoable.none` (`PackKinds`: any line that is not a read or chat), which the owner decides below the owner. `/almighty stop` (all) disables every GM pack
  (`GmRuleGameTests.aGmDatapackIsTheOwnersFencedAndUndone`).
  What a pack defines is classified from its document (E6.4, ADR-8, `packs/PackKinds`; on the server thread through
  `DataPacks.classifier`), so the kinds exist before anyone lifts the pack row: recipe results and loot item entries
  decoded by `ItemStack.CODEC` and read by `ContentLimits.item` (a loot function writing components or data is
  `items.custom`), each function line read by the effect reader (content limits included) at the owner's level
  with every content kind named (one collect pass finds every kind), a macro line `content.unchecked`,
  and the `#minecraft:tick`/`#minecraft:load` tags it joins and advancement reward functions (`runs`: `tick`, `load`,
  `reward`). A function runs as whoever calls it, so `@s` in a function line may be a player. Independent of who is online: a function line takes every
  kind its table entry names for any target (a `kill @a` written with nobody on is still `others.harm`). Classified once
  per document text (cached by its hash, so an agent's read never re-runs it), at most 2048 function lines and 50 ms of
  the server thread, the rest `content.unchecked` with `cut_short`; a file it cannot read answers `classified.error`. `file` write and read answer `classified {kinds,
  files, runs}`, and `/almighty check pack <name>` shows it (`GmRuleGameTests.aGmDatapackIsClassifiedWhenWritten`).

- Resource packs (E6.6, `packs/`; the one mechanism E6 adds: vanilla pushes and pops a pack but has no command for it):
  `pack {action: add|remove|read|list}` (below the owner its `prompt` may not speak as the server or a GM, G115); the state "active for whom" is the world document `packs.json` (`Packs`, through
  the document store: history, and the call's change points at it, so `undo {change}` puts the earlier text back and
  the reloader pops what is no longer active and pushes what is; `DocumentChanges.ownerOnly` lets the usual undo rules
  restore it); pack files are content-addressed and immutable, `<world>/almighty/packs/<sha1>.zip` (a zip, or built from
  `files` with no timestamps, so the same files make the same SHA-1; `pack.mcmeta` at the root, the running version's when `files` has none). A client says
  what it cannot show only in its own log, so `add` answers with `problems` (`PackCheck`, #745: broken pictures and sounds,
  names of files no pack has, the other version's way to give an item a look, a file an older pack has too, which the newest
  replaces whole); it warns and never refuses. Overlaps count only
  among packs someone has together. `keep: true` puts the files into the active pack of that name (null takes one out; its
  players and prompt stay unless given; a required pack asks for `required` again), so a second item joins the first without its bytes
  passing through a model; `read` shows a pack's text files, others by size. Vanilla re-sends
  nothing on reconnect, so a joining player gets every pack active for them again (`FeedListeners.onLogin`); bots get
  none. Rows: `almighty.packs` (admin), `almighty.packs.required` (owner: declining a required pack disconnects).
  Hosting (`PackHost`, `contributing/design/resource-pack-hosting.md`): on a dedicated server the game port also answers
  `GET|HEAD /pack/<sha1>.zip` (a sniffer first in each accepted connection, added to the listening channels' pipelines
  after start, no mixin; other HTTP paths are handed on unchanged for another mod's host; a request head of 8 KB within
  10 s, 30 s without write progress closes a download, 32 downloads per address and 1024 in all, else 503); a push names
  the host and port from the player's own handshake, or `[packs] public_url` (proxies, Minecraft-only tunnels, a CDN);
  `[packs] host = false` leaves the game port alone. Without either the push is skipped (`unreachable`). Tests:
  `PackHostTest`, `PackCheckTest`, GameTest `GmPacksGameTests`. Bedrock (Geyser) packs are the owner's `.mcpack`, not covered.
