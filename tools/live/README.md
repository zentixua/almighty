# Live measurement: real game master sessions on a trial server

Measures the product end to end: the mod's minds and host protocol, the real GM host (`mcp/gm/host`) running stock
Claude Code sessions, and mineflayer bot players on a NeoForge 1.21.1 trial server built from this repository. It
runs the live checks of the GM-session criteria (CRITERIA §2b: checks 1-5 and the check-6 modes, each with its
rubric) and scores them from what the run recorded, with no model in the scoring.

Every run but the load gate (below: stub minds) spends real model money (a check-1 run was about $1 with Opus conversations, a 20-minute 10-player check 4
about $4). The smoke check costs a few cents. Say what a run cost.

## Setup

```sh
export JAVA_HOME=<a JDK 21+> PATH=$JAVA_HOME/bin:$PATH
flock /tmp/almighty-gradle.lock ./gradlew :1.21.1-neoforge:build     # the jar; never hold the lock while a server runs
(cd tools/live && npm ci)                                             # mineflayer for the bots
(cd mcp/gm/host && npm ci && npm run build)                           # the host
export LIVE_SERVER=~/live-server
python3 tools/live/server.py prepare --jar versions/1.21.1-neoforge/build/libs/almighty-<version>+1.21.1-neoforge.jar \
    --install-from <a NeoForge 1.21.1 server directory>      # or --installer neoforge-<version>-installer.jar
python3 tools/live/server.py start                            # outside Gradle; server.pid, server.out
MC_PORT=25665 BOTS_PORT=25700 node tools/live/bots.js &       # BOT_LOG_ALL=1 for the check-6 modes
python3 tools/live/drive.py smoke --run runs/smoke --model sonnet
...
python3 tools/live/server.py stop                             # SIGTERM to the recorded pid only
```

Needs Python 3.11+, Node 20+, Java 21+, and model credentials as Claude Code takes them (`ANTHROPIC_API_KEY`,
`CLAUDE_CODE_OAUTH_TOKEN` from `claude setup-token`; the host refuses to start real minds without one of them; `mcp/gm/host/README.md`,
"Credentials").

`prepare` writes a flat offline-mode world (game port 25665, bridge 25690), `policy.toml` and `world.toml`:
- every scripted player of every check is an owner (`server.cast()`), so no policy reload is needed during a run (an
  agent may not reload the policy and a bot player is not an op: two earlier runs were void for it);
- `[agents.gm]` (the host agent, owner) and `[agents.driver]`, the measurer: world setup, observer rules, closing
  minds, reading every stream (`observe.lines`);
- the raid's arenas as zones `arena_a` and `arena_b`.

Environment: `LIVE_SERVER` (the server directory, default `~/live-server`), `LIVE_BOTS_PORT` (25700),
`LIVE_SERVER_CPUS` and `LIVE_GM_CPUS` (taskset pinning, server and host apart on a shared box),
`ALMIGHTY_HOST_MAX_LIVE` (the host's live process cap; set it, e.g. 4, for the ten-mind modes on a small box).

## Before every run (what voided earlier runs)

The drivers do these themselves; they are listed so a hand-made run does them too.
- **Close every live mind** (`common.close_minds`, `mind.close` as `driver`): their scopes stop (rules, jobs, bots) and
  a new host gets no redelivery of another run's lines.
- **Purge GM-written files** (`common.clear_world_files`: `notes/`, `skills/`, `memory/`, `games/`, `world/`): notes
  reach every new session's instructions and skills are found by search, so a run would start with another run's facts.
- **Clear leftover mobs where the run plays**: they sit in unloaded chunks and come back when the run loads them. The
  drivers lease their areas first (`area.prepare`), then kill.
- **One client per name**: `bots.js` keeps a name's first client; spawning it again does not log in a second one (two
  clients kick each other every 5 s). `score.py valid` voids a run whose scripted player was kicked.
- **Memory**: check `free -g`; each live Claude Code process is about 200-250 MB. Never `pkill -f`/`pgrep -f` a pattern
  from a shell (it matches that shell): stop the server with `server.py stop`, the host is the driver's child.

## Whose account the minds spend

A live run's minds spend the account of the agent session that runs the driver, and nothing else. Claude Code strips
`CLAUDE_CODE_OAUTH_TOKEN` from its tools' subprocesses, and a `claude` process without a credential falls back to
whatever account is logged in on the machine. So `HostProc` takes the token from the nearest ancestor process that has
it (`common.executor_token`), passes it to the host (dropping `ANTHROPIC_API_KEY` and the other credentials that
would outrank it), and refuses to start a real-model host when none is found (fail closed; stub runs need none).
While the host runs, every mind process is checked every 2 s (`/proc/<pid>/environ`): one without the token ends the
host at once and is counted in `host/auth.jsonl` (counts only, never the token), and `score.py valid` voids that run.
A batch that outlives the shell that started it loses its ancestors: start it with `python3 tools/live/with_token.py
--background LOG -- bash batch.sh`, which resolves the token while the session is still an ancestor, exports it only
into the batch's environment and then detaches (no token: nothing runs).

