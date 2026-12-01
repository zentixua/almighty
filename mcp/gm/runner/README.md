# GM runner: one game master for many players

Almighty's own harness for running the game master when many players talk to it at once. It needs nothing beside
the server's mod and Claude credentials (API credits or a Claude subscription, see "Credentials"), and it uses only the mod's
public methods: any other harness can do the same through `requests.*` and `memory.*` (AGENTS.md, "Methods").

```sh
cp mcp/gm/runner/runner.example.toml runner.toml   # edit: token_file, budget_per_hour
export ANTHROPIC_API_KEY=…          # API credits; or CLAUDE_CODE_OAUTH_TOKEN=… from `claude setup-token` (a subscription)
uv run mcp/gm/runner/runner.py --config runner.toml --check   # bridge, character, settings; no model call
uv run mcp/gm/runner/runner.py --config runner.toml
```

## How it works

This is the design the memory study picked by measurement (E″: 30 scenarios, two repetitions; first reply p50 3.6 s,
p90 7.6 s; memory 0.96 in conversation, 0.91 later; agreements 0.96; no leak; at 50 players p50 4.6 s, nothing lost,
TPS 20; about 1 GM core-second per request).

- **The server holds the memory and the requests.** Every addressed message joins its player's request in the mod;
  the mod keeps each player's transcript, a dated observation log, agreements with a scope (that player, named
  players, everyone), what the GM did and where, and secrecy in code (a secret is the player's alone; a prank shows
  the act and hides who asked). A killed runner, a restart or a new model session loses nothing.
- **One dispatcher** takes requests (`requests.take`, the only long poll) and renews every lease it holds. Rights come
  from the lease: each call a session makes carries the request's `lease`, so the server acts as that player.
- **Front lane: one kept session per active conversation** (default Sonnet 5.5, effort low). Follow-ups go to the same
  session. A session idle for 90 s is suspended (its process ends) and resumed by id at the player's next message; a
  gap of 10 minutes, a kill, a restart or a full context starts a new session from the server's memory of that player.
  At most `max_live` processes live at once (the least recently used idle one is suspended past it; when all are busy,
  as in a burst, a new conversation waits for the first turn to end) and at most `max_starts` start at once, each
  given up to 180 s on a loaded host before it counts as failed. Any failure in a turn is retried on a fresh process (three attempts; a request that still
  fails goes back to the queue, and after two such rounds the player is told plainly). A turn that ends with text but
  no `say` sends that text.
- **Warm spares** (the study's M8): `spares` front processes are started ahead, before any player needs them (process
  up and connected, no prompt sent: memory and one start's CPU, no model call, no dollars). A new conversation claims
  one, so its first reply waits for no process start; the pool refills in the background through the start limiter,
  one at a time, only while a start slot is free, no player waits for a slot and the budget is not reached. Spares
  count against `max_live`, and conversations come first: a conversation that needs a slot closes a spare before it
  suspends anyone, and a refill never suspends a conversation (under full load there are no spares). A resume cannot
  use one (its session id is fixed when its process starts); the master and the consolidator have none (a master's
  player already has the front's "on its way" and its turn takes minutes; the consolidator is off the reply path). A
  spare has its own config directory, which the claiming conversation keeps for all its later sessions and resumes.
- **Master lane** (default Opus 5.5, effort medium): the front's `handoff {task}` passes a big build or multi-step
  work to lane `master` (`requests.handoff`); a fresh master session does it, checks it and tells the player itself.
- **Consolidator** (default Haiku 5.5, effort low): off the reply path, at most 3 at once plus 2 for lines that may
  bind someone else, it turns a player's new lines into dated observations and agreements (`memory.backlog` →
  `memory.consolidate`), one writer per player. During a turn the front records an agreement for others at once
  (`notes {share}`: a permission, a relay, a promise, a rule about one's own place, an announcement, a nickname others
  use). The server's check (`memory/SharedCheck`, the study's E4) keeps a secret request's agreement, reasons,
  personal facts and private nicknames from other players whatever the model writes.
- **The reply language** is read from the player's own words by the server and comes with every message.
- **Tools**: only Almighty's MCP tools (the server's `web.read` through `call`, allowed by the server's policy) and the
  runner's `handoff`. No Bash, no file access, no web fetch of its own, no subagents, no settings files; every tool
  definition is sent upfront. The character is the server's `game_master` note, read once at start, so every session
  shares one byte-stable prompt prefix (cached); the house norms come from the server with each request.

## Settings (`runner.toml`)

All optional; `runner.example.toml` lists them with their defaults. An unknown key is an error, never ignored.

