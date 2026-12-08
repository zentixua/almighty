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

Node.js 22.12 or newer, Linux for boxes, and bubblewrap, socat and ripgrep (below: without root too). The Agent SDK
brings its own Claude Code and the sandbox runtime comes with the host's packages.

## How it works

- **The mod's protocol, nothing else.** The host is the mod's host agent (`[minds] host_agent`, `gm` by default) and
  speaks only the host methods on `/rpc` (contract C5): `host.minds` at start, then a long poll `host.poll {after,
  wait}` that yields `open`, `set`, `close`, `line`, `note` and `stop` items. The mod keeps the cursor; the host also
  keeps the last one in its state file, so a crash re-reads nothing it already handled.
- **One session per mind.** Each mind is one `query()` with streaming input, started on its first delivery (or
  resumed by its session id, which the host reports with `host.session` and the mod keeps). Its MCP server is the
  bridge's `/mcp` with the mind's own token from the mod, so every call it and its subagents make is the mind's,
  with the mind's rights. Each subagent's bridge calls act in a scope of its own (`subscopes.ts`, the SDK's hooks):
  at its start the host fixes `<mind's current scope>/<type>-<first 8 of its id>` (at the depth limit it shares the
  current one), stamps `scope` on each of its `mcp__almighty__*` calls (replacing one the model gave), and when the
  mind stops it (`TaskStop`) stops that scope as the mind, so its jobs, rules and bots end with it. A subagent's raw
  `curl` to `/rpc` is not stamped. Its system prompt is Claude Code's own with the mod's base instruction and the mind's brief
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
  turn that began after it was handed over). A turn that read one person's line alone sends its last text with the
  ack (`reply`): the mod says it to that person when the turn said and did nothing for them, so an answer written as
  text still reaches them (a turn that read several lines names no addressee and sends none; the mod then tells the
  person the mind did not answer). A delivery handed over twice (a redelivery while the mind still holds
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
- **What a mind may use.** Its shape follows its powers (`powers` in `open` and `set`, computed by the mod like
  every right) and this machine (FINAL §5):

  | This machine | Mind holds | Gets |
  |---|---|---|
  | boxes work | `workspace` | Claude Code's full toolset (shell, files, search, subagents, skills, planning) in its box; with `web`, also WebFetch, WebSearch and the web from the shell |
  | boxes work | no `workspace` | in its box all the same: Almighty's tools, subagents, skills; with `web`, WebSearch |
  | no box can be built | anything | Almighty's tools, subagents, skills; with `web`, WebSearch (it runs at the model provider, so it reaches no host). Not WebFetch. The mod hears `host.limit workspace` once, with the reason and the fix, and each mind's instruction says why |
  | `isolation = "none"` (the owner's choice) | `engine` | the full toolset without a box: host access as this user, which is what `engine` already means |

  Always denied, each for its reason: `CronCreate`, `CronDelete`, `CronList`, `ScheduleWakeup` (a durable timer is a
  mod rule; these die with the process), `RemoteTrigger`, `PushNotification`, `Artifact`, `SendUserFile` (they act on
  a claude.ai account or a desktop the server does not own), `AskUserQuestion` (nobody answers it; people are reached
  with `say`). The full toolset runs with `permissionMode: bypassPermissions`, the documented unattended pattern
  inside a boundary; the bridge's toolset with `dontAsk` and an allow list. No settings file, CLAUDE.md or user
  setting is read (`settingSources: []`), auto memory is off, and the skills are the plugin's and Claude Code's own.
- **Speakers' powers.** A shared mind lends its box and web to everyone it serves (it cannot raise world rights: the
  bridge uses the mind's capped rights and the speaker's `for`). A person's line whose speaker lacks one of them says
  so (the mod's `lacks`), with who can allow them (the mod's `allow`): `[player Alex · via chat · 10:02:15 · delivery
  d7 · speaker lacks: workspace, web (Ann can allow it.)] text`, and the mind treats it as it treats `for`. A mind
  without a power is told the same in its instruction ("…gives you no `workspace`. Ann can allow it."), so a refusal
  names who can allow it, as the bridge's refusals do.
- **The plugin** (`plugin/almighty`, loaded by path; its own MCP server is skipped, the host connects the mind's):
  the skills, and the `worker` subagent (Opus at medium effort by default, background; a mind may pick another model
  and effort per task) for long world work, so the conversation stays free to answer.
- **Models.** The mod names a mind's model by family (`opus`, `sonnet`, `haiku`); `[models]` maps them to ids
  (default Opus 5.5, Sonnet 5.5, Haiku 5.5). Effort comes from the mod, else `effort` (default `low`: measured on
  conversations; heavy work goes to the background).

## The box

Each mind's whole Claude Code process runs in a box of its own: Anthropic's
[sandbox runtime](https://github.com/anthropic-experimental/sandbox-runtime) (bubblewrap on Linux: own mount, PID and
network namespace, same user, no root), started through the Agent SDK's `spawnClaudeCodeProcess` (`box.ts`,
`box-run.ts`). Every tool, subagent, hook, MCP client and shell command runs inside, as the Claude Code docs ask for
unattended runs.

- **Inside:** the mind's folder `state_dir/minds/<mind>/` holds `work` (its workspace and working directory), `home`,
  `claude` (its own `CLAUDE_CONFIG_DIR`: its transcripts are its own) and `tmp`: the only writable paths. A box reads
  only what it is given: of `/` only the program roots (`/usr`, `/bin`, `/sbin`, `/lib*`, `/etc`, `/tmp`, `/nix`,
  `/gnu`; the kernel's `/proc`, `/dev`, `/sys`), read-only; every other top-level folder (`/srv`, `/opt`, `/mnt`, `/media`, `/var`, `/run`, `/home`,
  `/root`, other servers) is closed, and a folder a mind needs there goes in `[workspace] read_only`. The host user's home, `state_dir` (every other mind), the host's secrets wherever they live (the token
  file, the host config, systemd's credentials folder), the server the token file belongs to (the folder holding
  `config/almighty/token`), `[workspace] deny_read` and whatever lies under them are unreadable, except the host's
  packages, Node, the plugin and `~/.local/bin` (read-only). Name any other secret folder in `deny_read`.
- **Processes:** the memory watch follows the runner's whole process tree; a box has no process-count limit of its own
  (the kernel counts processes per user, and every box shares the host's), so the unit's `TasksMax` bounds them all.
- **The door:** a relay per mind on `127.0.0.1` (`relay.ts`; the port is the mind's identity). `/mcp` and `/rpc` go
  to the bridge with the mind's token added; the model API's own paths (`/v1/messages`, `count_tokens`, `/v1/models`)
  go there with the host's credential added; anything else, an absolute target or a call without the box's key is
  refused. The box holds neither secret: `ANTHROPIC_API_KEY` and `ALMIGHTY_TOKEN` inside are the relay's random key,
  which the relay checks (so no other process on the machine can use the relay) and replaces. From the shell
  a mind calls the bridge as itself: `curl -s "$ALMIGHTY_URL/rpc" -H "authorization: Bearer $ALMIGHTY_TOKEN" -d '{"method":"status","params":{}}'`, so a 5 MB build
  plan never passes through the model, and every call goes through the gate, the journal and undo as any other.
- **Network:** the box has no network of its own; everything leaves through the runtime's proxy. The relay is the
  only listed destination, and Claude Code's own telemetry, error reports and update checks are off
  (`CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC`). With `web`, any public host (or only `[workspace] domains`); loopback, link-local, cloud
  metadata, private ranges and this machine's own addresses never. Without `web`, nothing else, and WebFetch and
  WebSearch are denied (WebSearch runs at the provider, so only the tool list can stop it).
- **Spend:** every model call from a box passes its relay, which reads the response's `usage`: a boxed mind's spend is
  what its relay counted (Claude Code's own calls and any script's), priced at the rates Claude Code's own results
  report per model (no price table in the host). It counts toward `budget_usd_per_hour`; while that is spent the relay
  answers model calls with 429.
- **Egress audit:** each destination a box asks for through the proxy (allowed or refused) is counted per mind and
  sent with `host.report {egress: [{host, allowed, denied}]}` every minute; the mod writes it to the audit. A closing
  mind's last counts go to the host's log. WebSearch runs at the provider and is not counted. Visible, not undone.
- **Resources:** the box runs at nice 19, so the server wins the CPU. Memory (`[workspace] mem_mb`, 1 GiB): over it,
  the largest work process (never Claude Code or the box itself) is ended and the mind told; the box's own `/dev/shm`
  over the cap stops the box. Disk (`disk_mb`,
  2 GiB, measured every minute): over it, the box stops, the mod hears `host.limit workspace` and the mind resumes with
  a note to free space first. Stopping it again frees nothing, so a folder still over the cap stops the box again only
  once it grew by a tenth of the cap (at least 1 MiB; Claude Code's transcript grows every turn) since it was stopped:
  no paid turn every minute on the same note. Back under the cap (or at the host's first check), the limit clears.
  Under the systemd unit, `MemoryMax` and `TasksMax` cap every box together.
- **The runtime's sockets:** the sandbox runtime keeps its proxy sockets in the runner's temp folder; one under a
  denied path (a `TMPDIR` in the host user's home) is replaced by `/tmp`, so the box always reaches its proxy.
- **Lifetime:** the workspace lives as long as the mind (park, resume and host restarts keep it) and is deleted when
  the mind closes. It is scratch space, not backed up: what must last goes into the world or the `file` tree.
- **Fail closed:** at start and in `--check` the host probes: Linux, not root, `unshare -Ur true`, bubblewrap, socat,
  ripgrep, a canary box with the very boundary a mind's box gets (it must not read the token file, the config, the
  state file or `~/.claude/.credentials.json`, must not reach another local port, must reach its relay and write its
  workspace), and a credential the relays can add (an API key, a gateway
  token or a `claude setup-token` token; a cloud provider or a bare `claude login` cannot be relayed). Any failure: no
  boxes (table above), with the failed step and its fix.

**Prerequisites without root.** Debian and Ubuntu: `apt-get download bubblewrap socat ripgrep`, then
`dpkg -x <file>.deb ~/.local/pkg` for each and link `~/.local/pkg/usr/bin/{bwrap,socat,rg}` into `~/.local/bin`
(bubblewrap must not be setuid; the host finds `~/.local/bin` itself). Unprivileged user namespaces are the kernel's
and the admin's: on Ubuntu 23.10 and later `sysctl kernel.apparmor_restrict_unprivileged_userns=0`, and where the
`bwrap-userns-restrict` AppArmor profile is loaded, unloading it (`apparmor_parser -R
/etc/apparmor.d/bwrap-userns-restrict`): it strips the capabilities the runtime's seccomp helper needs inside the box
([Claude Code docs](https://code.claude.com/docs/en/sandboxing)); elsewhere `kernel.unprivileged_userns_clone=1`. Where
that cannot be had, run the host on another machine (a VPS or a home PC) and point it at the bridge over TLS.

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
| `compact_at_tokens` | | 120000 | Compact a mind (Claude Code's `/compact`) after the turn that took its context past this (0: only Claude Code's own) |
| `stub_claude` | | 0 (Claude Code) | Test runs only: every mind on the stub (below), answering after this many ms |
| `isolation` | | `box` | `box`: a box per mind where one can be built; `none`: no boxes, the full toolset for `engine` holders |
| `[workspace] mem_mb`, `disk_mb` | | 1024, 2048 | One box's memory and folder caps, MiB (0: none) |
| `[workspace] domains` | | `[]` (any public host) | With `web`: the hosts a box may reach |
| `[workspace] deny_read`, `read_only` | | `[]` | More paths no box may read; folders outside the program roots (or under a denied path) it may read |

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
(`CLAUDE_CODE_OAUTH_TOKEN` from `claude setup-token`), then that user's `claude login`. `--check` and the first log
line say which one applies (never the secret). Boxed minds need one the relays can add, from the host's environment:
`ANTHROPIC_API_KEY`, `ANTHROPIC_AUTH_TOKEN` or `CLAUDE_CODE_OAUTH_TOKEN` (no box ever holds it). Check Anthropic's terms for what a subscription may serve: API credits
are the safe choice for a server whose players are not the owner's friends.

## Running as a service

`almighty-gm-host.service` is an example systemd unit, hardened like the server's own: a user of its own, the system
read-only, the server's files out of reach (the token comes in as a credential), memory and tasks bounded, first for
the out-of-memory killer, cores apart from the server. Model credentials go in its `EnvironmentFile` (mode 600). With
`DynamicUser` there is no `claude login`: use an API key or `claude setup-token`. On SIGTERM the host ends every
process at once; the mod redelivers what was not acked and the next start tells each mind which tasks ended. Boxes
create user, mount, PID and network namespaces, so the unit leaves namespaces and the mount system calls allowed
(no `RestrictNamespaces`, `PrivateUsers` or `SystemCallFilter`; `AF_NETLINK` for each box's loopback); its `MemoryMax` and `TasksMax` cap every box.

## State

`state_dir/host-state.json` (the last cursor, each mind's session id and live tasks, cost totals, the hour's spend),
`state_dir/host.jsonl` (one line per event: deliveries, results, stops, limits, errors) and `state_dir/minds/<name>/`
(each mind's box folders: workspace, home, Claude Code's config and transcripts, temp; removed when the mind closes).
Keep it on a local disk.

## Tests

`npm test` (no model, no server): a fake bridge speaks the host protocol over HTTP and a fake Claude Code answers
turns, so the tests cover delivery order and ack, the stop sequence and its confirmation, restart redelivery and
resume, a process that dies, parking at `max_live`, the hourly budget, the provider's limit, spend reports, the
options each mind is started with (each shape: box, bridge only, `isolation = "none"`), egress reports, workspace
removal, the relay's credential handling, each subagent's scope and its stop, the box spec's boundary and the control socket. Where the machine can build
one (Linux, not root, user namespaces, bubblewrap), `box.test.ts` also runs a real box: the canary holds and ending the
runner ends every process in it. CI runs them on every pull request.
