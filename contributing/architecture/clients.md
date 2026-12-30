# Client control

## What makes a game slow (`diagnose/`, `client/diagnose/`)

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
- Tests: `src/slowmod` is a planted slow mod, a mod of its own on every loader: GameTest `GmProfileGameTests` (its own code, a
  mixin, garbage, freezes, nothing). A client with it: `./gradlew :<node>:runClient -Pslow=IN_MIXIN`.
