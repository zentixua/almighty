# Client control

The game master runs JavaScript programs on the clients of players who have the mod. A program runs in a sealed box and reaches the
game through its parts. Player's side: `client/program/`; the messages: `ui/UiProtocol`.

## The box and its host

- **The box** (`client/program/Box`): QuickJS as WebAssembly, translated to Java classes by QuickJs4J, on the WebAssembly
  runtime Endive (Apache-2.0, 1.3 MB, nested jars; `client_programs` in `gradle.properties`). Chosen over Rhino, which fills
  the heap with one line, and over a sandbox of Java objects, which reflection escapes. A program has memory of its own (a Java
  byte array of at most 32 MiB) and one way out: a question in JSON. The engine asks Java for 13 functions, none of them
  for files or the network; `BoxTest` holds that list at every update of the library.
- **Its words** are `src/main/resources/almighty/program.js`: `data`, `on`, `emit`, timers, `console`. Everything else is a
  part (`BoxPart`, its comment is the contract), listed in `BoxParts`. A part's JavaScript shares the box with the program,
  so what must hold is checked in Java.
- **Bytes are a value** between the box and Java, both ways and for every part: `byte[]` here, `Uint8Array` there (`{b: base64}` in the question; the engine has it built in: 256 KB in
  9 ms, letter by letter 224). A question's bytes are not counted among its 1M characters.
- **Two threads, one at a time.** A program computes on a thread of its own and asks the client thread, which answers in
  `Box.serve`, once a frame, before anything is drawn. The game waits at most 0.2 ms for the next question, so a program that
  only computes costs it nothing, and one that asks a lot goes on in the next frame. The other direction, a function of the
  program the game waits for (`BoxFunction.call`), is the only wait that can be long, so it is counted.
  A call into the game that goes on asking such a function for 2 s ends with its program: the function throws from then on.
- **Limits.** A turn computes for 2 s at most; the processor counts it, waits do not. Together the programs get a fifth of a frame's time, 1 to
  10 ms. Functions the game waits for: 2 s at once, a quarter of the time lasting. 20 events and log lines a second go out. At most 16
  programs. The one past a limit ends, with the reason in `program.state`; an uncaught error ends a program too, with its own lines.
- **One run for life.** A run of the engine for each turn leaves about 1.8 KB behind, and a box of 16 MiB was full after 8,700 to
  14,388 turns. So a program is one run that asks for its turns. What crosses between Java and the box is let go as well: an
  object once 8192 others were used since, a function once Java's garbage collector took it. The engine has neither
  `FinalizationRegistry` nor `WeakRef`, hence the count: a listener that gets an object with every frame fills it within seconds, so all of them
  must fit beside the program's own (`BoxTest.theObjectsOfEveryFrameFit`).
- **Out of memory** the engine has none left for an error either: it throws `null`, or its run just ends. Java sees that the memory is full
  and says so (`Box.reason`).
- **The host** (`Programs`): starts, feeds and ends boxes as `program.*` messages say. A `put` replaces what runs under its name,
  whatever its `rev`. All of it ends with the connection, and each part's `close` puts back what it changed. The engine starts at
  joining, off the render thread: cold, it takes up to 2 s.
- **Windows and keys.** A screen opened during a program's call is that program's (`Box.active`; later work of a call runs in
  `Box.as`). Esc closes it by the key's state, not by the screen's word, and for 2 s the program can open none, unless the
  player presses one of its keys. A program hears only the keys it named, and only while no screen is open.
  A key that a mapping of the game or a mod has is the player's own (`Keys`, `ClientMc.takes`): the program does not hear it, and its `running` carries a
  `note` with the mapping and free keys near it, sent again when the player binds keys anew.
- **The player's say**: `programs.from_servers` in `almighty-client.toml`. Off, the client's `hello` leaves out `program` and
  everything ends. The pause menu lists what runs, each with a Stop (`ProgramsScreen`).
- **Messages in pieces.** A payload holds 8192 characters; a longer message travels in several (`UiProtocol.pieces`,
  `Pieces`), up to 1 MiB to a client and 64 KiB to the server. `UiProtocol.json` reads both directions strictly and
  refuses nesting over 100 deep: Gson writes and copies by recursion.
- **Tests.** `BoxTest` has every promise of the box, without the game. `tools/client/programs.py` runs the hostile programs of
  `tools/client/attacks/` on a real client in CI, beside a witness program that measures its frames. An attack of your part is one
  more file there; its first comments say how it must end. Its time is counted in frames as well as in seconds: a program's
  questions are answered in a share of each frame, so on a machine that draws few it gets on slowly.

## The door into the running game, and its guard

The part `game` (`client/door/`): any class, object, field, method, constructor, list and event of the game and its mods, by
name, as Groovy has them on the server. No list of reachable things exists; what is shut stands in `Reach`, each with its reason.

- **`Door`** does the operations by reflection, on the client thread; **`Values`** carries values. An object goes to the program as
  a handle to a `Ref`, which only Java makes, so a program cannot pass its own list off as the game's. A function of the
  program becomes any interface with one method (an object of functions: any interface). `Values.ask` is the one
  way the game asks a program, whatever stands in the method: on the client thread at once; from another thread through the client's, waited for
  only where an answer is needed, 1 s, and never again after one came late (the client thread may be waiting for the one that asked). After the program's end it does nothing. Of a field and a method of one name the class' public field is shown, but a
  record's and a flag's method: other mods open such fields (`Door.shows`); `#name` is always the field.
