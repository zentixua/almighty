# GM runner: one game master for many players

Almighty's own harness for running the game master when many players talk to it at once. It needs nothing beside
the server's mod and Claude credentials (API credits or a Claude subscription, see "Credentials"), and it uses only the mod's
public methods: any other harness can do the same through `requests.*` and `memory.*` ([methods](../../../docs/architecture/bridge-and-mcp.md#methods)).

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
  At most `max_live` processes live at once, masters and consolidations included (the least recently used idle
  conversation is suspended past it; when all are busy,
  as in a burst, a new conversation waits for the first turn to end) and at most `max_starts` start at once, each
  given up to 180 s on a loaded host before it counts as failed. Any failure in a turn is retried on a fresh process (three attempts; a request that still
  fails goes back to the queue, and after two such rounds the player is told plainly). A turn that ends with text but
  no `say` sends that text.
- **Rule wakes** (E5.5): a request the server marks `system` (a rule's `wake`, E5.3) is no player's message. The front
  gets its own prompt ("a rule woke you": the note and the events it saw are data), acts with the lease (the rule
  creator's rights), says nothing unless the rule asks for it, and the consolidator never runs for it (its subject is
  a rule).
- **Master lane** (default Opus 5.5, effort medium): the front's `handoff {task}` passes a big build or multi-step
  work to lane `master` (`requests.handoff`); a fresh master session does it, checks it and tells the player itself.
- **Consolidator** (default Haiku 5.5, effort low): off the reply path, at most 3 at once plus 2 for turns that
  bind someone else (the front recorded a `share`, or the player named another player), it turns a player's new lines
  into dated observations and agreements (`memory.backlog` → `memory.consolidate`), one writer per player. During a
  turn the front records an agreement for others at once (`notes {share}`: a permission, a relay, a promise, a rule
  about one's own place, an announcement, a nickname others use).
- **Privacy** (ADR-11): the front sets `keep_private` (none, secret, prank) on its replies; the server reads no words
  for it. The server guarantees what code can: a flag only rises, ownership is checked, and nothing from a secret
  request is shared (rule 0, `memory/SharedCheck`). Whether an agreement carries a private reason, a personal fact, a
  name told only to the GM or a quote is the front's words and, with `agreement_gate = true`, a second cheap call per
  consolidation that keeps such agreements the player's own (spike Q11: 10 leaks shared against the old word lists'
  11, 53 needed agreements held back against 58, over 283 agreements, by a model reviewer). Other harnesses get rule 0
  and whatever their own model decides.
- **The reply language**: the server sends the player's game language (their client's locale) with every message;
  the front replies in the language of the player's own words.
- **Tools**: only Almighty's MCP tools (the server's `web.read` through `call`, allowed by the server's policy) and the
  runner's `handoff`. No Bash, no file access, no web fetch of its own, no subagents, no settings files; every tool
  definition is sent upfront. This is on purpose, the strictest isolation: everything the GM does goes through the
  bridge's rights and journal; `tools = "workshop"` gives the built-in tools inside a sandbox (see "Workshop"). The base is the server's `almighty:base` note (`gm/base.md`), the whole system prompt's own text,
  read at start and again when it changes (checked every 5 minutes; new sessions take the new one), so every session
  shares one byte-stable prompt prefix (cached); how to work a request is the mod's note `almighty:requests` (E7.4),
  sent first in each new session with the runner's few lines of its own (a mod before E7.4: the runner's words stay
  in the system prompt); each GM's role (`requests.take` → `role`: the owner's copy or a template,
  E7.2) is the first thing a new session reads, and the house norms come from the server with each request.

## Settings (`runner.toml`)

All optional; `runner.example.toml` lists them with their defaults. An unknown key is an error, never ignored.