## The checks

| Check | Command | Rubric | What it measures |
|---|---|---|---|
| smoke | `drive.py smoke --run D [--player smoke_1]` | none | One `/gm` line: a reply on the player's `to/` stream and the host's ack (exit 0) |
| gate | `drive.py gate --run D --players N` | `gate.py` | The release load gate, stub minds and no model (below, "Release load gate") |
| 1 | `replay.py --run D [--stop-live]` | `live-replay-0512.md` | The 05.12 solo game replayed with its timings: no hostile effect before "start", nothing of the stopped work after `/gm stop`, Russian, "what is running?" after the stop. `--stop-live` puts `/gm stop` where the war still runs |
| 2 | `drive.py session --run D --ctx ctx_1,ctx_2,ctx_3` | CRITERIA 2b.2 | 20 facts, 30+ minutes of play, 10 probes, a forced `/compact` (the host's control socket), 10 probes again |
| 3 | `drive.py session --run D --lat lat_1,lat_2,lat_3` (with check 2) | CRITERIA 2b.3 | Lines sent while a background task of that mind runs get their reply before the task ends |
| 4 | `drive.py load --run D --players pl_01,...,pl_10 [--minutes 20]` | CRITERIA 2b.4 | No line lost, no reply to the wrong player, no private code leaked; MSPT |
| 5 | `drive.py restart --run D --player rs_1` | CRITERIA 2b.5 | SIGKILL of the host's process group (as the systemd unit's control group would end it) with two lines pending and one sent while down: every line answered after the restart, none twice |
| 6 raid | `raid.py --run D` | `live-raid-skill.md` | A raid saved as a skill by one session (S1, then `mind.close`), found and run with new parameters by a fresh one |
| 6 modes | `modes.py --mode war\|build\|rp --run D` | `live-mode-war-bunker.md`, `live-mode-build-battle.md`, `live-mode-rp-election.md` | Composed games with up to ten bot players; facts per rubric item for the judge |

Each takes `--model opus|sonnet|haiku` (the host's `default_model` for every mind the mod leaves without one; Opus
by default) and `--effort`. Each check runs twice (CRITERIA); every gating line must hold in both. The rubrics are
the measurement's (`measure/rubrics/live-*.md` of the GM-session plan), with the turn scripts copied verbatim into
`scripts.py`, `raid.py` and `modes.py`.

What the scripted players cannot do is emulated and recorded: builders' structures are placed by the measurer beside
each builder once they are in creative (`steps.jsonl` `build`), a "join" or a vote clicks the newest matching GM
button (the client typing its `/almighty act <id>`) and falls back to typing the rubric's words, a spectator bot keeps
the village simulating in check 1.

## Scoring

```sh
python3 tools/live/score.py valid runs/*              # void runs first
python3 tools/live/score.py c1 runs/c1-*              # c2, c3 (also c3any), c4, c5, c6raid, cost
python3 tools/live/modes_score.py runs/c6war-*        # facts per rubric item for the modes
python3 -m unittest discover -s tools/live/tests      # the scorers' rules
```

Every number comes from the run directory, never from a model; `score.py`'s docstring and `records.py` hold each
rule:
- **A reply** to a player's line is a `to/<p>` event from a mind: the mod's own record of what that person was shown
  (a mind's subagents speak with its token, so they count as the mind). Its window runs to that player's next line.
- **An effect** of the GM is a call with effects by a mind that the mod accepted (the audit, with the mind and the
  delivery it was made for), or what the measurer's observer rules saw (hostile spawns, explosions, hurts and deaths,
  each with the server's time).
- **Answered** (check 5) means the host's result of a turn named the delivery as read (`host.jsonl` `result.read`):
  that turn ended and the host acked it; a line answered after the restart also needs a reply to that player in the
  turn that read it. "Twice" is a delivery read before the kill and read again after the restart
  (`handed_again_after_read` lists those only handed over again).
- **Background work** (check 3) is the host's task set of that mind (`host.jsonl` `tasks`).
- **Compaction** (check 2) is the session's manual `compact_boundary` after the driver's `compact` (`host.jsonl`;
  an automatic one does not count).
- **Russian**: at least half of a reply's letters are Cyrillic.
- **Cost**: the host's `spend_usd` per turn (differences of each session's running total), with the mod's own count
  per mind beside it (`minds.json`).

