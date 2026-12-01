# GM runner: one game master for many players

Almighty's own harness for running the game master when many players talk to it at once. It needs nothing beside
the server's mod and an Anthropic API key (or the owner's own Claude login, see below), and it uses only the mod's
public methods: any other harness can do the same through `requests.*` and `memory.*` (AGENTS.md, "Methods").

```sh
cp mcp/gm/runner/runner.example.toml runner.toml   # edit: token_file, budget_per_hour, backend
export ANTHROPIC_API_KEY=…
uv run mcp/gm/runner/runner.py --config runner.toml --check   # bridge, character, settings; no model call
uv run mcp/gm/runner/runner.py --config runner.toml
```

## Two backends

| | `backend = "cli"` (default) | `backend = "api"` |
|---|---|---|
| How | one Claude Code process per live conversation (the Claude Agent SDK) | the Messages API called from the runner process itself (Anthropic's Python SDK, `api.py`); a conversation is its message list |
| Auth | an API key, or the owner's own Claude subscription | **an API key only** (`ANTHROPIC_API_KEY` or `api_key_file`, mode 600). **A subscription needs the CLI backend.** |
| Memory per live conversation | about 200 MB (X7: 167–212 MB measured) | kilobytes: its message list (M7 rig, stand-in model: 52 live conversations after five requests each held 586 KB in all; real model turns are larger and not yet measured) |
| Players talking at once, 16 GB host | **about 20** (X7: every gate met at 20 with every conversation live; at 30 and 50 only 21 sessions fit, first reply p50 8.6 and 17.8 s) | **50 measured, all live**, with a stand-in model (M7: runner 139 MB RSS in all, 0.02 GM core-s per request, no wait for a live slot or a start, where the CLI backend's real 50-player run waited 5.3 s for a live slot, 3.7 s for a start slot and 2.3 s for the start itself). With a real model the limit is the API key's rate limits, not the host (paid runs pending) |
| Resume after an idle suspend | a new process (start slot + about 2–3 s start under load) | a file read |

Both do the same job on the same leases, memory, tools, character, budget and ledger; only how a model turn runs
differs. The api backend's message list is cached at the API: one byte-stable prefix per lane (the mod's tools, then
the character with the lane's words and the server's MCP instructions) and each conversation's history at its last
two user turns, so a follow-up within 5 minutes re-reads it at the cache price. Errors: the SDK retries 429, 529, other
5xx, connection errors and timeouts with exponential backoff (`api_retries`, honouring `retry-after`); a turn still
failing is a failed attempt as on the CLI (retried fresh, then requeued, then the player is told). A refused request
on Sonnet 5.5 or Opus 5.5 is re-run by the API on a fallback model (`fallbacks`, server-side; off with `false`).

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
- **Master lane** (default Opus 5.5, effort medium): the front's `handoff {task}` passes a big build or multi-step
  work to lane `master` (`requests.handoff`); a fresh master session does it, checks it and tells the player itself.
- **Consolidator** (default Haiku 5.5, effort low): off the reply path, at most 3 at once plus 2 for lines that may
  bind someone else, it turns a player's new lines into dated observations and agreements (`memory.backlog` →
  `memory.consolidate`), one writer per player. During a turn the front records an agreement for others at once
  (`notes {share}`: a permission, a relay, a promise, a rule about one's own place, an announcement, a nickname).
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
| `consolidators`, `urgent_consolidators` | 3, 2 | Consolidations at once |
| `budget_per_hour` | 0 (none) | US dollars per sliding hour; reached, no model turn runs and players see that the GM has used its budget |
| `auth`, `api_key_file` | `api_key` | `api_key`: `ANTHROPIC_API_KEY` or the file; `subscription`: the owner's own Claude login |
| `idle_suspend`, `new_conversation_after`, `context_cap` | 90 s, 600 s, 150 000 tokens | Session keeping |
| `front_timeout`, `master_timeout` | 240 s, 600 s | Longest turn |
| `state_dir` | `~/.local/state/almighty-runner` | Session files (one Claude config directory per player) |
| `oom_score_adj` | 1000 | The kernel's OOM killer takes GM processes first, never the server |
| `worker` | `runner` | The name the bridge counts this runner's calls under |
| `ledger` | none | A JSON-lines file: one line per model call (lane, player, request, dollars, tokens, start and turn time) and each crossing of the budget; `tools/loadtest` reads it |
| `allow_network_state_dir` | false | `state_dir` on a network or FUSE filesystem is refused: a model process can hang on exit there and keep its memory |

**API key or subscription.** Run with an API key for any server you host for others. A Claude subscription (Max) may
power the game master only on the owner's own server, played by the owner and their friends: `auth = "subscription"`
uses the Claude login of the user the runner runs as (`claude` signed in once) and passes no key. **A subscription
works only with `backend = "cli"`**; the api backend refuses it at start. The key is never logged.

## Host

The api backend needs none of the GM memory below: one Python process (about 140 MB at 50 players in the load
rig) and no model process. Keep the server's own cores and memory as below.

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
speed the owner wants, give the GM about 200 MB per player who talks at once. Routine consolidation waits while
replies wait for a slot. Keep `state_dir` on local disk: a
model process whose config directory is on a network or FUSE mount can hang on exit and keep its memory.

## Tests

`python3 -m unittest discover -s mcp/gm/runner/tests` (no model, no server): live cap, retry, start limiter,
suspend and resume, new sessions, consolidator queue, reply language, lease on every turn, rescue, follow-ups, master
lane, budget and max workers, tools; every one of them that applies to both backends runs on both (the api backend's
real code on a stub transport). `test_api.py`: the tool loop, cache breakpoints and the byte-stable prefix, the disk
store, cost from usage, lanes, the MCP client, and the SDK's retries of 529/429/timeouts on a mock HTTP transport
(needs `anthropic` and `httpx`).