- **`game.js`** is JavaScript's side and the helpers for events, settings, commands, screens and keys: a few lines each, through
  the same door. New needs go there, or into the game master's own program, not into Java.
- **In any method** (`Hooks`, `game.hook`): `Rewriter` starts every method of the game and its mods with a question: is something in this class hooked
  (one read of a static field), is it this method (`invokedynamic`, linked the first time). Then `Hooks.run` asks the program, runs the same method past
  its question, and asks again; so the original is not the program's time, and nothing is loaded twice. Without a question: Almighty's own classes and the box's engine (`Rewriter.BOX`), every method of a class that works on raw memory
  (the guard asks an image for its size, `Guard.part`), and no such class is extended; constructors, class starts,
  abstract, native and bridge methods, classes older than Java 8, methods that would grow past the 8000 bytes Java compiles, and each method that itself
  holds a question of the guard. An agent (retransformation, ByteBuddy) was not wanted, Mixin works only as a class is loaded.
  The question's texts are shared between classes as far as Java lets them (the method's own name, its `this` as any object, a descriptor only beside another of that name).
  With nobody hooking, in the Open Skies pack on 1.21.1 (about 100 mods, 84,000 classes, a processor of 4 cores that draws too; 3 and 4 runs against the same without hook points): 2 to 3 s more of 62 until the
  world is joined, 29 MB more of class metadata, 1 % more memory in use; frames, ticks and the making of chunks as without, within the runs' own spread (5 %). Leaving out the 9,855 methods of the game that only hand out a field
  gave nothing that could be measured, so they have one too.