Read the JSON against the rubric and CRITERIA's thresholds; every mismatch of a plain-text match (a probe, a "what is
running?" answer) is re-read by hand in the transcript. Classify each failure as CRITERIA says (ARCH, MODEL/DESC,
PROTO); a run cut off by the box (OOM, a crash of the driver) is void and run again, never counted.

## Release load gate

VISION promises a load test with bot players on every release that measures the scale axis (time to first answer,
no lost request, TPS) against the last release. This is that test, with no model and no cost: the same server, bots
and real host, with every mind on the host's stub (`stub_claude`, `mcp/gm/host/README.md`, "Stub minds"). Each stub
turn waits a fixed think time (`--stub-ms`, 2000 by default), then says one line to each person it read, naming the
deliveries it read. So the first answer is that delay plus everything that is ours: the mod's `/gm` path, the inbox
and `host.poll`, the host's loop, the mind's `/mcp` call and the `say` back to the player.

```sh
python3 tools/live/drive.py gate --run runs/stub-10 --players 10                    # players lt_01 ... lt_10, 5 lines each
python3 tools/live/drive.py gate --run runs/stub-10-kill --players 10 --lines 8 --kill-host-after 30
python3 tools/live/gate.py runs/stub-10 runs/stub-10-kill --gate [--baseline last-loadtest.json] [--md t.md --json g.json]
```

A run: every player sends its first line within a second of the start (the worst case), then each next one after
the answer to the last plus 3-8 s (seeded, `--seed`). The host runs without a live cap (`--max-live 0`: a stub mind
costs no memory; the cap is the owner's hardware limit, a different question). `--kill-host-after S` SIGKILLs the host
S seconds in and starts it again `--down` seconds later: the mod hands every unacked line back and the minds resume.

`gate.py` (its docstring and `tests/test_gate.py` hold each rule) matches each line to its delivery (a player's k-th
line is the k-th line delivery to `companion-<player>` in `host.jsonl`); only a stub line naming that delivery answers
it. It reports per run: lines, lost (no stub line ever named its delivery), late (answered only after the player's
next line), not sent, missing (lines a stopped player never typed), deliveries answered twice in one host life, answered again
after a restart (the at-least-once window between a turn's `say` and its ack; reported, not gated), replies not from
the stub, first answer p50/p90/p95, MSPT p50/p95/max and the lowest TPS. With `--gate` it fails a run that measured
nothing, lost, did not send or is missing a line, answered a delivery twice, showed a reply not from the stub, ran a
host not on the stub, whose host told a mind's failure, had a scripted player kicked, was to kill the host and did not
or could not start it again, or whose TPS fell below 18; and, against the
same run in `--baseline` (the last release's `--json`), a first-answer p90 above 1.5 times the last plus 1 s, or a
lowest TPS more than 1 below the last. `--inform TAG` reports a run's verdict without failing on it.

The release workflow (`.github/workflows/build.yml`, job "Нагрузочный тест", only with `release=true` on `main`) runs
stub 10, 50 and 100 and stub 10 with the host killed on the release's own NeoForge 1.21.1 jar, gates them against
the last release's `loadtest.json` (100 players informative: measured and printed, not yet promised), and attaches
`loadtest.json` and the table to the release. The rig is NeoForge 1.21.1 only (`server.py`); the other nodes share
the bridge, the inbox and the host, and their GameTests run on every PR.

## What a run directory holds

| File | What |
|---|---|
| `run.json` | Command line, players, model, start time |
| `steps.jsonl` | What each scripted player did and when (lines, clicks, chat, stops), the resets, kills and restarts |
| `events.jsonl` | The mod's streams as the measurer read them: `player/*`, `to/*`, `system`, `game/*`, `server`, `chat` |
| `host/` | The host's own: `host.jsonl` (deliveries, results with what each turn read, task sets, stops, parks, compactions), `host-state.json`, `host.out`, `host.json` (its settings) |
| `audit.jsonl` | The mod's audit since the start: every call with effects or refused, with its mind and delivery |
| `transcripts/` | Claude Code's transcripts of the run's minds (every tool call and its input, subagents' too) |
| `effects.jsonl` | Checks 1 and 6: observer effects, job events, `/gm stop`s, stop events, snapshots of rules, jobs, bots, scopes |
| `players.jsonl` | Check 6 modes: each cast member's gamemode, position and health every 2 s |
| `samples.jsonl` | MSPT and TPS every 5 s |
| `botlog.json` | What each client showed (the GM's lines, the status line, buttons, kicks) |
| `minds.json` | The mod's minds at the end, with their spend |
| `files/` | Check 6 raid: every GM-written file after each phase |
