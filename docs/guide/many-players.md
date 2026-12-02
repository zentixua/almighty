# Many players at once

English · [Русский](many-players.ru.md)

One agent session ([Game master mode](game-master.md)) answers one message at a time: fine for a few friends, slow
when ten people talk to it at once. For more, run the **GM runner** (`mcp/gm/runner` in this repository): it keeps one
model session per player conversation, so players are answered in parallel, while the server keeps every request,
the memory of each player and what others may see. Nothing is lost when the runner restarts: the server holds the
queue.

## What you need

- The server with Almighty (the bridge on, `config/almighty/token` written at first start).
- A machine for the runner: the server's own host or another one that reaches the bridge
  ([Hosting](hosting.md)). Linux, Python 3.11+, [uv](https://docs.astral.sh/uv/).
- Claude credentials: API credits or a Claude subscription (below).

```sh
git clone https://github.com/zentixua/almighty && cd almighty
cp mcp/gm/runner/runner.example.toml runner.toml     # set token_file; budget_per_hour
export ANTHROPIC_API_KEY=…                            # or CLAUDE_CODE_OAUTH_TOKEN=… (a subscription)
uv run mcp/gm/runner/runner.py --config runner.toml --check   # bridge, character, credentials; no model call
uv run mcp/gm/runner/runner.py --config runner.toml
```

`mcp/gm/runner/almighty-gm-runner.service` is a systemd unit to keep it running, hardened by default: its own
user, no access to the server's files or home directories ([Your app's own tools](security.md#your-apps-own-tools)). Several runners may serve one game
master (each with its own `worker` name): `budget_per_hour` is the game master's, and each runner counts what the others
spent, as the server sums it every minute.
Players use the GM as before: `/gm <text>`, its name in chat, or a conversation.

## Who pays: API credits or a subscription

The runner's sessions are Claude Code processes and sign in exactly as Claude Code does on that machine. You choose:

| Pay with | Do this |
|---|---|
| API credits ([Claude Console](https://platform.claude.com)) | Create a key; set `ANTHROPIC_API_KEY`, or put it in a file (mode 600) named by `api_key_file` |
| Your Claude subscription (Pro, Max, Team, Enterprise) | Run `claude setup-token` once (it prints a one-year token); set `CLAUDE_CODE_OAUTH_TOKEN`, or `oauth_token_file` |
| Amazon Bedrock, Google Vertex AI, Microsoft Foundry | Claude Code's own variables, such as `CLAUDE_CODE_USE_BEDROCK=1` |

A browser login (`claude login`) is not enough: each player's session has its own Claude settings folder and does not
see it. `--check` and the runner's first log line say which credential the sessions will use. A subscription has its
own usage limits and terms; API credits suit a server whose players are not your friends.

## Host size

Measured with the load test (`tools/loadtest`): real players (bots) on a NeoForge 1.21.1 server, every player starting
within a second and sending five requests (a burst: the worst case), the runner's default models, 4 cores, 16 GB,
the server on 2 cores and the runner on the other 2.

| Players talking at once | Live sessions (`max_live`) | First reply p50 / p90 | GM memory used | Verdict |
|---|---|---|---|---|
| 1 | 1 | 3.6 s / 4.2 s | 0.5 GB | fine on any host |
| 10 | 10 | 3.4 s / 6.6 s | 2.8 GB | fine on 2 GM cores |
| 20 | 20 | 3.6 s / 9.3 s | 4.9 GB | fine on 2 GM cores |
| 30 | 21 | 8.6 s / 15.1 s | 4.7 GB | too few live sessions: give it ~7 GB and `max_live` 30 |
| 50 | 21 | 17.8 s / 29.2 s | 4.7 GB | too few live sessions: give it ~11 GB, `max_live` 50, 4–6 cores |

No request was lost or left unanswered in any of these runs, every request was done, and the server stayed at TPS 20.
The 30 and 50 rows were held back by the test box's memory, not by the runner: with a live session per talking player
they need the memory in the last column.

Estimate (not measured), 100 active players arriving as on a real evening: the runner about 8 cores and 16 GB, the
server apart on 2–3 cores.

What sets the speed is memory: each live player conversation is one process of about 170–210 MB. While every player
who talks has a live session, replies take 2–4 s plus the work. With fewer live sessions than talking players, each
message restarts a session (about 2–3 s more, and CPU) and messages queue. So:

- **GM memory ≈ 200 MB × players who talk at once, plus 0.5 GB.** Set `max_live` to that number of players.
- **GM CPU**: 2 cores were enough for 20 players talking at once with every conversation live. What needs cores is
  many first messages in the same second (each starts a session, about 1.2 core-seconds): 50 players starting at once
  need 4–6 cores to answer within about 10 s; arrivals spread over a minute need 2–3.
- **The Minecraft server**: unchanged by the runner (TPS stayed 20 in every run); keep it on its own cores
  (`CPUAffinity=` in the unit, or `taskset`), so the GM never takes its CPU. The runner's processes are first for the
  out-of-memory killer (`oom_score_adj`), never the server.

Players who are online but quiet cost nothing: their sessions are suspended after 90 s and resumed when they write.

## Budget

Measured cost per request with the default models (a chat reply on Sonnet, big builds handed to Opus, memory kept by
Haiku): about **$0.023** for the load test's mix (greetings, small effects, questions, a small build) and **$0.054** for
the memory study's realistic mix with long conversations, i.e. **$0.50–1.20 per hour of a player actively talking**.
Quiet players and an empty server cost nothing.

`budget_per_hour` (US dollars over the last hour, `0` = none) caps the spend: once reached, no model turn starts and
players are told the game master has used its budget for now; their requests stay in the server's queue (an
hour at most) and are taken again once the last hour's spend is below the cap. Measured: a cap of $0.60/h tripped at $0.64 (the turns already running finish), no model call after, every
waiting player told. `ledger = "<file>"` writes one line per model call (who, which request, dollars, tokens, time)
if you want to see where it goes.

`max_workers` (default 32) bounds the requests worked on at once; past it players see "busy, you are #N in line".

## Models

| Lane | Default | Does |
|---|---|---|
| `[front]` | Sonnet 5.5, effort low | Every reply, small work |
| `[master]` | Opus 5.5, effort medium | Big builds and multi-step work the front hands over |
| `[consolidator]` | Haiku 5.5, effort low | Turns conversations into memory, off the reply path |

Each lane's `model` and `effort` can be changed in `runner.toml`; the measurements above are for these defaults.

All settings: [the runner's README](../../mcp/gm/runner/README.md).