| Setting | Default | Meaning |
|---|---|---|
| `url`, `token_file` | `http://127.0.0.1:25650`, none | The bridge and the agent token (or `ALMIGHTY_URL`, `ALMIGHTY_TOKEN`, `ALMIGHTY_TOKEN_FILE`) |
| `[front]`, `[master]`, `[consolidator]` | Sonnet 5.5 low, Opus 5.5 medium, Haiku 5.5 low | `model` and `effort` per lane |
| `max_live` | 24 | Live model processes of every lane (about 200–250 MB each): the GM's memory bound, also in a burst |
| `max_workers` | 32 | Requests held at once; past it new ones wait and players see "busy, you are #2" |
| `max_starts` | 4 | Process starts at once |
| `consolidators`, `urgent_consolidators` | 3, 2 | Consolidations at once |
| `agreement_gate` | false | A second cheap call (the consolidator's model) over every agreement for others before it is written; what it keeps stays the player's own. A gate that fails shares nothing |
| `budget_per_hour` | 0 (none) | US dollars per sliding hour; reached, no model turn runs and players see that the GM has used its budget. With a `ledger`, a restart reads the last hour back (the cap is never reset by restarting). The cap is the agent's: each minute the runner tells the server its spend and gets the agent's sum over every runner, and the others' part counts too (G20), so several runners stop together |
| `tools` | `none` | `none`: only Almighty's tools. `workshop`: also Claude Code's file and shell tools inside its sandbox and the hardened unit (see "Workshop"), with `workshop_domains` (network allow list) and `workshop_deny` (more paths no session may read or write) |
| `system_prompt` | `preset` | `preset`: the mod's base appended to Claude Code's own system prompt (the measured setup). `plain`: the base alone (spike Q7 with tools off: same behaviour, about 10% fewer prefix tokens) |
| `api_key_file`, `oauth_token_file` | none | A file (mode 600) holding an API key or a `claude setup-token` token; otherwise the environment (below) |
| `idle_suspend`, `new_conversation_after`, `context_cap` | 90 s, 600 s, 150 000 tokens | Session keeping |
| `front_timeout`, `master_timeout` | 240 s, 600 s | Longest turn |
| `state_dir` | `~/.local/state/almighty-runner` | Session files (one Claude config directory per player) |
| `oom_score_adj` | 1000 | The kernel's OOM killer takes GM processes first, never the server |
| `worker` | unset: `runner-` and a hash of the host and `state_dir` | the name the bridge counts this runner by (its rate limit, its spend in the agent's shared budget): each runner needs its own, and keeps it across restarts |
| `ledger` | none | A JSON-lines file: one line per model call (lane, player, request, dollars, tokens, start and turn time) and each crossing of the budget; `tools/loadtest` reads it |
| `session_mode` | `stateless` | `stateless` (the default since E8.3): each request runs on one of `pool` warm processes, cleared between requests, with the server's `context` as its only memory (same cost and recall at 10 players with half the memory, spike Q4.2; no recall gap on long conversations, a follow-up after a build or the next day, E8.1; latency then depends on the pool's size). `kept`: one session per conversation, suspended when idle and resumed by id (a small server may keep it: a warm session answers a follow-up a little cheaper) |
| `pool` | `auto` | Stateless only: how many warm processes. `auto`: from free memory (70% of it at about 220 MB a process), never more than `max_live` less a reserve for masters and urgent consolidations (a number is capped the same way; stateless needs `max_live` ≥ 2); or a number. A process that dies or hangs is ended and replaced, retried until it starts. While every process is spoken for, new requests stay queued and players see "busy, you are #2" (`capacity`) |
| `allow_network_state_dir` | false | `state_dir` on a network or FUSE filesystem is refused: a model process can hang on exit there and keep its memory |

## Workshop (`tools = "workshop"`, E8.7)

By default a session has only Almighty's tools: what it does in the game goes through the bridge (rights, journal).
`tools = "workshop"` also gives each session Claude Code's file and shell tools (Bash, Read, Write, Edit, Glob, Grep),
so a GM can write a datapack, run a script or crunch data, inside two layers (spike Q9; either alone leaves a hole):

- **Claude Code's sandbox, per session** (`sessions.workshop`): `dontAsk`, never `bypassPermissions` (it turns the
  sandbox's network allow list off), unsandboxed commands off, network only to `workshop_domains`, reads and writes
  of the runner's state, the bridge token's whole folder, the model credential files and `workshop_deny` (required: at
  least the Minecraft server's directory) denied; no secret in the tools' environment (Claude Code's own scrub of the
  model credential, no `ALMIGHTY_*` variables); writes only in the session's own folder (`<state_dir>-workshop/<session>`). No web, no
  subagents, no skills.
- **The OS boundary** (`almighty-gm-workshop.service`): an own transient user, the server's directory invisible,
  private `/tmp`, `/proc` limited to its own processes, loopback plus an egress allow-list proxy, task and memory
  caps. Give the model credential through `LoadCredential=` (or let the egress proxy add it), never a readable file.

What a workshop makes enters the world only through Almighty's levers (`file`, `notes`, `command`, `build`, with
their rights and journal); nothing it writes reaches `mods/` or the world folder. A tool-less harness gets the web
through the server's `web.read`. Cost per session start (spike Q9): 2.45 s to a first result with the sandbox, 3.48 s
with both layers, against 1.87 s without; about 215 MB per process either way.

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
is an example systemd unit, hardened by default (`systemd-analyze security`: 1.2, "OK"): a user of its own, the
system read-only, no home directories, the server's directory out of reach (the token comes in as a systemd
credential, `ALMIGHTY_TOKEN_FILE=%d/token`), no privileges, memory and tasks bounded. Model credentials come through its
`EnvironmentFile` or as credentials too (runner.example.toml); `state_dir` and `ledger` belong under
`/var/lib/almighty-gm-runner`, the only place it may write. The sessions have no built-in tools; what the GM does in the outside world is not
in the server's journal, and this unit is what keeps that small. Another harness's tools are its owner's choice
([Safety and security](../../../docs/guide/security.md#your-apps-own-tools)).

The load test of this runner (`tools/loadtest`, X7) measured one live session at 170–210 MB and the GM's CPU at about
0.3 core-seconds per model turn plus 0.9 per process start (a new or resumed session). Set `max_live` to what the
GM's memory holds (it bounds every model process, conversations, masters and consolidations alike, bursts included;
an urgent consolidation goes first); below the number of players talking at once, every
message is a resume (a process start), so replies slow down but nothing is lost: on two GM cores, 20 players with every
conversation live answered at p50 3.6 s / p90 9.3 s, while 50 players on 21 live sessions took p50 17.8 s. For the
speed the owner wants, give the GM about 200 MB per player who talks at once. Routine consolidation waits while
replies wait for a slot. Keep `state_dir` on local disk: a
model process whose config directory is on a network or FUSE mount can hang on exit and keep its memory.

## Tests

`python3 -m unittest discover -s mcp/gm/runner/tests` (no model, no server): live cap, retry, start limiter,
suspend and resume, new sessions, consolidator queue, reply language, lease on every turn, rescue, follow-ups, master
lane, budget and max workers, tools.
