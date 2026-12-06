# GM host: one Claude Code session per mind

The host runs the game master's minds. A mind is a separate stock Claude Code session the mod opens (`mind open`,
or the owner's default route for a person's first line); the host starts it through the official
[Agent SDK](https://code.claude.com/docs/en/agent-sdk/typescript), hands it what the mod delivers to its inbox, and
tells the mod when each delivery was read. Everything else is the mod's: who hears a line (rules with `claim`),
rights, scopes, files, the fence after a stop, the inbox and its acknowledgements. The host keeps no routing table,
no scope or file records and reads no words.

```sh
cd mcp/gm/host
npm ci && npm run build
cp host.example.toml host.toml                 # set token_file (the host agent's token, config/almighty/token)
export ANTHROPIC_API_KEY=…                     # or CLAUDE_CODE_OAUTH_TOKEN=… from `claude setup-token` (required: no login fallback)
node dist/src/main.js --config host.toml --check   # bridge, host protocol, base instruction, plugin; no model call
node dist/src/main.js --config host.toml
```

Node.js 20 or newer. The Agent SDK brings its own Claude Code; nothing else is installed.

## How it works

- **The mod's protocol, nothing else.** The host is the mod's host agent (`[minds] host_agent`, `gm` by default) and
  speaks only the host methods on `/rpc` (contract C5): `host.minds` at start, then a long poll `host.poll {after,
  wait}` that yields `open`, `set`, `close`, `line`, `note` and `stop` items. The mod keeps the cursor; the host also
  keeps the last one in its state file, so a crash re-reads nothing it already handled.
- **One session per mind.** Each mind is one `query()` with streaming input, started on its first delivery (or
  resumed by its session id, which the host reports with `host.session` and the mod keeps). Its MCP server is the
  bridge's `/mcp` with the mind's own token from the mod, so every call it and its subagents make is the mind's,
  with the mind's rights. Its system prompt is Claude Code's own with the mod's base instruction and the mind's brief
  appended (`systemPrompt` preset, not recorded, so a new base or brief applies to the next start).
- **Deliveries.** A person's line goes in as human input read at the next tool boundary (`priority: "next"`,
  `origin: {kind: "human"}`); a note from a rule, another mind, a timer or the server goes in as a declared scheduled
  run (`origin: task-notification / scheduled-trigger`, `priority: "later"`, `CLAUDE_CODE_HOST_SCHEDULED_RUN=1`),
  never as a person's words. Each carries the envelope the base instruction describes:
  `[player Alex · via chat · 10:02:15 · delivery d7] text`, `[rule dusk · …]`, `[mind judge · …]`, `[event server
  restart · …]`, `[host · 10:02:15] …`. A person's line names what touches them now when anything does (the mod's
  `touching`): `[player Alex · via chat · 10:02:15 · delivery d7 · in: scope mind:raid-host/raid (paused), claim
  raid-join→raid-host] text`. The host acks a delivery (`host.ack`) when the result of the turn that read
  it arrives (a person's line by the uuid the result echoes; a note, whose uuid Claude Code need not echo, by the
  turn that began after it was handed over); a delivery handed over twice (a redelivery while the mind still holds
  it) is dropped, and one already acked is acked again. A turn that failed at the provider (rate limit, overload)
  and a zeroed result (a failed start) ack nothing: the delivery goes in again after a pause, or comes back from the
  mod after a restart.
- **Stop.** A `stop` item comes after the mod has fenced the mind's scopes and turned their work off. The host
  interrupts the running turn, calls `stopTask` for every live background task (a task stopped this way does not
  resume), hands over the stop line after everything delivered before it
  (`[player Alex · via /gm stop · 12:03:41 · stop s4] Turned off: … Background tasks stopped: …`) and says
  `host.stopped` when the turn that read it ended and everything handed over before it (the interrupt's
  `still_queued` included) was read too: then the mod lifts the fence. The stop is kept in the state file and
  `host.stopped` retried until the mod accepts it; after a host restart an unread stop is handed over again. When
  Claude Code does not answer the interrupt or `stopTask` within 5 s, the host ends the process (its tasks end with
  it) and the resumed session reads the stop line. A mind that never ran is confirmed at once.
