# What Almighty costs a server

One command starts a real NeoForge 1.21.1 server from a built jar, plays fixed scenes on it and writes what belongs to
Almighty: time and allocations per tick by package, and how long calls take. No model, no cost. It reuses the live
measurement's server, simulated players and load gate ([tools/live](../live/README.md)).

```sh
./gradlew :1.21.1-neoforge:build -x test
(cd tools/live && npm ci); (cd mcp/gm/host && npm ci && npm run build)
python3 tools/perf/perf.py run --jar versions/1.21.1-neoforge/build/libs/almighty-<version>+1.21.1-neoforge.jar \
    --installer neoforge-21.1.268-installer.jar --out ~/runs/before           # all scenes, about 13 minutes
python3 tools/perf/perf.py run ... --out ~/runs/after --scenes walk,game      # only some: then before and after alike
python3 tools/perf/perf.py table ~/runs/before ~/runs/after                   # both, with the change
python3 tools/perf/perf.py hot ~/runs/after game                              # the methods behind a scene's numbers
```

Python 3.11+, Node 22, and a JDK 21 as `java` or in `LIVE_JAVA`. `--install-from <server directory>` takes an
installed server's `libraries` instead of the installer. With four or more cores the server has two of its own. Run
nothing else beside it.

| Scene | What goes on |
|---|---|
| `idle` | The mod alone, no players |
| `walk` | 20 players walking about |
| `game` | The same with 10 rules, 3 running scripts, chat and an agent that follows the streams |
| `bots10` | Ten of our own bots walk and dig among 120 mobs |
| `bots` | 30 of our own bots among 120 mobs: ten walk and dig, ten stand, ten fight |
| `calls` | 20 players; four agents, together 16 tool calls a second, in the mix of the real game of 29.12.2026 |
| `build` | 131,072 blocks and their undo, every 12 s |
| `minds` | The load gate: 50 players, 3 lines each, the real host with stub minds |

## Reading the numbers

- Every scene has its load for 15 s before it is recorded, then 60 s (`--seconds`) under the JDK's flight recorder.
  `minds` is recorded from the host's start until its last line is answered, about half a minute. `<scene>.jfr` stays in
  the run directory for a closer look (`jfr view hot-methods`, JDK Mission Control).
- Compare one scene between two builds, never two scenes: the sampler misses more stacks in some scenes, and native
  code is not sampled at all; both are shared out over what was sampled.
- A moment belongs to the **innermost** Almighty method on the stack, with everything vanilla, Groovy or the JDK does
  for it. So `bot` holds the vanilla player tick a bot runs, and a package that only passes a call on holds nothing.
- Shares of the samples are scaled by the tick time the server measured itself. Work done between ticks (a big build)
  comes on top of the tick, so Almighty's part can be larger than the tick.
- **How far two runs of one build are apart** (30.12.2026, a cloud machine with 4 cores, three pairs): Almighty's time
  up to 25 % in `game`, `bots10`, `bots`, `calls` and `build`, its allocations as much in `build` and less elsewhere. A
  package below 0.02 ms is noise, and so are all of `idle` and `walk` (0.03 ms in all). `minds` alone cost twice what it
  cost after the other scenes, so it shows answers, not milliseconds. A call's p50 is up to 40 % apart, a build's and an
  undo's up to 60 %; a p95 is not to be compared.
- So one run of each build shows only a large gain. For a smaller one run both twice, in turns (before, after, before,
  after), on one machine with the same scenes, and believe it only where the two runs of one build both lie outside the
  two of the other.
- The heap is the whole server's after a full collection, once the scene is cleared away. It holds what earlier scenes
  left too, so compare a scene only with itself; two runs of one build are 1 to 6 MB apart.
- The measurer's own calls (`status` every 5 s, waiting for a job) are in the numbers.
- "Other threads" are the bridge, scripts, writers and world generation: they cost a core, not the tick.
- The pace of every scene is fixed, so a faster build shows a smaller number, not more work done.
- `/mcp` calls are timed at the agent's end; characters are the text the model reads (about four to a token).