- **What a program gives the game** goes to a caller nobody holds: a hook's answer, a function's, a method's of an extended class. `Guard.touch` is
  the one place for all, `Given` keeps it: while the asking method and the two of the game above it run (Java's own frames do not count), they are
  refused at every way out what a held thread is, and a function of the game's made there goes on by the same rule wherever it runs (`Hooks.Games`): steered, not held, and heard by hooks, for a player's collision asks through one. A number or a yes is refused only where something would be written, sent, started or taken from the clipboard (`Guard.WAYS`): in a pack mods use reflection and read their own files all the time, and a refusal there broke the game; the game's own sending and reloading goes on (`Guard.alone`). After more than a number
  nothing is said for the player until the player's key at work ends. A text is known by its hash, the last 200,000 at least, until the program ends: as a command, on its way to the clipboard, or put
  into a line at once, it is still the program's. Refused, the program ends. A method with arguments a program changed, or with an array or a list of the game's it wrote into meanwhile, by whoever's method, runs held (`Hooks.wrote`, `called`).
  A setter it calls on an object of the game's own is as at any other time: a known limit, like a field.
  Not taken as an answer: closed classes, packets, reflection's objects, also one level deep in arrays and lists (`Values.given`); nor a stream to write into that the program did not make (`Values.writes`).
- **Silent hooks** (`Hooks.run`): after 3 s without a frame till the next, below any frame of Almighty's (the guard, the player's list of programs, a program's own calls), while the player's own line
  is being sent, after a method that read the clipboard, on a thread with the microphone, on the single-player server's threads. What the programs' turn,
  the keys and the server's messages come through (`Hooks.lifeline`, learned from the stack) is never left out. Esc held for 3 s ends every program that hooks.
- **Extended classes** (`Extended`, `game.extend`): a hidden class beside its parent, made with the loader's ASM; it holds only questions to the program.
- **Final fields**: an object's own, by reflection; not where a constructor asks the guard (`Rewriter.asks`), nor a record's or a static one, which Java keeps.
- **Numbers that shape raw memory**: a size, an offset or a table that a raw class reads (`Addresses.feeds`; whole numbers alone: mods round places all the time) is neither written nor hooked nor answered by an extended class; such a table reaches a program as a copy.
- **Put back at the end**: every field and array element a program wrote, unless the game itself has written there since; every
  setting by its own setter. Meanwhile the player's `options.txt` is written with the player's values (`Kept`, `OptionsMixin`),
  so a save in the middle or a crash leaves nothing behind. `game.atEnd` adds a call of the program's.
- **`Guard`** keeps the computer out. A thread is *held* while it runs what a program asked for. `Rewriter` puts a question to the
  guard before every call of the game and its mods that leads out of the loader's classes: files, network, processes, threads,
  reflection, class definition, clipboard, microphone, native code. `Exits` lists what is inert; a library or JDK class not on the
  list is a way out, so an unknown one is closed. A lambda or task made while held is held wherever it runs, and so are the
  player's clicks in a window a program opened.
- **Left for later**: the game goes by itself to an address in its server list. `Words` remembers the words programs brought, and a
  host made of them is refused to the unheld game too. A place is known with its port: a host looked up or gone to before opens none of its other ports. A datagram is refused only to a place a program's word names, and never to one the socket has heard from: a voice mod reaches players at home.
- **Memory**: a method that passes a `long` on to a class that works on raw addresses is closed (`Addresses`, read from
  the bytecode): such a number would write past every check in Java. Such a class itself may only be asked: of its methods those are open that, with all they
  call, write nothing, touch no memory and answer with a number, a truth value or a text (`Addresses.asks`: the window's size, an image's), and so does what a raw class below puts in its place; its fields are read-only,
  and those of other kinds shut. Its other methods stay shut even without an address among their values: some trust a length or a place they are given.
  A class that keeps a handle of a native library is one of them: where a number given to native code comes from is followed back through the method, and the field it stood in is
  shut (`Addresses.handles`: the window from 26.3 on, the sound library, fonts). An array of numbers that a raw class goes by reaches a program as a copy (`Reach.given`).
- **The memory of a mesh**: its writer goes by a layout and a place that others can change, so `Rewriter.memory` and `mesh` put questions there, for the game's own meshes too: each part lies in
  its vertex, the memory has not moved since the vertex was begun, there is such a piece, its size reckoned without an overflow through whatever locals, in other mods' classes too (`Addresses.reckoned`); a layout is measured as it is made (`Guard.layout`); a sorter answers with the numbers of the points it was given. A program's call gives back or empties only what the same call made (`Guard.back`; the game's own method with a program's arguments gives back as ever, `Guard.lend`), and
  takes no piece where another thread works. What a held call does not give back stays taken until the game does it itself. What else other mods' own writers over raw memory do is not covered.
- **What lies in bulk** crosses as a copy (`Bytes`): the pixels of an image, always RGBA, an array of numbers, a stream; back into an image by `paint`, into a parameter that is an array of the same kind
  of numbers; at most 12 MB at once, in pieces of 1 MB from one snapshot Java holds: in one go a full HD frame's text alone would fill the box. A stream is read on a thread of its own, held, and waited for
  1 s at most. Past that nobody touches it, for readers of one jar share what a close or an interruption would spoil: its reader closes it at its end. One that never ends costs a thread and its
  hold, which keeps the guard's checks from their short way, and is one of the 4 its own program and the 32 all programs may have. `png` copies the pixels (at most 8 million) and makes the picture on another thread: a promise. Every place is checked there or by the game's own checked method. A buffer of `java.nio` is refused, also as a value given to the game: the game may have freed it, and nothing in it
  says so. An image's memory is given back by `close` only if a program's call made it (`Guard.marked`): another may be in use on another thread. Reading and
  giving back take one lock (`NativeImage.close` is made synchronized): it frees first and forgets the place after. Where the game itself trusts numbers that a program can have set, `Rewriter`
  asks before the native call (`Guard.whole`, `part`): a frame larger than its image, the card's row settings, a part outside an image.
- **The player's own**: the account token (hidden in every text and error, `User` gives a held thread nothing), chat and commands in
  the player's name and what changes or reads the world with an operator's rights (refused at `Connection.send`), joining a server.
- **A window of a program's** is one it made, brought to the screen or wrote into (`Guard.mark`, `shown`), and one with a text field a program typed into
  (`Guard.typed`, `Windows`), until the field is emptied. The player's keys and clicks in such a window are held, but the game goes on: a packet in the player's name is
  dropped (`Guard.said`, `packet`; a chat line before it is signed: `line`), the player is told above the hotbar, and the window closes as ever. Any other refusal ends the
  key, not the game (`Guard.refused`).
- **Laying the display out anew** is the game's own work whoever asks for it (`Guard.own`): mods answer it with libraries of their own. A program's window in it is laid out held.
- **Whose a text is** stays with the field when a window makes its widgets anew (`Guard.rebuild`); an empty text is nobody's.
- **Lines for later** are refused where they are made: the history of the chat and its file (`Guard.kept`; a program gets a copy of the list), a draft, what Tab offers, a click that acts
  as the player (`Guard.click`). A command a program's line suggests is typed into the chat as the program's (`Guard.clicked`): the game suggests by itself too, so the making goes through.
  A line a program makes has no insertion for a shift-click. What Tab takes into the line is a program's where programs brought every word of it and it is more than one name or id (`Guard.suggested`): one name is the player's pick.
- **Not held in the chat**: a sign's or a book's text written straight into its arrays and lists (text without rights); a sign a program typed into stays the program's until it is closed;
  the line the chat keeps while the arrows walk the history (`ChatScreen.historyBuffer`). On 26.x the player's own unfinished line is no draft any more when a program's window
  takes the place of the chat.
- **Its place in the loader**: behind Mixin, put there by our Mixin plugin before the game's first class (`NeoForgeGuard`,
  `FabricGuard`). It needs no agent, flag or Unsafe, but it does reach into one private list of each loader. Where that fails, no
  class is seen and the part says it is shut: `Rewriter.stands`. Half a second at start; NeoForge 26.x logs that
  `almighty:guard` handles all classes, which is so. A check while nothing is held is one read of a counter. What each loader asks
  for: no frames computed anew (a class with an absent optional dependency would no longer load); on NeoForge a library with a module-info of its own
  reads our module (`NeoForgeGuard.reads`); on Fabric the loader stands in its own list of mods and is a library all the same.
- **Between game versions** the guard's lists of names are what goes silent: `Guard.SPEECH` (packets), `Rewriter.INPUT` (keys, clicks,
  typed text, the window's size), `Exits` (from 26.3 on links and folders open by SDL, not by a process; from 26.1 on NeoForge's packs
  read mods' files by the loader's `JarContents`, open for reading alone and shut to the programs themselves). Compare them at each new version.