- **Reports.** `host.report {mind, tasks, spend_usd}` after every change of the live background task set and after
  every turn (`spend_usd`: what that turn added, from the session's running cost total; spend the mod has not
  accepted yet is sent again with the next report).
- **Leftovers.** A host that was killed cannot end its minds' processes, and Claude Code finishes what it holds
  after its input closes. Before it resumes anything, a host ends every process still working in one of its minds'
  directories (`state_dir/minds/`, `leftovers.ts`), so a resumed session never acts beside the one it continues. Under
  the systemd unit the service's control group ends them with the host anyway. One `state_dir` belongs to one
  host: a second host started on it would end the first one's minds.
- **Restart.** After a restart (of the host, or of the server: the bridge was unreachable for a while) the host reads
  `host.minds` again; the mod hands every unacked delivery back with `redelivered` and the effects already made for
  it, and the envelope says so. Each mind whose background tasks the restart ended is told which ones, as a host
  note, and resumes by its session id. A process that dies on its own is resumed the same way (after 1 s, doubling
  up to 5 min); the turn it had not answered goes again. After three failures in a row the mod hears
  `host.limit failed`.
- **Room (`max_live`).** Each live process is about 200–250 MB. Past `max_live`, the least recently used mind with
  no turn running and no background task is parked (its process ends; its next delivery resumes the session). When
  every live mind is busy, a new one waits for the first to go idle and the mod hears `host.limit limit`, so the
  person sees their place in line.
- **Budget.** `budget_usd_per_hour` caps every mind of this host together over a sliding hour, kept in the state file
  (a restart does not reset it). Reached: no new turn starts, every background task is stopped, the mod hears
  `host.limit budget` (and once more for each mind whose delivery waits); held deliveries go in once the hour's
  spend falls below the cap. A mind's own lifetime budget (`mind open {budget_usd}`) is the mod's, from the reports.
- **The provider's limit.** A rate-limit refusal or overload holds new turns until the provider's reset time (else
  `model_limit_pause_s`) and the mod hears `host.limit model_limit`.
- **What a mind may use.** The Almighty tools, subagents (`Agent`, `TaskStop`, `TaskOutput`, `SendMessage`) and the
  plugin's skills. Shell, file, web, cron, wake-up, remote-trigger, push and monitor tools are denied in the session
  and in every subagent (`permissionMode: dontAsk`): what a mind does goes through the bridge, its rights and its
  journal, and a durable timer is a mod rule, not a session's. No settings file, CLAUDE.md or user setting is read
  (`settingSources: []`).
