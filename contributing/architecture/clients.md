# Programs on players' clients

The game master sends small JavaScript programs to the clients of players who have the client part, and hears what they
report. Package `clients/` is the server's side.

## The server's side

- **A program is a document of the world** (`clients/Program`): `<world>/almighty/client/<name>.json` holds whose clients
  (`"all"`, or accounts by UUID), the code, the live data and its maker (`Declarative.Creator`: agent, person, scope), in the
  world's `DocumentStore`, as resource packs are. So it has history, a call's change points at it and `undo {change}` puts it
  back, it travels with an export and it is there after a restart. The tool's words are those of `file` on
  `client/<name>` (`mcp/Tools.client` → method `client`) and `script {on, code}` (→ `client.run`); `clients/ClientMethods`.
- **One step brings a client to what it should run** (`Clients.sync`, server thread): it compares what the client was sent with
  what is for it now and sends `program.stop`, `program.put` (another start, told by `rev`) or `program.data` (the RFC 7386
  patch between the two data, `MergePatch`). A write, an undo, a revert, a pause, a lost right, a join: each changes the
  documents or what is held, then runs this step. `rev` is counted by the running server and only tells one start from another.
- **The answer is honest** (`Clients.report`): a write waits up to 5 s for its clients, then says who runs it (`running`), on
  whom not and why (`failed`: the client's error, no answer, not online: it starts when they join) and who has no client part
  (`without`), with `held` when it is on no client now. `read` and `list` say the same at any time.
- **A client is never believed** (`Clients.receive`): an event counts only from a player the program was sent to and while it
  runs there, a state only with the `rev` that was sent, a run's result only from the player who was asked. An event or a
  result holds at most 32K characters and 64 levels; one client passes 20 events a second (a burst of 60, `EventRate`), and the next
  event says how many were `dropped`. What a client says is its player's words (`untrusted`).
- **The stream `client/<name>`**: `running`, `event` (`emit`), `log` (`console.log`, field `text`) and `ended` (`reason`), each
  with the player, stamped by the server, and `by`, the maker's principal. Read by the maker, by a mind that serves that
  player and with `observe.lines` (`ApiStreams.reader`); a rule hears it by the same measure (`RuleActions.reads`).
- **A rule answers a program without a model**: `{"file": {"path": "client/<name>", "set": {"data": {...}}}}` in `then`. The template
  is filled value by value (`Declarative.fillJson`): `"{event.n}"` alone keeps its type, and a player's words never become part
  of the JSON around them.
- **Rights**: `almighty.client` (admin) for other players' clients, `almighty.client.self` (member) for the asking player's own.
  The gate reads whom the call names (`MethodNodes`); the method asks again with whom the program really reaches
  (`Clients.allowed`). Somebody else's program needs `undo.any`. Once a second (`Clients.tick`) each program's maker is asked again: a lost
  right, a paused agent or a paused scope takes it off the clients (`held`), and it goes on when that ends.
- **Scope**: kind `client` in `ScopeHolders`. A stop, `/gm stop` included, ends the programs of the scope in that tick.
- **Bounds**: 256 programs, 32 on one client, 256 KB of code and as much data (`CeilingsTest` gives each its reason).
- **A setting a player wants to keep has no mechanism of its own.** A program changes nothing in the player's files, and what it
  changed goes back when it ends; so a program that sets it, kept for that player, is the kept setting: laid over at each join, listed,
  undone and stopped like any other.
- Not undone: `script {on}`, which leaves no document.
- Tests: `ProgramTest` (document, patch, rate, a rule's filled data), `ToolsTest.programsOnClientsAreFilesAndScripts`, GameTest
  `GmClientGameTests` (sending and the answer, undo, forged and late messages, runs, whose rights, scope, rules, restart).
