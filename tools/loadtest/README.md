# Load test: the GM runner with many players

**Out of service.** The Python runner and its stub sessions (`stub.py`) are deleted; the GM is now the host
(`mcp/gm/host/`) on the mod's host protocol. `run` cannot start a GM until the rig drives the host (and a stub mode
of it); `analyze.py` and its tests still run. Everything below describes the runner-era rig.

Measures the shipped runner (`mcp/gm/runner/`) on a real dedicated server with real players (mineflayer bots), at
any number of players, against the gates in VISION V2 (speed), V4 (done), V15 (cost and the owner's cap) and V21
(nothing lost, TPS 20). Ported from the memory study's load harness (bots, host monitor, pinning); the scenario is
synthetic and graded without a model.

```sh
cd tools/loadtest && npm ci && cd ../..        # mineflayer for the bots
./gradlew :1.21.1-neoforge:assemble             # the mod jar
python3 tools/loadtest/loadtest.py prepare --server ~/lt-server \
    --jar versions/1.21.1-neoforge/build/libs/almighty-<version>+1.21.1-neoforge.jar \
    --install-from <a NeoForge 1.21.1 server directory>      # or --installer neoforge-<version>-installer.jar
# or a Fabric node: Fabric's server launcher and the node's Fabric API are downloaded; run.sh starts --java (Java 25)
python3 tools/loadtest/loadtest.py prepare --server ~/lt-fabric --loader fabric --mc 26.1.2 \
    --jar versions/26.1.2-fabric/build/libs/almighty-<version>+26.1.2-fabric.jar --java <jdk 25>/bin/java
python3 tools/loadtest/loadtest.py run --server ~/lt-server --players 10 --tag stub-10 --model stub
python3 tools/loadtest/loadtest.py run --server ~/lt-server --players 10 --tag real-10 --model real   # paid
python3 tools/loadtest/analyze.py ~/loadtest-runs/real-10 ~/loadtest-runs/real-50 --md table.md
python3 -m unittest discover -s tools/loadtest/tests                                                 # the analysis
```

Needs Python 3.11+, `uv` (the runner's own dependencies), Node 18+ and Java 21 (Java 25 for a 26.x node). `--model real` needs what the
runner needs: model credentials as Claude Code takes them (`ANTHROPIC_API_KEY`, or `CLAUDE_CODE_OAUTH_TOKEN` from
`claude setup-token`; the runner's README, "Credentials").

## What a run does

`prepare` makes a server directory: NeoForge's libraries (or, with `--loader fabric`, Fabric's launcher and the
node's Fabric API from `versions/<mc>-fabric/gradle.properties`, checked against Modrinth's SHA-512), the jar, a flat offline-mode world on port 25665, the
bridge on 25690, `policy.toml` (preset friends, identity offline: the bots count as verified members) and
`world.toml` (profile `survival-friends`, setup done: the shipped defaults for a friends' server, no setup questions).
Two agents beside the runner's `gm`: `driver` (owner floor: setup commands, world snapshots) and `observer` (guest
floor: reads the feed, which an agent hears only from players at or above its floor).

`run`:
1. starts the server pinned to `--server-cpus` (default 0-1) and the host monitor (`hostmon.py`, every 2 s: CPU and
   RSS of the server, the runner with every model process it starts, the bots, and the rest of the host apart);
2. logs in N bots (`bots.js`), puts each on its own spot 40 blocks apart, clears the area;
3. starts the runner pinned to `--gm-cpus` (default 2-3): `--model real` is `mcp/gm/runner/runner.py` itself;
   `--model stub` is the same runner with stub sessions (`stub.py`) that answer right after known delays and record
   each reply's time (`truth.jsonl`), so the rig checks its own timings;
4. plays the scenario: every player starts within a second (a burst: the worst case) and sends its five requests
   (`scenario.py`: greet with three facts, night vision, a game question, the facts back, a small build), each after
   the GM's reply to the last one went quiet for 8 s plus 3–8 s of "thinking";
5. waits until the server holds no open request, stops the runner, the bots and the server, and writes the report.

The run directory (`~/loadtest-runs/<tag>/`) keeps every raw record: `steps.jsonl` (what each player sent and when),
`audit.jsonl` (the mod's audit: every `say` with its requester and time), `events.jsonl` (the mod's feed: the
`gm` event proves a message reached the server), `botlog.jsonl` (what each player's client showed, the action bar
included), `ledger.jsonl` (the runner's model calls: lane, player, request, session new/resumed/live, $, tokens, start
and turn time, and each crossing of the owner's budget; the runner's `ledger` setting), `samples.jsonl` (TPS, MSPT
and the request queue every 5 s), `host.jsonl`, `runner.log`, `server.out`, `report.json` and `report.md`.

## What the report says

`analyze.py` (its docstring has the exact rules; `tests/test_analyze.py` checks them):
- **first reply**: from the bot's sending to the first `say` the audit records for that player (server side), and to
  when the player's client showed it (`seen`); by message (the first message starts a new session; the build's first
  line is its acknowledgement when the master does the work) and by session kind (new process, resumed, live);
- **done**: greet answered; night vision on the player; the answer in the GM's lines; at least 9 blocks more around the
  player's spot at the end; recall: all three facts named (recall is the share named);
- **no reply / told / silent / lost**: a request that reached the server (its `gm` event) and got no `say`; of those,
  told = the action bar showed the GM's budget, busy or failure notice; silent = neither; lost = never reached the
  server, or silent; `open_at_end` = still queued or leased on the server at the end;
- **cost**: the ledger by lane and by request type (a front call belongs to the request whose window holds its start,
  a master call to the request it was handed off from, consolidations are their own row); $ per active player-hour =
  $ per request × 22.3 (the replay set's requests per active player-hour, the memory study's convention);
- **host**: GM and server cores (average and peak), GM core-seconds per request, GM processes, GM RSS, RSS per live
  model session, RAM free, MSPT and TPS.

## Long conversations and the next day (E8.1)

The five-request scenario asks one recall question within a short conversation. Before the stateless pool becomes the
runner's default (ADR-10), `--scenario long` gives each player a longer conversation:
- the facts first;
- ten more exchanges, so the recall falls outside the mod's verbatim window (the last 10 exchanges of `context`);
- a build, then a follow-up after it ("make it taller": the second layer doubles the build's blocks).

`--next-day` then restarts the runner, so kept sessions and pool processes are gone and only the mod's memory is left,
and asks each player's facts again. The report's `recall_by` gives recall within the window (`recall`), beyond it
(`recall_long`) and the next day (`recall_next_day`); `followup_done` counts the follow-ups.

```sh
python3 tools/loadtest/loadtest.py run --server ~/lt-server --players 5 --tag long-kept --model real --budget-per-hour 10 --scenario long --next-day
python3 tools/loadtest/loadtest.py run --server ~/lt-server --players 5 --tag long-pool --model real --budget-per-hour 10 --scenario long --next-day \
  --runner-set 'session_mode = "stateless"' --runner-set 'pool = 3'
```

`clearprobe.py` checks the pool's premise on one model process: a word planted before `/clear` is gone after it, and
the byte-stable prefix stays cached (`cache_read_input_tokens` after the clear). Saved output:
[results/clearprobe-sonnet-5-5.jsonl](results/clearprobe-sonnet-5-5.jsonl).

## Release

Every release runs this as a gate (`.github/workflows/build.yml`, job "Нагрузочный тест", only with `release=true`):
`prepare` on a fresh runner with the release's own 1.21.1 jar, then stub runs with 10, 50 and 100 players and one with
10 players whose workers die (`stub-10-kill`, `--kill-every 4`: every 4th front turn that is not a build dies before or
after its reply, its heartbeats, seen and done are lost, so its lease runs out, the request is taken again and another
turn answers; 75 s later the dead turn tries its reply again with its dead lease), then
`analyze.py … --gate --baseline <the last release's loadtest.json>`. The gate fails the release when a run lost a
request, left one in silence, did not send one, answered a message twice (G41: from the stub's record, a message
answered under two leases or a late reply the server took; `kills` and the server's `late_refused` are shown), when a
kill run killed nothing, when the stub's own record disagrees with the analysis or is missing,
when a run measured nothing (no request, no TPS sample), when TPS fell below 18, or, against the last release's same run, when the first reply's p90 grew past 1.5× plus a second or
TPS fell by more than one (`analyze.gate`, `tests/test_analyze.py`). The same job also runs stub 10 and 50 on the
26.1.2 Fabric node (`stub-10-fabric`, `stub-50-fabric`, G43: the release ships every node's jar; mineflayer 4.39 speaks
26.1's protocol, 775, which 26.1.2 keeps; `prepare` writes the version the bots speak; 26.x renamed the game rules a run turns off to `advance_time`, `advance_weather` and `spawn_mobs`, `lab.rules_for`, and a setup command that fails stops a local run), gated by the same rules; a
run the last release's gate file does not hold is gated absolutely, never against nothing. The 100-player run is reported but does not gate yet (`--inform stub-100`). The session pool is the runner's default
since E8.3, but on a shared 4-core host E8.3's 100-player runs were stopped by vanilla's watchdog: the rig's snapshot
scripts (about 1 s each, inside their deadline) ran one per tick back to back, and the watchdog counts how far the
server is behind its tick schedule, not one tick (BUG-329; queued calls now wait out such an overrun, `work/Pacer`).
100 gates once a run there passes. The release carries `loadtest.json` (the next
release's baseline) and the table at the end of its notes.

The stub measures the server, the bridge, the queue and the runner, not the model. Before a release, the owner also
runs one real-model run by hand (paid) and puts its row in `docs/releases/<version>.md`:

```sh
python3 tools/loadtest/loadtest.py run --server ~/lt-server --players 50 --tag real-50 --model real --budget-per-hour 10
python3 tools/loadtest/analyze.py ~/loadtest-runs/real-50 --md real-50.md   # its first table row goes into the notes
```

The README's player figure comes from such a run.

## Running against a server you do not own the process of (lab)

A lab server (scaling X8: a test server under Crafty with a real modpack) is started, stopped and reset by its panel,
not by the rig. `--external` measures it as it is: the rig never deletes or writes its world directory, never starts
or stops it, has no console (setup goes through the bridge as `driver`, whose floor is owner), and only charges its
JVM in `host.jsonl` (found as the java process running in the server directory, or `--server-pid`). The rig runs on
the same host: it reads `server.properties`, `config/almighty-common.toml` (bridge host, port, TLS), the agent tokens
and `logs/almighty/audit-*.jsonl` from the server directory. Never point it at the live server: a game port of 25565
is refused unless `--i-know`.

```sh
cd tools/loadtest && npm ci && cd ../..                  # mineflayer; Python 3.11+, uv, Node 18+ on the host
# the lab server runs the same Almighty jar as the one measured (Crafty: upload it to mods/, restart)
python3 tools/loadtest/loadtest.py prepare --external --server /path/to/lab/server
#   writes config/almighty/agents/driver.token and observer.token (mode 600) if missing, and prints what the owner
#   adds by hand: identity = "offline" (and preset = "friends") at the top of config/almighty/policy.toml,
#   [agents.driver] (owner) and [agents.observer] (guest) at its end, online-mode=false in server.properties
#   (restart after that one), world.toml profile survival-friends, setup done; then at Crafty's console:
#   /almighty reload        (reloads policy.toml and the agent tokens)
python3 tools/loadtest/loadtest.py check --server /path/to/lab/server --players 10   # every line PASS, exit 0
python3 tools/loadtest/loadtest.py run --external --server /path/to/lab/server --players 10 --tag lab-stub-10 --model stub
export CLAUDE_CODE_OAUTH_TOKEN=...   # from `claude setup-token`, or ANTHROPIC_API_KEY: as Claude Code takes them
python3 tools/loadtest/loadtest.py run --external --server /path/to/lab/server --players 10 --tag lab-real-10 --model real   # paid
python3 tools/loadtest/analyze.py ~/loadtest-runs/real-10 ~/loadtest-runs/lab-real-10 --md lab.md
```

`check` (no model) lists PASS, FAIL or WARN per item: the game port is not 25565; online-mode is false (the bots are
offline-mode players); the bridge answers the driver's token; the driver's floor is owner and the observer's guest; the
runner's `gm` hears the bots (on friends with identity offline they are verified members, as in X7); world setup done;
the profile (X7 measured `survival-friends`); TPS before the run; no open requests (another runner on this server would
split the players: stop it); free RAM (1 GB plus 250 MB per player) and cores; node, uv and mineflayer; and one bot
logging in (`--no-probe` skips it): a modpack whose mods the vanilla client lacks refuses mineflayer, and the kick
reason is printed.

What `run --external` does differently: the players' plots are at z 100000 (`--x0`, `--z0`), 40 blocks apart, at
y 200 (`--y0`): each player waits as a spectator while the driver clears its 21×13×21 plot and lays a grass floor
under it (whatever the terrain, or the void), then stands there in survival. Plots within 50 000 blocks of the origin
(both `|x0|` and `|z0|` below it), where the owner's builds may be, are refused unless `--force-near`. The chunks out
there are generated for the run and stay in the world with the plots and the GM's builds (a few hundred chunks per
run); the next run's clear wipes each plot again, so the same `--z0` can be reused. The run sets `doDaylightCycle`,
`doWeatherCycle` and `doMobSpawning` to false, time to day and weather clear; the three rules are read first and given
back at the end (time and weather are not), and when they cannot be read they are left as they are. The server is not
pinned; `--server-cpus` pins its JVM's threads with `taskset -a` once the bridge has answered, and gives its CPUs back
at the end, whatever happens. Keep `--gm-cpus` on cores the server does not use. TPS and MSPT in the report come from
`status`, as on a local run: the modpack's own load counts. If Crafty runs the server in a container, its directory
inside differs from the host's: pass `--server-pid` (a pid running elsewhere than the server directory is warned
about) and make sure the bridge port is reachable from the host. With a TLS bridge the runner verifies its certificate:
the name must match the address in the run's `runner.toml` (`check` warns).

The local `prepare` and a local run's fresh world write only in the rig's own directories: a new or empty one, or one
an earlier `prepare` marked with `loadtest.json`. Pointed at any other server directory they stop and say to use
`--external`.

## Notes

- One run at a time, alone on the box: the numbers are the host's as much as the runner's. Keep the server and the
  GM on separate cores, as on a real host (`mcp/gm/runner/README.md`, "Host"). The bots are not pinned.
- Player names are `<prefix>_NN` (from the tag): each run's players are new to the GM's memory.
- The budget cap: `--budget-per-hour 0.5` passes the runner's `budget_per_hour`; the report lists each crossing with
  the spend at that moment, and requests held back count as told (the server's "has used its budget" line) or silent.
- More runner settings: `--runner-set 'max_live = 24'` (one TOML line each).
- Real players type slower and spread out: this burst is a worst case, not a typical evening.