- **What it is not**: a wall proven complete. It is a list of exits inside one JVM, attacked by hand and by tests, not fuzzed. A mod
  that starts a fixed program of its own from a planted number, or a fault in a graphics driver, is outside it.
- **Tests**: `GuardTest` (the rewriting, on a class like a mod's, and on every class of 1.21.1 as Mojang ships it: a development client runs other bytes, so only this shows a
  class that no longer loads for players); `src/clienttest`, a mod that runs programs beside the packaged jar
  with its Groovy, on a real client in CI's full build, and in a PR that changes the client part (`scripts/check_dev_runs.sh <node> tests`): what must work, what must be
  refused, and from outside the game's folder and a port nobody may knock on. An attack is a line `refused('name', () => ...)`.


## Pictures and data by name (`media/`)

- **A file of the tree whose bytes lie apart** (`documents/Media`): the text of `media/<name>` is one line of JSON with the kind, pixels,
  bytes, address and SHA-256; the bytes are `<world>/almighty/media/<sha256>`, immutable, as a resource pack's are. So listing, readers,
  history, both undos, `base`, purge and export are `FileTree`'s, and no read brings bytes to a model. Bytes that no text names, a kept
  version's included, go with a purge and when the 512 MB are used up (`Media.sweep`). They are the world's, as programs and packs are.
- **`{url}`** is read by the server through `web/Fetch`, up to four redirects, each address checked as the first, for whoever holds
  `almighty.web`; never on the server thread. `file` and `pack` are served from the pool of waits for it. A name that says picture over
  bytes that are none is refused: an address often answers with a web page. The kind is read by hand (`Picture`): no graphics library on a server.
- **On its way** (`clients/MediaParts`, `client/program/MediaFiles`): the client asks for a file part by part (`media.get`, 256 KB each), the next once it has
  the last, so the server keeps nothing of a transfer and a slow line has one part ahead. Eight parts a tick for all
  clients (a question for a hash alone carries no bytes and does not count), 16 MB at once and 2 MB a second for one; a client that runs no program gets none.
- **The other way** (`media.put`; `client/program/MediaPuts`, `clients/MediaPuts`): the client offers a file (`media.put`), the server asks for part after
  part (`media.want`, 128 KB, one a tick) and says what it wrote (`media.done`). A part nobody asked for is dropped unread (`ui/Incoming`), so what comes
  is the server's choice: 8 files at once, one of a client, the others wait; a silent or too slow one loses its place. The whole is written by the call an agent
  makes, `Dispatch.invoke("file")` as the program's maker, with a `Caller` whose calls count for the client and not against the maker (`CallChecks.rate`): rights, pause, journal and undo are that call's. Bytes go
  into it by a ticket (`Media.arrived`), so nobody else can say that a client sent them. What one program on one client hands up within a minute is one
  change (`RuleChanges`), so a flood does not push others' changes out of the journal.
- **What a client may put**: the text says `player` and `program`; one that is there is replaced only by the same player's client
  (`Media.over`), so a hostile client reaches no file of the game master's or of another player's. One client has 64 MB, 64 names and 256 contents,
  all of them 256 MB of the 512 and 1024 contents: the oldest earlier ones go first, with their copies for the journal's undo (`Media.trim`). At most one a second, 20 at once.
- **Measured** on a real client (1.21.1, 1 MB of noise, a line throttled to its upload rate, 20 ms each way): 1.8 s at 20 Mbit/s, 2.3 s at 10, 3.0 s at 5, 5.6 s
  at 2, 9.7 s at 1; a program's event sent meanwhile came at most 0.11, 0.17, 0.25, 0.6 and 1.1 s late, for one part is ahead of it and never more.
  8 MB on one machine: 11 s, the longest frame as without it.
- **Shown to a model** (`Media.shown`, `documents/Shown`): `file read` of a picture gives `png_base64`, which MCP hands on as an image, its longer side 1008 pixels
  or `size`; read by ImageIO, so no WebP (`not_shown` says so). A text comes as itself, in pages, its line in `file`. On the server thread: the line alone.
- **A file with readers** goes to a client only if the player and the maker of every program and one-time run on it now may each read it
  (`Clients.listeners`, `FileTree.serves`): any of those programs could tell its maker. The client drops such a file whenever a program starts and asks anew
  (`MediaFiles.joined`). A page already open goes on showing its picture. Who would not get a file is told only that some file changed.
