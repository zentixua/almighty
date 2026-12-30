# Client control

The game master runs JavaScript programs on the clients of players who have the mod. A program runs in a sealed box and reaches the
game through its parts. Player's side: `client/program/`; the messages: `ui/UiProtocol`.

## The box and its host

- **The box** (`client/program/Box`): QuickJS as WebAssembly, translated to Java classes by QuickJs4J, on the WebAssembly
  runtime Endive (Apache-2.0, 1.3 MB, nested jars; `client_programs` in `gradle.properties`). Chosen over Rhino, which fills
  the heap with one line, and over a sandbox of Java objects, which reflection escapes. A program has memory of its own (a Java
  byte array of at most 16 MiB) and one way out: a question in JSON. The engine asks Java for 13 functions, none of them
  for files or the network; `BoxTest` holds that list at every update of the library.
- **Its words** are `src/main/resources/almighty/program.js`: `data`, `on`, `emit`, timers, `console`. Everything else is a
  part (`BoxPart`, its comment is the contract), listed in `BoxParts`. A part's JavaScript shares the box with the program,
  so what must hold is checked in Java.
- **Two threads, one at a time.** A program computes on a thread of its own and asks the client thread, which answers in
  `Box.serve`, once a frame, before anything is drawn. The game waits at most 0.2 ms for the next question, so a program that
  only computes costs it nothing, and one that asks a lot goes on in the next frame. The other direction, a function of the
  program the game waits for (`BoxFunction.call`), is the only wait that can be long, so it is counted.
- **Limits.** A turn computes for 2 s at most; its waits do not count. Together the programs get a fifth of a frame's time, 1 to
  10 ms. Functions the game waits for: 2 s at once, a quarter of the time lasting. 20 events a second go out. At most 16
  programs. The one past a limit ends, with the reason in `program.state`; an uncaught error ends a program too, with its own lines.
- **One run for life.** A run of the engine for each turn leaves about 1.8 KB behind, and 16 MiB were full after 8,700 to
  14,388 turns. So a program is one run that asks for its turns. What crosses between Java and the box is let go as well: an
  object once 16,384 others were used since, a function once Java's garbage collector took it. The engine has no
  `FinalizationRegistry`, hence the count.
- **The host** (`Programs`): starts, feeds and ends boxes as `program.*` messages say. A `put` replaces what runs under its name,
  whatever its `rev`. All of it ends with the connection, and each part's `close` puts back what it changed. The engine starts at
  joining, off the render thread: cold, it takes up to 2 s.
- **Windows and keys.** A screen opened during a program's call is that program's (`Box.active`; later work of a call runs in
  `Box.as`). Esc closes it by the key's state, not by the screen's word, and for 2 s the program can open none, unless the
  player presses one of its keys. A program hears only the keys it named, and only while no screen is open.
- **The player's say**: `programs.from_servers` in `almighty-client.toml`. Off, the client's `hello` leaves out `program` and
  everything ends. The pause menu lists what runs, each with a Stop (`ProgramsScreen`).
- **Messages in pieces.** A payload holds 8192 characters; a longer message travels in several (`UiProtocol.pieces`, `Pieces`), up to
  1 MiB to a client and 256 KiB to the server. Nesting over 100 deep is refused before it is parsed: Gson writes and copies by recursion.
- **Tests.** `BoxTest` has every promise of the box, without the game. `tools/client/programs.py` runs the hostile programs of
  `tools/client/attacks/` on a real client in CI, beside a witness program that measures its frames. An attack of your part is one
  more file there; its first comments say how it must end.
