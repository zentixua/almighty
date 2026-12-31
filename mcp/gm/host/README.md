# GM host: one Claude Code session per mind

The host runs the game master's minds. A mind is a separate stock Claude Code session the mod opens (`mind open`,
or the owner's default route for a person's first line); the host starts it through the official
[Agent SDK](https://code.claude.com/docs/en/agent-sdk/typescript), hands it what the mod delivers to its inbox, and
tells the mod when each delivery was read. Everything else is the mod's: who hears a line (rules with `claim`),
rights, scopes, files, the fence after a stop, the inbox and its acknowledgements. The host keeps no routing table,
no scope or file records and reads no words.

A mind is stock Claude Code with every default tool, run inside a box that holds only its own workspace; the bridge
is the box's only door into the world, and the server's rights table decides who gets a box (`workspace`) and the web
(`web`). Details: "The box" below.

```sh
cd mcp/gm/host
npm ci && npm run build
cp host.example.toml host.toml                 # set token_file (the host agent's token, config/almighty/token)
export ANTHROPIC_API_KEY=…                     # or CLAUDE_CODE_OAUTH_TOKEN=… from `claude setup-token` (boxes need one of these)
node dist/src/main.js --config host.toml --check   # bridge, host protocol, base instruction, plugin, a canary box; no model call
node dist/src/main.js --config host.toml
```

The release ships it as one npm package, `almighty-gm-host-<version>.tgz`, packed by `npm run pack` (`pack.mjs`): the
built host, the plugin, the example settings, the systemd units and the licence. The host finds its plugin and its
packages both in this checkout and where npm installed it. `private` in `package.json` keeps a stray `npm publish` here
from putting it on the npm registry; the packed copy leaves it out, so that the owner of the name can publish the
release's own file (CI only dry-runs that).

Node.js 22.12 or newer, Linux for boxes, and bubblewrap, socat and ripgrep (below: without root too). The Agent SDK
brings its own Claude Code and the sandbox runtime comes with the host's packages.
Without `--config` the first run sets the host up (`src/setup.ts`): it finds the server in the current folder or
`--server`, asks in the terminal for what is missing (address and token, what pays for the model, dollars an hour) and saves it in
`~/.almighty-gm-host` for this user only. Installing it on a server (one command, the package, boxes, credentials, the systemd unit): [Install the GM
host](https://github.com/zentixua/almighty/blob/main/docs/install/gm-host.md).

## How it works

- **The mod's protocol, nothing else.** The host is the mod's host agent (`[minds] host_agent`, `gm` by default) and
  speaks only the host methods on `/rpc` ([the host protocol](https://github.com/zentixua/almighty/blob/main/contributing/architecture/minds.md#the-host-protocol)): `host.minds` at start, then a long poll `host.poll {after,
  wait}` that yields `open`, `set`, `close`, `line`, `note` and `stop` items. The mod numbers the items; the host
  keeps the last number in its state file, so a crash re-reads nothing it already handled.
- **One session per mind.** Each mind is one `query()` with streaming input, started on its first delivery (or
  resumed by its session id, which the host reports with `host.session` and the mod keeps). Its MCP server is the
  bridge's `/mcp` with the mind's own token from the mod, so every call it and its subagents make is the mind's,
  with the mind's rights. Each subagent's bridge calls act in a scope of its own (`subscopes.ts`, the SDK's hooks):
  at its start the host fixes `<mind's current scope>/<type>-<first 8 of its id>` (at the depth limit it shares the
  current one), stamps `scope` on each of its `mcp__almighty__*` calls (replacing one the model gave), and when it
  is stopped (by the mind, the budget or an interrupt) stops that scope as the mind, so its jobs, rules and bots end with it. A subagent's shell
  commands get that scope as `ALMIGHTY_SCOPE`, which `gm` sends; a raw `curl` to the bridge is not stamped. Its system prompt is Claude Code's own with the mod's base instruction and the mind's brief
  appended (`systemPrompt` preset, not recorded, so a new base or brief applies to the next start).
- **Deliveries.** A person's line goes in as human input (`origin: {kind: "human"}`); a note from a rule, another
  mind, a timer or the server goes in as a declared scheduled run (`origin: task-notification / scheduled-trigger`,
  `CLAUDE_CODE_HOST_SCHEDULED_RUN=1`), never as a person's words. A mind hears both while it works, at the next tool
  boundary (`priority: "next"`). A person's line does not wait for whatever the mind is busy with (a long
  answer, a call, a command, a compaction): one still unread after three seconds, or at once during a compaction, is
  taken back out of Claude Code's queue and answered by a copy of the conversation (`aside.ts`), while the running work
  goes on untouched. See "Copies" below. Each carries the envelope the
  base instruction describes: `[player Alex · via chat · 10:02:15 · delivery d7] text`, `[rule dusk · …]`, `[mind
  judge · …]`, `[event server restart · …]`, `[host · 10:02:15] …`. A person's line names what touches them now when
  anything does (the mod's `touching`): `[player Alex · via chat · 10:02:15 · delivery d7 · in: scope
  mind:raid-host/raid (paused), claim raid-join→raid-host] text`, and before it where they stood and what their
  crosshair was on (`at 12 64 -30 minecraft:overworld · looking at minecraft:chest 13 64 -31`).
  The host acks a delivery (`host.ack`) with
  the turn that read it: Claude Code says of every message when a turn took it and when it is done with
  (`command_lifecycle`), and the turn is over once its result is here and nothing it read is open. A Claude Code that
  does not say it is told in `host.jsonl` (`no_message_frames`); there each result's own list says what its turn read. A turn that read one person's line alone sends
  its last text with the ack (`reply`): the mod says it to that person when the turn said and did nothing for them, so
  an answer written as text still reaches them (a turn that read several lines names no addressee and sends none; the
  mod then tells the person the mind did not answer). A delivery handed over twice (a redelivery while the mind still
  holds it) is dropped, and one already acked is acked again. A turn that failed at the provider (rate limit,
  overload) acks nothing: Claude Code keeps what it read, so after a pause one short host note starts the turn again
  and that note's turn takes the delivery (handing it over again added a copy per retry). A zeroed result (a failed start) acks nothing either: the delivery goes in again when the process is back,
  or comes back from the mod after a restart.
- **Stop.** A `stop` item comes after the mod has fenced the mind's scopes and turned their work off. The host
  interrupts the running turn, calls `stopTask` for every live background task (a task stopped this way does not
  resume), hands over the stop line after everything delivered before it
  (`[player Alex · via /gm stop · 12:03:41 · stop s4] Turned off: … Background tasks stopped: …`) and says
  `host.stopped` when the turn that read it ended and everything handed over before it (the interrupt's
  `still_queued` included) was read too: then the mod lifts the fence. The stop is kept in the state file and
  `host.stopped` retried until the mod accepts it; after a host restart an unread stop is handed over again. When
  Claude Code does not answer the interrupt or `stopTask` within 5 s, the host ends the process (its tasks end with
  it) and the resumed session reads the stop line. A mind that never ran is confirmed at once.
- **Reports.** `host.report {mind, tasks, spend_usd, busy}` when a mind starts to work and when it rests, after every
  change of its live background tasks, and after a turn it works on from (`spend_usd`: what was spent since the last
  report, from the session's running cost total). One report waits at a time; one the mod could not take is sent
  again, with what is true by then.
- **Leftovers.** A host that was killed cannot end its minds' processes, and Claude Code finishes what it holds
  after its input closes. Before it resumes anything, a host ends every process still working in one of its minds'
  directories (`state_dir/minds/`, `leftovers.ts`), so a resumed session never acts beside the one it continues. Under
  the systemd unit the service's control group ends them with the host anyway. One `state_dir` belongs to one
  host: a second host started on it would end the first one's minds.
- **Restart.** After a restart (of the host, or of the server: the bridge was unreachable for a while) the host reads
  `host.minds` again; after a server's restart each session goes on, with a new connection to the bridge once it is idle
  (it starts again, once idle, only when the base instruction changed); the mod hands every unacked delivery back with `redelivered` and the effects already made for
  it, and the envelope says so. Each mind whose background tasks the restart ended is told which ones, as a host
  note, and resumes by its session id. A process that dies on its own is resumed the same way (after 1 s, doubling
  up to 5 min); the turn it had not answered goes again. After three failures in a row the mod hears
  `host.limit failed`.
- **Copies.** A copy is Claude Code's own fork of the session (`resume` with `forkSession`, not kept on disk): a second
  process with the same instruction, tools, rights and history, in a box of its own beside the mind's, told that the
  other work is not its own. It answers the line, acks it, and lives until what it started in the background has ended.
  The conversation is told which line a copy took (so that it follows a "stop" or a change, or passes it on to its
  subagents, which a copy cannot reach), then, in words that start no turn, what the copy said and did. Claude Code says whether it still had the line, so a line has one reader; a
  copy that fails gives the line back, with what it had already done for it. Copies hear of each other's lines. A stop, a crash or a stopped box ends the copies too. Each counts toward
  `max_live` (with no room the line waits for the conversation); no copy starts while a limit or the budget holds turns.
- **Room (`max_live`).** Each live process is about 200–250 MB. Past `max_live`, the least recently used mind with
  no turn running and no background task is parked (its process ends; its next delivery resumes the session). When
  every live mind is busy, a new one waits for the first to go idle and the mod hears `host.limit limit`, so the
  person sees their place in line.
- **Budget.** `budget_usd_per_hour` caps every mind of this host together over a sliding hour, kept in the state file
  (a restart does not reset it). Reached: no new turn starts, every background task is stopped, the mod hears
  `host.limit budget` (and once more for each mind whose delivery waits); held deliveries go in once the hour's
  spend falls below the cap. A mind's own lifetime budget (`mind open {budget_usd}`) is the mod's, from the reports.
- **The provider's limit.** A rate-limit refusal or overload holds new turns until the provider's reset time (else
  `model_limit_pause_s`, or until a turn is answered) and the mod hears `host.limit model_limit` with `until`, so the
  people waiting read how long. Claude Code tries again by itself for minutes: the mod hears at its first retry
  (`api_retry`). A refused account (sign-in, key, billing) is told at the first refusal too, as `host.limit failed` with
  what the owner checks. The budget's hold is told with its free time the same way.
- **What a mind may use.** Its shape follows its powers (`powers` in `open` and `set`, computed by the mod like
  every right) and this machine:

  | This machine | Mind holds | Gets |
  |---|---|---|
  | boxes work | `workspace` | Claude Code's full toolset (shell, files, search, subagents, skills, planning) in its box; with `web`, also WebFetch, WebSearch and the web from the shell |
  | boxes work | no `workspace` | in its box all the same: Almighty's tools, subagents, skills; with `web`, WebSearch |
  | no box can be built | anything | Almighty's tools, subagents, skills; with `web`, WebSearch (it runs at the model provider, so it reaches no host). Not WebFetch. The mod hears `host.limit workspace` once, with the reason and the fix, and each mind's instruction says why |
  | `isolation = "none"` (the owner's choice) | `engine` | the full toolset without a box: host access as this user, which is what `engine` already means |

  Always denied, each for its reason: `ScheduleWakeup`, with the cron tools and `/loop`
  (`CLAUDE_CODE_DISABLE_CRON`; a durable timer is a mod rule, these die with the process), `RemoteTrigger`, `PushNotification`, `Artifact`, `SendUserFile` (they act on
  a claude.ai account or a desktop the server does not own), the `schedule` skill for the same reason, `AskUserQuestion` (nobody answers it; people are reached
  with `say`), `ListAgents` (minds reach each other through the mod; `SendMessage` goes to a mind's own subagents only,
  and messages from the user's other Claude Code sessions are refused). A subagent runs in the mind's process or a
  worktree (`isolation: "remote"` is refused). The full toolset runs with `permissionMode: bypassPermissions`, the documented unattended pattern
  inside a boundary; the bridge's toolset with `dontAsk` and an allow list. No settings file, CLAUDE.md or user
  setting is read (`settingSources: []`), auto memory is off, no MCP server but
  the bridge is connected (`strictMcpConfig`), and the skills are the plugin's and Claude Code's own. What people and
  notes say reaches the model as written (`client_composed`): Claude Code reads no syntax of its own in it.
- **Speakers' powers.** A shared mind lends its box and web to everyone it serves (it cannot raise world rights: the
  bridge uses the mind's capped rights and the speaker's `for`). A person's line whose speaker lacks one of them says
  so (the mod's `lacks`), with who can allow them (the mod's `allow`): `[player Alex · via chat · 10:02:15 · delivery
  d7 · speaker lacks: workspace, web (Ann can allow it.)] text`, and the mind treats it as it treats `for`. A mind
  without a power is told the same in its instruction ("…gives you no `workspace`. Ann can allow it."), so a refusal
  names who can allow it, as the bridge's refusals do.
- **The plugin** (`plugin/almighty`, loaded by path; its own MCP server is skipped, the host connects the mind's):
  the skills, and the `worker` subagent (Opus at medium effort by default, background; a mind may pick another model
  and effort per task).
- **Long work** leaves the conversation, so that it stays free to answer: a line that comes while the model thinks or
  writes is read only when that ends. The host tells each mind to hand such work over before planning it, to a fork of
  itself (Claude Code's own background subagent with the whole conversation, on the mind's model and effort) or, for
  another model or effort, to the `worker`.
- **Models.** A mind the mod names no model for gets no `model` option: it runs on Claude Code's default model. A
  model the mod names (an alias such as `opus`, or a full id) reaches Claude Code as it is; when Claude Code refuses
  it (`model_not_found`), the mod hears `host.limit failed` once, with what to change, and the game master reads it
  on `system`. While a mind's model is overloaded or missing, the owner's stand-ins answer for it (`fallbackModel` in
  `[claude_code]`, by default Sonnet, then Opus, so that a mind on either has one); each switch is in `host.jsonl` (`model_fallback`). A
  new model, effort or token reaches the running session at once, background work included; a new brief, new powers or a
  cleared model restart it once it is idle. Every choice of model is the owner's, through Claude Code's own variables in
  the host's environment, which boxes get too (`ownerEnv` in `box.ts`), and its own settings below: the
  [table](../../../docs/reference/gm-host.md#models). Effort comes from the mod, else `effort` (default `low`: measured on conversations, and calibrated per model;
  heavy work goes to the background).
- **The owner's Claude Code settings.** `[claude_code]` in `host.toml` goes to every mind as Claude Code's settings, under
  its own key names (`claude-code.ts`), so a setting Claude Code adds needs nothing here. The keys the host keeps are
  listed there with their reasons, and one the owner sets is named at start. Claude Code drops all settings of a session
  when it cannot read one of them, and says nothing, so the host asks it about each key at start (no model runs), leaves
  out the one it cannot read, and says so. An update of Claude Code can make a key unreadable, so it never stops the host.

## The box

Each mind's whole Claude Code process runs in a box of its own: Anthropic's
[sandbox runtime](https://github.com/anthropic-experimental/sandbox-runtime) (bubblewrap on Linux: own mount, PID and
network namespace, same user, no root), started through the Agent SDK's `spawnClaudeCodeProcess` (`box.ts`,
`box-run.ts`). Every tool, subagent, hook, MCP client and shell command runs inside, as the Claude Code docs ask for
unattended runs.

- **Inside:** the mind's folder `state_dir/minds/<mind>.<id>/` holds `work` (its workspace and working directory), `home`,
  `claude` (its own `CLAUDE_CONFIG_DIR`: its transcripts are its own) and `tmp`: the only writable paths. A box reads
  only what it is given: of `/` only the program roots (`/usr`, `/bin`, `/sbin`, `/lib*`, `/etc`, `/nix`,
  `/gnu`; the kernel's `/proc`, `/dev`, `/sys`), read-only; every other top-level folder (`/srv`, `/opt`, `/mnt`, `/media`, `/var`, `/run`, `/home`,
  `/root`, other servers) is closed, and a folder a mind needs there goes in `[workspace] read_only`. The host user's home, `state_dir` (every other mind), the host's secrets wherever they live (the token
  file, the host config, systemd's credentials folder), the server the token file belongs to (the folder holding
  `config/almighty/token`), `[workspace] deny_read` and whatever lies under them are unreadable, except the host's
  packages, Node, the plugin and `~/.local/bin` (read-only). Name any other secret folder in `deny_read`.
- **Processes:** the memory watch follows the runner's whole process tree; a box has no process-count limit of its own
  (the kernel counts processes per user, and every box shares the host's), so the unit's `TasksMax` bounds them all.
- **The door:** a relay per mind on `127.0.0.1` (`relay.ts`; the port is the mind's identity). `/mcp` and `/rpc` go
  to the bridge with the mind's token added; the model API's own paths (`/v1/messages`, `count_tokens`, `/v1/models`)
  go there with the host's credential and the owner's `ANTHROPIC_CUSTOM_HEADERS` added; anything else, an absolute target or a call without the box's key is
  refused. With `web` and no
  `domains` list, model calls stream through, the provider's own tools included (they run there, as WebSearch does, and the
  egress audit does not see them); only the beta for the provider's MCP servers is taken off. Without `web`, or with a
  `domains` list, the relay takes each call in whole (64 MiB and two million values at most, 128 MiB for all unfinished calls of a box, a minute
  each; past that a 503 with `retry-after`; the answer still streams) and fits it to that (`fitCall`). The mind's own tools
  (`custom`) stay and, with `web`, the provider's web search, whether they are defined in `tools` or in a message; a tool of
  another type is left out with what names it, and `host.jsonl` says so once per type (`tool_left_out`). A web address
  for the provider to open passes when the box itself may reach its host (a redirect from there is the provider's to
  follow), else the call is refused, as one with the provider's files or MCP servers is. The box holds neither secret: `ALMIGHTY_TOKEN` and the owner's credential variable (`ANTHROPIC_API_KEY`,
  `ANTHROPIC_AUTH_TOKEN` or `CLAUDE_CODE_OAUTH_TOKEN`, whichever pays: Claude Code treats each its own way) hold the relay's random key inside,
  which the relay checks (so no other process on the machine can use the relay) and replaces. From the shell
  a mind calls the tools it knows, with the same names and arguments, through `$ALMIGHTY_URL/mcp` (`tools/call`; `/rpc`
  takes the bridge's raw methods, which are named differently), so a 5 MB build
  plan never passes through the model, and every call goes through the gate, the journal and undo as any other.
- **Network:** the box has no network of its own; everything leaves through the runtime's proxy. The relay is the
  only listed destination, and Claude Code's own telemetry, error reports and update checks are off
  (`CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC`). With `web`, any public host (or only `[workspace] domains`); loopback, link-local, cloud
  metadata, private ranges and this machine's own addresses never. Without `web`, nothing else, and WebFetch and
  WebSearch are denied (WebSearch runs at the provider: the tool list and the relay decide it).
- **Spend:** every model call from a box passes its relay, which reads the response's `usage`: a boxed mind's spend is
  what its relay counted (Claude Code's own calls and any script's), priced at the rates Claude Code's own results
  report per model (no price table in the host), web searches at their fee. It counts toward `budget_usd_per_hour`; while that is spent the relay
  answers model calls with 429.
- **Egress audit:** each destination a box asks for through the proxy (allowed or refused) is counted per mind and
  sent with `host.report {egress: [{host, allowed, denied}]}` every minute; the mod writes it to the audit. A closing
  mind's last counts go to the host's log. WebSearch runs at the provider and is not counted. Visible, not undone.
- **Resources:** the box runs at nice 19, so the server wins the CPU. Memory (`[workspace] mem_mb`, 1 GiB): over it,
  the largest work process (never Claude Code or the box itself) is ended and the mind told; files in the
  box's own memory folders (`/tmp`, `/dev/shm` and the closed ones; not a machine folder opened by `read_only`) over the cap stops the box. Disk (`disk_mb`,
  2 GiB, measured every minute): over it, the box stops, the mod hears `host.limit workspace` and the mind resumes with
  a note to free space first. Stopping it again frees nothing, so a folder still over the cap stops the box again only
  once it grew by a tenth of the cap (at least 1 MiB; Claude Code's transcript grows every turn) since it was stopped:
  no paid turn every minute on the same note. Back under the cap (or at the host's first check), the limit clears.
  Under the systemd unit, `MemoryMax` and `TasksMax` cap every box together.
- **Temp folders:** a box has its own: `TMPDIR` is the mind's `tmp`, and its `/tmp` is empty but for the folder with its
  own proxy sockets (`gm-box-…`, read-only, made in the host's temp folder for this box, or in `/tmp` when that one is
  under `/tmp/claude` or its path is too long for a socket, and removed with the box). The sandbox runtime's `/tmp/claude`
  is closed to every box, `read_only` or not.
- **Lifetime:** the workspace lives as long as the mind (park, resume and host restarts keep it) and is deleted when
  the mind closes. It is scratch space, not backed up: what must last goes into the world or the `file` tree.
  Claude Code's transcripts move to `transcripts/<mind>.<id>-<closed at>` in `state_dir` (no box reads it) and are deleted
  30 days after the mind closed (`cleanupPeriodDays` in `[claude_code]`).
- **Fail closed:** at start and in `--check` the host probes: Linux, not root, bubblewrap, socat, ripgrep, a user
  namespace made by bubblewrap, a canary box with the very boundary a mind's box gets (it must not read the token file, the config, the
  state file or `~/.claude/.credentials.json`, must not see the machine's `/tmp` unless `read_only` opens it, must have its own, must not reach another local port, must reach its relay and write its
  workspace), and a credential the relays can add (an API key, a gateway
  token or a `claude setup-token` token; a cloud provider or a bare `claude auth login` cannot be relayed). Any failure: no
  boxes (table above), with the failed step and its fix.

**Prerequisites** (bubblewrap, socat, ripgrep, user namespaces, with and without root): [Install the GM
host](https://github.com/zentixua/almighty/blob/main/docs/install/gm-host.md#boxes).

## Settings

Every key of `host.toml` (`host.example.toml` holds the common ones; an unknown key is named and not used), its environment
variable and default: [GM host settings](https://github.com/zentixua/almighty/blob/main/docs/reference/gm-host.md).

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

The minds sign in exactly as Claude Code does for the user the host runs as; the host never asks for a
login of its own. Which credential applies, and which boxed minds need: [Install the GM
host](https://github.com/zentixua/almighty/blob/main/docs/install/gm-host.md#credentials).

## Running as a service

`almighty-gm-host.service` is an example systemd unit; installing it: [Install the GM
host](https://github.com/zentixua/almighty/blob/main/docs/install/gm-host.md#run-it-as-a-service). On SIGTERM the
host ends every process at once; the mod redelivers what was not acked and the next start tells each mind which tasks
ended. Boxes create user, mount, PID and network namespaces, so the unit leaves namespaces and the mount system calls
allowed (no `RestrictNamespaces`, `PrivateUsers` or `SystemCallFilter`; `AF_NETLINK` for each box's loopback). It also leaves
out `ProtectKernelTunables`, `ProtectKernelLogs` and `ProtectHostname`: they cover parts of `/proc`, and then the kernel
lets no box mount its own (the unit says what still protects the machine). Its
`MemoryMax` and `TasksMax` cap every box.

## Updates

The host runs the Claude Code bundled in `@anthropic-ai/claude-agent-sdk` (SDK 0.3.N is Claude Code 2.1.N), and
`package.json` allows any `^0.3` release. `almighty-gm-host-update.timer` runs `almighty-gm-host-update.service` once a
day: `npm update --omit=dev @anthropic-ai/claude-agent-sdk` in the folder it was installed into, then a restart of the host only when
`package-lock.json` changed (every mind resumes its session; the mod redelivers what was not answered). The update
unit, not the host, writes the folder, so the host stays read-only. An SDK 0.4, which may change its API, comes with an
Almighty release. Installing it: [Install the GM
host](https://github.com/zentixua/almighty/blob/main/docs/install/gm-host.md#keep-claude-code-current). In this
repository Dependabot proposes the same bumps daily, and the SDK's patch bumps merge on green CI.

## State

`state_dir/host-state.json`, `state_dir/host.jsonl` and `state_dir/minds/<name>.<id>/`:
[Files](https://github.com/zentixua/almighty/blob/main/docs/reference/files.md#the-gm-host). Keep it on a local disk.

## Tests

`npm test` (no paid model, no server): a fake bridge speaks the host protocol over HTTP and a fake Claude Code answers
turns, so the tests cover delivery order and ack, the stop sequence and its confirmation, restart redelivery and
resume, a process that dies, parking at `max_live`, the hourly budget, the provider's limit, spend reports, the
options each mind is started with (each shape: box, bridge only, `isolation = "none"`), egress reports, workspace
removal, the relay's credential handling, each subagent's scope and its stop, the box spec's boundary and the control socket. Where the machine can build
one (Linux, not root, user namespaces, bubblewrap), `box.test.ts` also runs a real box: the canary holds and ending the
runner ends every process in it. `engine.test.ts` runs the real Claude Code of the Agent SDK against a stand-in for the
model on a local port (nothing is paid): what a mind is offered and what its messages become. CI runs them on every pull request.

CI also runs them on Windows and macOS, where the tests of what does not exist there are skipped (each says why): real boxes, the
box's POSIX paths, Unix sockets, `/proc`. `npm run pack && npm run test:packed` installs the packed file into an empty
folder outside the checkout and runs it there against the fake bridge: `--check` with every box check, then a line, a
restart and the same session resumed; then the first run in a real terminal (`node-pty`), the second run and the stop in
another server's folder. CI does this on Linux (Node's own npm and npm 12), Windows and macOS with the same file.