- **Never in the tick**: a write or a read of bytes on the server thread (a rule's `then`, `gm.sync`) is refused with the working way named; a rule changes a program's `data`.
  The client keeps 64 MB by hash, in memory, until the connection ends.
- **Another version**: after a write, an undo or a purge the server says `media.changed`; the client asks with the hash it has, fetches what is new,
  then gives the name another address (`Loader.resolve`: `media/a.png#1`), so the engine sees another picture and the old one stays until then.
  A program that has read one hears nothing: write its `data` too.
- **Reading**: a page by `src` and `url()`, on the engine's worker, which waits; a canvas gets one only once it is there. A program by the part `media`
  (`text`, `json`, `bytes`, 2 MB: its memory is 16). A pack by `{file: "media/<name>"}` in its `files`.
- Tests: `MediaTest`, `MediaFilesTest`, `FetchTest`, `PageLoaderTest`, `BoxTest.readsTheServersFiles`, GameTest
  `aFileByNameReachesAClientThatRunsAProgram`, `aWebAddressNeedsTheWebRight`, `client_tests/media.js`, `canvas*.js`, `sound.js`, `pages.js` on a real client, `ToneTest`.

## The server's side

- **A program is a document of the world** (`clients/Program`): `<world>/almighty/client/<name>.json` holds whose clients
  (`"all"`, or accounts by UUID), the code, the live data and its maker (`Declarative.Creator`: agent, person, scope), in the
  world's `DocumentStore`, as resource packs are. So it has history, a call's change points at it and `undo {change}` puts it
  back, it travels with an export and it is there after a restart. The tool's words are those of `file` on
  `client/<name>` (`mcp/Tools.client` → method `client`) and `script {on, code}` (→ `client.run`); `clients/ClientMethods`.
- **One step brings a client to what it should run** (`Clients.sync`, server thread): it compares what the client was sent with
  what is for it now and sends `program.stop`, `program.put` or `program.data` (the RFC 7386
  patch between the two data, `MergePatch`). A write, an undo, a revert, a pause, a lost right, a join: each changes the
  documents or what is held, then runs this step. Every `program.put` has a `rev` of its own, so a late word about an earlier one is not
  taken for this one. A program's message is made once for all its clients, and at most 2M characters of them go out in a tick; the rest
  follow in the next ones (`Clients.tick`). A client gets its programs once in a connection: a repeated `hello` is sent nothing again.
- **The answer is honest** (`Clients.report`): a write waits up to 8 s for its clients, then says who runs it (`running`, with the client's `notes`), on
  whom not and why (`failed`: the client's error, no answer, not online: it starts when they join) and who has no client part
  (`without`), whose player sees nothing of its page and why (`not_shown`: `PageSeen`), whose page is `hidden`, with `held` when it is on no client now. `read` and `list` say the same at any time.
- **A client is never believed** (`Clients.receive`): an event counts only from a player the program was sent to and while it
  runs there, a state only with the `rev` that was sent, a run's result only from the player who was asked. An event or a
  result holds at most 32K characters and 64 levels; one client passes 20 events a second (a burst of 60), and the next
  event says how many were `dropped`. What a client says is its player's words (`untrusted`).
  Before any message is read it is counted (`ui/Incoming`): 128K characters a second and as many at once for one client's
  events, and as much for all the rest (parts of files that were asked for apart), so a talkative program silences neither voice nor states and answers. Past that a message is dropped
  unread and whole, and dropped events are in the next one's `dropped` (`GmClientGameTests.aFloodCostsNextToNothing`).
- **The stream `client/<name>`**: `running` (with `page`: its place, size, what of it is visible), `page` (that again, when it changed after), `event` (`emit`), `log` (`console.log`, field `text`) and `ended` (`reason`), each
  with the player, stamped by the server, and `by`, the maker's principal. Read by the maker, by a mind that serves that
  player and with `observe.lines` (`ApiStreams.reader`); a rule hears it by the same measure (`RuleActions.reads`).
- **A rule answers a program without a model**: `{"file": {"path": "client/<name>", "text": {"data": {...}}}}` in `then`. The template
  is filled value by value (`Declarative.fillJson`): `"{event.n}"` alone keeps its type, and a player's words never become part
  of the JSON around them.
- **Rights**: `almighty.client` (admin) for other players' clients, `almighty.client.self` (member) for the asking player's own.
  The gate reads whom the call names (`MethodNodes`); the method asks again with whom the program really reaches
  (`Clients.allowed`). Somebody else's program needs `undo.any`, and so does a
  name whose removed program was somebody else's: its versions are still there. `list` tells a member what runs on their own client and
  nothing another client said. Once a second (`Clients.recheck`) each program's maker is asked again: a lost
  right, a paused agent or a paused scope takes it off the clients (`held`), and it goes on when that ends.
- **The owner's switch**: `clients.enabled` in `config/almighty-common.toml`, read live. Off: every kept program ends on its client within a
  second (`held` says why; one run once ends by itself within 30 s, its answer no longer taken), none starts and `script {on}` is refused; they stay documents and run again once it is on.
- **Scope**: kind `client` in `ScopeHolders`. A stop, `/gm stop` included, ends the programs of the scope in that tick, and nothing
  runs in a stopped scope: what an undo brings back into one joins its maker's own (`Scopes.back`), which that person's next stop reaches.
  A program run once is not reached: the messages have no stop for it, and the client ends it after 30 s.
- **Bounds**: 256 programs, on one client 6 of its player's own and 6 others (the client part runs 16, those run once
  among them), 256 KB of code and as much data (`CeilingsTest` gives each its reason).
- **A setting a player wants to keep has no mechanism of its own.** A program changes nothing in the player's files, and what it
  changed goes back when it ends; so a program that sets it, kept for that player, is the kept setting: laid over at each join, listed,
  undone and stopped like any other.
- An event names its program, not its start: one sent just before a new `program.put` counts as the new one's.
- Not undone: `script {on}`, which leaves no document.
- Tests: `ProgramTest` (document, patch, rate, a rule's filled data), `ToolsTest.programsOnClientsAreFilesAndScripts`, GameTest
  `GmClientGameTests` (sending and the answer, undo, forged and late messages, runs, whose rights, scope, rules, restart).

## What makes a game slow, and what a player did not see (`diagnose/`, `client/diagnose/`)

- `diagnose/Profile` records one thread with Java's own recorder (`RecordingStream`) and answers plain maps: laps (a
  client's frames, a server's ticks), time, slow laps and garbage by mod, memory, processor load. `diagnose/Blame` turns a
  stack into a mod: the innermost method that belongs to one answers, the mods around it are the `chain`. A class goes to
  its mod by `Platform.modOf` (NeoForge: the loader's scan data by package; Fabric: which mod holds the class file); a method a
  mixin put into another class carries Mixin's mark `@MixinMerged` with the mixin's name, and the mixin goes to its mod.
- **What is recorded is fixed in `Profile`**, no caller chooses: Java's ready `profile` set also records environment variables
  (`ProfileTest.recordsTheseEventsAlone`). The JVM's command door (`DiagnosticCommand`, `jcmd`) is not used and never passed
  through: it loads native agents and writes files.
- The recorder works through a folder of its own under the temporary folder: its file goes when the recording ends
  (`ProfileTest.leavesNoFile`), the empty folder when the game ends. Nothing is uploaded. A killed game may leave the file.
- A thread's first allocation sample carries everything it allocated before, so it is left out.
- Limits: 64 stack frames (Java's default, set only at launch), so a deep chain may lose its outermost mods; Java and native code are
  sampled apart, so percentages are rough while the order holds.
- `client/diagnose/DiagnosePart` is the box's `diagnose`: `profile(seconds)` for the render thread and `system()`, the game's own
  crash-report system section, the person's home folder shortened to `~`.
- The server: a script calls `Profile.record("Server thread", seconds)`. `/jfr` writes a file no agent can read, spark's profiler
  has no interface and uploads its result.
- **The record of what was** (`diagnose/Seen`, `Span`, `Hidden`; `client/diagnose/Recorder`): "it lagged" and "I did not see it" come after the moment, so
  it is kept all the time, on the stream `seen/<player>`, one event a minute (about 1.5 KB with much hidden). The client part sends a row each 5 s (`seen`): the spread of `Profile.FRAMES`' lengths and
  counters the game has anyway. 5 s, because a rate that falls for a few seconds and comes back is gone in the average of a minute, and frames over a bound never show it.
  The card's share is vanilla's own sampler (F3's "GPU"), which `CardMixin` lets run without F3. `pace` times one small fixed piece of work each second: the only sign a
  program gets that the processor itself runs slower. Java's recorder is not used here: it samples stacks all the time and writes files.
- `hidden` is one reading of the client's state (interface, chat, volumes, particles, outlines), not a check for each thing sent: whatever a server sends meets the same state. What a
  client cannot know is what it is not sent: `Seen` compares the glowing entities with the game's own lists of who is sent what (`ChunkMapAccess`,
  `TrackedEntityAccess`), for players without the client part too. A mod may draw a far player where the game sends none (LOD Server Support does): a figure without outline or team.
- A client says numbers and known names, never text; read as a person's lines are (`observe.lines`, a mind that serves them, themselves). One who reads ends the minute that runs once it is 15 s old (`ApiStreams.told`).
- Kept without the columns' names and the reasons' words, which `Seen.shown` adds for a reader, and without places; who was hidden and how far away only with `observe.players`. All `seen/*` count as one stream when the
  log is full (`Streams.seen`). A rule's maker needs `observe.players` too.
- Not told: that no outlines are drawn at all (from 26.1 no version answers that for both loaders); a sound or particles dropped for their distance; whether another mod leaves out a body the game would draw.
- Tests: `SpanTest`, `GmClientGameTests.whatAPlayersGameWasLikeIsKept`, `anOutlineOutOfReachIsTold`.
- Tests: `src/slowmod` is a planted slow mod, a mod of its own on every loader: GameTest `GmProfileGameTests` (its own code, a
  mixin, garbage, freezes, nothing). A client with it: `./gradlew :<node>:runClient -Pslow=IN_MIXIN`.

## Without our part: what a plain client answers

Most of what a program shows, vanilla shows too (HUD from boss bars and pack fonts, dialogs, chest windows, a display entity as the
camera, `/posteffect`); the note `every_client` teaches it, with what replaces what for a player a call names in `without`.
Nothing of ours draws there: commands, `packs/` and rules do. Ours is only that rules hear the answers vanilla's own server
code receives and no loader hands on:

- **A dialog's button** (26.x): NeoForge's `CustomClickActionEvent`; on Fabric `CustomClickCallback`, fired by `CustomClickMixin`
  after our own long-text box, under the same names (`identifier`, `payload`), so one rule reads the same on both.
  A rule names our Fabric callbacks' arguments as they are written because the Fabric build keeps parameter names (`-parameters`).
- **A click in a window** (every version): `ContainerClickEvent` / `ContainerClickCallback`, fired by the common `ContainerClickMixin`
  where vanilla is about to act on the click, so every kind of it (shift, number keys, drop) is heard and a cancel leaves the items
  and shows the client its window again. Its place is the block the slot belongs to, if any: a rule below the owner cancels only there.
- **A resource pack loaded or not**: `game/pack` (`ResourcePackMixin`, `Packs.answered`), one event for each push, so a menu waits
  for its pictures. Only for packs the server sent that player.

NBT an event carries (a dialog's payload, an item's mark) is read by its fields (`script/Json.data`), the payload's whole decimals as whole numbers: a
slider sends 3 as 3.0. A payload that fits no command is an error told, never counted toward turning the rule off: any client can send one. A click on something shown is no act in the world (`GameEvents.click`): a rule that cancels it and does anything
else is not told to the player as having stopped them.

Tests: `GmRuleGameTests.aDialogsButtonReachesARule`, `aClickInAWindowReachesARule`, `GmPacksGameTests.aPackFollowsItsDocument`.
What the client itself shows is not testable there: the commands and scripts the note prints are run on plain clients of the oldest and
newest version when it changes.

## Pages (`client/page/`, `web/`, `web/js/`)

- **A program's DOM is in the box, its picture outside.** `web/js/page.js` puts a standard DOM (Remote DOM), Preact and htm in
  the box; what changes goes out as records in one `dom` call a turn. `client/page/PageTree` applies them to a document of
  the engine and sends its events back; the box's own DOM finds the listeners. So `preventDefault` comes too late to stop the engine.
- **An element is spoken of only while it is in the page**: what is set or drawn before waits in the box. One moved within a turn
  stays the same element here, with its picture and value (`PageTree.put`); one that comes back in a later turn is built anew, and a
  field is told its value again.
- **The engine** (`web/`) is ApricityUI, cut and relocated by `scripts/sync_apricity.py` from a pinned commit; its
  folders are named by the game versions that share a file (`gradle/web.gradle` picks a node's). Change it in the script only.
  Files that say "Written for Almighty" are ours. After `web/js/`: `npm ci && npm run build` there, and commit the bundle.
- **`BoxPart.scripts`**: the libraries are compiled to QuickJS bytecode once a session, as the player joins, and run before the
  program: bytecode cannot be run from inside one. A program that names none of a page's words does not load them.
- **What a page cannot do**: `web/loader/Loader` is its only way to bytes, and knows resource packs, `data:` and the server's `media/` alone (fonts:
  packs alone, as native code reads them). The engine's network, file dialogs, sound, links, frames and scripts are not in the
  copy; the script stops if a file still names one. Only the methods listed in `PageTree` can be called on an element.
- **What a page may cost**: `LayoutClock` counts its layout, its changes (each step of a canvas by itself) and its questions on the
  game's thread together, one second at once and a quarter of the time lasting, for a hidden page as well; of a frame's drawing only what is over 50 ms.
  `PageTree` holds elements, their nesting, all their letters, and weighs each step of a canvas before it is done (`weigh`: lines times height, clips, words), as a step cannot be cut short; `Pictures` the size of a picture, all pages' pictures together, at most half for one page
  (what no page asks for goes; a picture without room is not shown), a page's canvases, shadows and dashes; `PageGuard` the layers of opacity, filters and
  masks.
- **A canvas counts in its own pixels**, whatever its size on the page; the engine keeps several for each where the screen is finer (`Canvas.fine`), and
  `CanvasPixels` reads and writes them as the canvas's own, so that what `putImageData` put in comes back exact. Files are made by Java's own writers, in memory
  (ImageIO's short way goes over a file). Beside the page, and under a filter that would else be too much, one pixel is kept for each. A filter weighs every kept pixel once for each function: 40 to 130 ns each here, hence `MAX_FILTERED`.
- **What scripts expect by habit** (`web/js/web.js`): the window is the global object, forms, pointer events out of the mouse's, `Element.animate` out of generated `@keyframes`, storage, small
  words of the platform. Selectors are css-select's (Remote DOM's own know neither lists nor `:is`). Boxes to tick, bars, `<dialog>` and the like are drawn by `global.css`. Round gradients are painted by
  `RoundGradient` as a picture of the box, 512 pixels at most a side: at once while they take under 8 ms of 50, so that one that turns does not blink, else on the picture threads. `client_tests/habits.js`; what is missing stands in the note `client_pages`.
- **Several pages** (`page.create()`, 64 in all: one in which nothing moves takes 0.12 ms of a frame): one `Page` part, a `Sheet` for each document with its place. In the box they are further bodies and heads of the one DOM, so a
  record names its page by its element; one that goes to another page's body is moved there as it is, a canvas with its drawing (`PageTree.moved`). What pages may cost and hold is the program's, not each page's: `Owner` for the engine's accounts, `PageTree.Load` for elements and
  letters. What a player has of each is told by its number (`page` in `program.state`; the first has none).
- **Beside the page**: a canvas or an `<img>` a program draws on, loads or reads without having put it in the page goes into an unseen element of the head
  (`beside` in `page.js`), so it is an element like any other. So does a canvas that left the page, with the elements it left in, if they are few: they count among the page's. Whether the program still holds it cannot
  be known (the box has no `WeakRef`): the 64 used last stay, and without room `Pictures.canvas` lets go the one longest unused. Drawing on one let go ends the program with the reason, never on a blank one in silence.
- **Bytes**: a part hands them over as letters 0 to 255 (`Page.Bytes`, `take`; the other way `give`). `URL.createObjectURL` keeps them in `Loader` behind an
  address nobody can guess, until `revokeObjectURL` or the program's end, 16 MiB a program.
- **Sound** (`page/Sounds`, `web/js/sound.js`): each is a `SoundInstance` of the game's engine in the master category, so the player's volume is the game's own work.
  The engine drops all sounds when the player changes worlds, headphones or mutes the game, so each tick what should sound and does not is started where it is by now.
  In the single-player pause the sounds stand still, and the program's own clock (`performance.now`) does not: its `ended` may come early then. The engine asks for samples by a resource pack's name; `SoundBufferMixin` answers for ours, the same on both loaders (their
  hooks give a stream, not a whole buffer). Up to 10 s a sound lies whole on the card (247 places), a longer one is unpacked as it plays (8 places). ApricityUI's own player opens a second sound device
  past the player's settings, so it is not taken. The box keeps the time and raises the events; the engine is not asked where it is, for it reads up to 4 s ahead.
  Ogg by the game's reader, MP3 by JLayer (0.1 MB, nested), WAV in `SoundFile`. `Tone` is the part of Web Audio a tone needs, reckoned as it plays; one
  that lasts takes a change as it plays, a fifth of a second later (four short pieces are given ahead), one that lies on the card begins anew from there. To hear a test run: `ALSOFT_CONF` with `drivers=wave` and a `file` under `[wave]`.
- **An SVG** has no end that could be reckoned before it is drawn, so a canvas draws only one the picture threads have drawn already (`CanvasPixels.svg`).
- **What the player has of a page** (`Seen`): it is looked at four times a second until something of it was seen (`web/render/Visible`: the boxes and
  clips the painting goes by), and each change is told with `program.state`; the program's start is told with the first word, a bounded time later.
  A window in which nothing can be seen for 2 s is closed, whatever the page does: it would hold the player's mouse and keys for nothing. Only time
  counts in which it was drawn, the program waited and no picture was on its way (`Wanted`); at most 10 s otherwise. Hiding it starts no new count.
- **Pictures**: the game's own reader takes PNG alone, Java's ImageIO the rest, on the engine's picture threads (half the processors, at least two; a JPEG of 8 million pixels: 0.1 to 0.2 s, in
  passes 0.6 s; the game sets AWT headless, so no window system starts). WebP, moving ones too, by `org.glavo:webp` (0.1 MB, nested). A camera's turn (EXIF) is applied as a picture is unpacked, for pages and canvases alike.
  `Pictures.check` refuses by the header, before anything is unpacked. `Wanted` has what a page asked for (`<img>` and styles) and does not have:
  the whole set is told with the reasons whenever it changes (`pictures` in `program.state`, `not_shown` in the answer), and each is logged once. Only Java's own
  readers of PNG, JPEG, GIF and BMP are used, chosen by the file's first bytes: another mod's reader has limits nobody here knows.
- **Where the copy differs from ApricityUI**: an `<img>` has its natural size and proportions, and its `width` and `height` are a style below the page's rules (`Img.present`); the `html` and `body` of a window are as high as it (the body's margins and padding taken off, `Size.bodyEdges`)
  and the body's background covers it all (`Root`; over the game and in the world they stay boxes like any other). A box off the screen or of no height takes
  its children along only where it clips (`Base.shouldSkipSubtree`: a page of `position: absolute` blocks was not drawn at all); one that opens a layer
  is left out when nothing in it reaches the screen, for a page has 64 layers.
- **Every way into the engine for a page goes through `PageGuard.run`**: drawing, ticks, the pointer, the keys. What it throws
  ends that page's program, between frames. A new entry needs it too. `@keyframes` belong to the page that wrote them.
- **Drawing**: on 1.21.1 at once; from 26.1 as one picture among the recorded interface (`ApricityUiPipRenderState`). HUD pages
  under a program's window are drawn with it. World pages: the loader's level event, from 26.3 `PageWorldMixin` on both loaders.
  The game's own target is never changed: a rounded corner needs a stencil, and giving that target one makes its depth anew in another format, in the middle
  of play, so whoever kept a copy of it (another mod's smoke) goes on with a dead one. On 1.21.1 pages are drawn into `web/render/PageTarget`: the game's
  colours over a depth and a stencil of ours; for pages in the world the world's depth is copied in and theirs back out. Under a shader pack (`compat/iris`) they go through the
  game's target after all, or Iris does not take them and they are not seen: there nothing of them clips, and an element with
  `opacity` is not drawn. The target takes 8 bytes a point of the screen (17 MB at full HD) while a page is shown, and a page in the world that is in sight two full-screen
  copies of the depth a frame; one out of sight costs nothing. It is used only where the game draws into its own target, or in Fabulous graphics into that of the translucent. From 26.1 a page is a picture of its own, with its own depth.
  Vanilla has no stencil on 26.1 and 26.3: there, on Fabric, rounded corners do not clip what is inside them.
  On 26.4.1 the game's pipelines have one, and its OpenGL never switches the test on and clears by whatever mask was left: `StencilTestMixin`, `StencilClearMixin`.
  Look at each new version whether the game does it itself. In the world nothing clips from 26.1 on: pages are drawn there straight into the game's target, which has no stencil. On 26.1, NeoForge, what has a layer of its own (`opacity`, a filter) is not clipped either;
  on 1.21.1 a box that clips, has `opacity` itself and a filtered element in it does not clip its corners. Why, nobody has looked yet.
- Tests: `PageLoaderTest`, `PageShownTest` (what is painted, with the engine's own painting on a screen that draws nothing), `PageScriptTest` and the hostile pages `tools/client/attacks/page-*.js` on a real client.