| Setting | Default | Meaning |
|---|---|---|
| `url`, `token_file` | `http://127.0.0.1:25650`, none | The bridge and the agent token (or `ALMIGHTY_URL`, `ALMIGHTY_TOKEN`, `ALMIGHTY_TOKEN_FILE`) |
| `[front]`, `[master]`, `[consolidator]` | Sonnet 5.5 low, Opus 5.5 medium, Haiku 5.5 low | `model` and `effort` per lane |
| `max_live` | 24 | Live front processes (about 200–250 MB each): the GM's memory bound, also in a burst |
| `max_workers` | 32 | Requests held at once; past it new ones wait and players see "busy, you are #2" |
| `max_starts` | 4 | Process starts at once |
| `spares` | 2 | Front processes started ahead for new conversations (0: none); they count against `max_live` |
| `consolidators`, `urgent_consolidators` | 3, 2 | Consolidations at once |
| `budget_per_hour` | 0 (none) | US dollars per sliding hour; reached, no model turn runs and players see that the GM has used its budget |
| `api_key_file`, `oauth_token_file` | none | A file (mode 600) holding an API key or a `claude setup-token` token; otherwise the environment (below) |
| `idle_suspend`, `new_conversation_after`, `context_cap` | 90 s, 600 s, 150 000 tokens | Session keeping |
| `front_timeout`, `master_timeout` | 240 s, 600 s | Longest turn |
| `state_dir` | `~/.local/state/almighty-runner` | Session files (one Claude config directory per player or spare) |
| `oom_score_adj` | 1000 | The kernel's OOM killer takes GM processes first, never the server |
| `worker` | `runner` | The name the bridge counts this runner's calls under |
| `ledger` | none | A JSON-lines file: one line per model call (lane, player, request, dollars, tokens, start and turn time) and each crossing of the budget; `tools/loadtest` reads it |
| `allow_network_state_dir` | false | `state_dir` on a network or FUSE filesystem is refused: a model process can hang on exit there and keep its memory |

## Credentials

The model sessions are Claude Code processes (the Claude Agent SDK), and they authenticate exactly as Claude Code
does where the runner runs: the owner chooses there whether API credits or a Claude subscription pay for the GM.
`--check` and the start line say which one the sessions will use (never the secret).

| Pay with | Set (environment, or the file setting) |
|---|---|
| API credits (Claude Console) | `ANTHROPIC_API_KEY`, or `api_key_file` |
| A Claude subscription (Pro, Max, Team, Enterprise) | `CLAUDE_CODE_OAUTH_TOKEN` from `claude setup-token` (a one-year token), or `oauth_token_file` |
| Amazon Bedrock, Google Vertex AI, Microsoft Foundry | Claude Code's own variables (`CLAUDE_CODE_USE_BEDROCK=1` …) |
| An LLM gateway | `ANTHROPIC_AUTH_TOKEN`, `ANTHROPIC_BASE_URL` |

When several are set, Claude Code's order decides (a cloud provider, then a gateway token, then an API key, then a
subscription token). A browser login (`claude login`) is **not** seen by the sessions: each player's session has its own
Claude config directory, and Claude Code keeps a login inside the config directory (an `apiKeyHelper` in your user
settings is not read either; one in managed settings is); use `claude setup-token` for a subscription. Check Anthropic's terms for what a subscription may serve: API credits are the safe choice for a server
whose players are not the owner's friends.

## Host

Keep the server and the GM apart: the study's unpinned 50-player run starved the server of CPU, and a run whose GM
processes grew to 13 GB had the kernel kill the Minecraft server. Measured: 50 players need about 2 cores and 4 GB
for the server and about 4 cores and 12 GB for the GM (24 live sessions); pin them to separate cores
(`CPUAffinity=` in the units, or `taskset`) and keep `oom_score_adj = 1000` (the default). `almighty-gm-runner.service`
is an example systemd unit.

The load test of this runner (`tools/loadtest`, X7) measured one live session at 170–210 MB and the GM's CPU at about
0.3 core-seconds per model turn plus 0.9 per process start (a new or resumed session). Set `max_live` to what the
GM's memory holds (it bounds the processes, bursts included); below the number of players talking at once, every
message is a resume (a process start), so replies slow down but nothing is lost: on two GM cores, 20 players with every
conversation live answered at p50 3.6 s / p90 9.3 s, while 50 players on 21 live sessions took p50 17.8 s. For the
speed the owner wants, give the GM about 200 MB per player who talks at once. Spares (`spares`, default 2) take
their memory from `max_live`, not on top of it: the memory bound stays `max_live` × about 200 MB, and while fewer
conversations are live than that, up to `spares` of the free slots hold a started process (about 200 MB each, idle).
They move a new conversation's process start (X7: 2.3 s plus up to 3.7 s waiting for a start slot at 50 players) off
its reply path onto the idle time before it; the CPU per start is the same, plus a start for a spare closed unused
(at a stop, or when a conversation needs its slot). Leave `max_live` a few above the conversations that are live at
once, or the pool stays empty and new conversations start their own process as before. Routine consolidation waits while
replies wait for a slot. Keep `state_dir` on local disk: a
model process whose config directory is on a network or FUSE mount can hang on exit and keep its memory.

## Tests

`python3 -m unittest discover -s mcp/gm/runner/tests` (no model, no server): live cap, retry, start limiter,
suspend and resume, new sessions, warm spares, consolidator queue, reply language, lease on every turn, rescue, follow-ups, master
lane, budget and max workers, tools.