- **The plugin** (`plugin/almighty`, loaded by path; its own MCP server is skipped, the host connects the mind's):
  the skills, and the `worker` subagent (Sonnet, background) for long world work, so the conversation stays free to
  answer.
- **Models.** The mod names a mind's model by family (`opus`, `sonnet`, `haiku`); `[models]` maps them to ids
  (default Opus 5.5, Sonnet 5.5, Haiku 5.5). Effort comes from the mod, else `effort` (default `low`: measured on
  conversations; heavy work goes to the background).

## Settings

`host.example.toml` lists every key (TOML, or the same keys in a `.json` file); an unknown key is an error.

| Setting | Environment | Default | Meaning |
|---|---|---|---|
| `url` | `ALMIGHTY_URL` | `http://127.0.0.1:25650` | The bridge |
| `token_file` | `ALMIGHTY_TOKEN_FILE` (or the token in `ALMIGHTY_TOKEN`) | none | The host agent's token |
| `state_dir` | `ALMIGHTY_HOST_STATE_DIR` | `~/.local/state/almighty-gm-host` | State file, log, each mind's working directory |
| `max_live` | `ALMIGHTY_HOST_MAX_LIVE` | 8 | Live processes at once (0: no cap) |
| `budget_usd_per_hour` | `ALMIGHTY_HOST_BUDGET_USD_PER_HOUR` | 0 (none) | Dollars per sliding hour over every mind |
| `plugin_dir` | `ALMIGHTY_HOST_PLUGIN_DIR` | this repository's `plugin/almighty` | The plugin |
| `default_model`, `effort` | | `opus`, `low` | For a mind the mod leaves them empty |
| `[models]` | | Opus, Sonnet, Haiku 5.5 | Family → model id |
| `time_zone` | | this machine's | The envelope clock |
| `poll_wait_s`, `model_limit_pause_s` | | 25, 30 | Long poll; pause after a rate limit with no reset time |
| `worker` | | `host` | The name the bridge counts this host by |
| `control_socket` | `ALMIGHTY_HOST_CONTROL_SOCKET` | none | A local control socket (below) |
| `stub_claude` | | 0 (Claude Code) | Test runs only: every mind on the stub (below), answering after this many ms |

The config file is `--config <file>` or `ALMIGHTY_HOST_CONFIG`. The bridge over TLS (`https://`) must present a
certificate Node.js trusts (`NODE_EXTRA_CA_CERTS` for your own CA).

**Control socket.** With `control_socket` set, the host listens on that Unix socket (mode 600: only its own user)
for one JSON command per line: `{"compact": "<mind>"}` hands that mind's session Claude Code's `/compact` (after what
it already holds; `host.jsonl` records `compact_request` and the session's `compact_boundary`). The live measurement
(`tools/live`, check 2) forces a compaction this way; the mod's protocol has no such lever, since compaction is the
session's own. Off by default.

**Stub minds.** With `stub_claude` above 0 (milliseconds) no Claude Code process starts: every mind is the host's
stub (`src/stub.ts`, the same stand-in `npm test` drives by hand). Each turn waits that long, then says one line to
each person whose line it read, through the mind's own MCP server (`say` to `to/<player>`, the text naming the
deliveries it read), and ends; notes and stop lines get no answer, and nothing is spent. The release load gate
(`tools/live`, "Release load gate") runs the host this way to measure the server, the bridge and the host without a
model. Never set it on a server people play on: nobody would answer them.

## Credentials

The minds are Claude Code processes and sign in exactly as Claude Code does for the user the host runs as; the host
never asks for a login of its own. In Claude Code's order: a cloud provider (`CLAUDE_CODE_USE_BEDROCK=1` …), a gateway
token (`ANTHROPIC_AUTH_TOKEN`), an API key (`ANTHROPIC_API_KEY`, Claude Console credits), a subscription token
(`CLAUDE_CODE_OAUTH_TOKEN` from `claude setup-token`). One of them must be set: the host refuses to start real minds
when Claude Code would fall back to that user's `claude login`, which spends whichever account happens to be signed in
on the machine (an owner's personal one), against its own limits. Use an account kept for the server. `--check` and the first log
line say which one applies (never the secret). Check Anthropic's terms for what a subscription may serve: API credits
are the safe choice for a server whose players are not the owner's friends.

## Running as a service

`almighty-gm-host.service` is an example systemd unit, hardened like the server's own: a user of its own, the system
read-only, the server's files out of reach (the token comes in as a credential), memory and tasks bounded, first for
the out-of-memory killer, cores apart from the server. Model credentials go in its `EnvironmentFile` (mode 600). With
Model credentials: an API key or a `claude setup-token` token. On SIGTERM the host ends every
process at once; the mod redelivers what was not acked and the next start tells each mind which tasks ended.

## State

`state_dir/host-state.json` (the last cursor, each mind's session id and live tasks, cost totals, the hour's spend),
`state_dir/host.jsonl` (one line per event: deliveries, results, stops, limits, errors) and `state_dir/minds/<name>/`
(each mind's working directory; Claude Code keeps the transcripts under its own config directory, keyed by it). Keep
it on a local disk.

## Tests

`npm test` (no model, no server): a fake bridge speaks the host protocol over HTTP and a fake Claude Code answers
turns, so the tests cover delivery order and ack, the stop sequence and its confirmation, restart redelivery and
resume, a process that dies, parking at `max_live`, the hourly budget, the provider's limit, spend reports, the
options each mind is started with and the control socket. CI runs them on every pull request.
