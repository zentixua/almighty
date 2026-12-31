# Plugin, GM host and live measurement

What ships beside the mod for agents and owners: the plugin and the GM host; and for us, the live measurement.

Plugin `plugin/almighty/` (README; marketplaces `.claude-plugin/marketplace.json`, `.agents/plugins/marketplace.json`):
GM skills in Claude and Agent Plugins formats, generated from the jar's notes `data/almighty/almighty/notes/`
(`scripts/export_skills.py`, CI `--check`); edit the notes, not `skills/`. Alongside it, `mcp/gm/host/` (README; its protocol: [minds](minds.md#the-host-protocol)): the GM host, TypeScript on the official
Agent SDK (`@anthropic-ai/claude-agent-sdk`, pinned with a lock file). One stock Claude Code session (`query()` with
streaming input) per mind the mod opens; the mod owns routing, rights, scopes, files, the fence and every inbox, the
host only keeps processes. It is the mod's host agent on `/rpc` (`host.minds`, then a long poll `host.poll {after,
wait}` with `open|set|close|line|note|stop` items; the mod numbers the items, the host keeps the last number in its state
file). Each mind connects the bridge's `/mcp` with its own token from the mod; its system prompt is the `claude_code`
preset with the base instruction (`file` `notes/almighty/base.md`, front matter stripped), the mind's brief and a
line on its own tools appended (not recorded, so a new brief or base applies at the next start); `settingSources: []`,
auto memory off. **Boxes (issue #618):** each mind's whole Claude Code runs in a box of its own
(`box.ts`, `box-run.ts`, `box-spec.ts`): Anthropic's sandbox runtime (bubblewrap: own mount, PID and network
namespace, same uid, no root) as a library in one runner process per mind, started through the SDK's
`spawnClaudeCodeProcess` in its own process group (ending the mind ends the box). Writable: `minds/<m>.<id>/{work,home,
claude,tmp}` (`work` is the cwd, `claude` its `CLAUDE_CONFIG_DIR`); unreadable (`boxDenyRead`, the same list the
probe's canary checks): `/` itself (`CLOSED_ROOT`: a box reads only what it is given, VISION Limits; game 07.12b:
workers listed other servers' uploads under `/srv`. The runtime expands a `/` deny into the root's children at each box
start, skipping `/proc`, `/dev`, `/sys` and every child an allowed path covers by where it lands, so merged-usr links
stay; a closed folder is an empty tmpfs inside. The canary looks for one entry of a closed folder and refuses boxes if
it sees it), the host user's home, `state_dir`, the token file, the host config, systemd's credentials
folder, `~/.claude/.credentials.json`, the server folder the token file belongs to (`…/config/almighty/token`; with
the token from elsewhere `--check` asks for it in `deny_read`) and `[workspace] deny_read`; read-only beneath them:
the program roots (`PROGRAM_ROOTS`: `/usr`, `/bin`, `/sbin`, `/lib*`, `/etc`, and the `/nix` and `/gnu`
package stores, those that exist), the host's `node_modules`, Node's folder, the plugin, `~/.local/bin`,
`~/.local/lib`, `~/.local/share/uv` and `[workspace] read_only` (a folder a mind needs elsewhere, e.g. `/opt/tools`,
goes there). The machine's temp folder is closed: `TMPDIR` is the mind's `tmp`, and `/tmp` holds only the box's own
socket folder (`socketDir`, one per box, placed by `hostTmp`; the sandbox runtime's default `/tmp/claude` is closed as
a credential path). No resolver folder is re-opened: a box has its own network namespace and every name is resolved by the
runtime's proxy outside it. The only listed destination is the mind's relay (`relay.ts`, `127.0.0.1:<port>` per mind):
origin-form targets only, each path with its own methods (`/mcp`, `/rpc` to the bridge with the mind's token;
`/v1/messages`, `count_tokens`, `/v1/models` to the model API with the host's credential), where web is limited (no `web`, or a `domains` list) a model call
is fitted to it (`fitCall`: tools of unknown types left out, addresses under the list), else it streams through, no body on bodyless
methods, no upstream connection reuse, and a per-relay random key the box sends in place of every credential (no
other local process can use the relay), under the name of the owner's own (`ModelAuth.mode`), so that Claude Code knows a subscription
from a key: its cache time, its limits with their reset. The relay meters every model response's `usage` (JSON or SSE, a cut stream
too) at the rates Claude Code's own results report per model (`meter.ts`, no price table): an estimate per call, because Claude Code
says its cost only with a turn's result and never sees a script's calls. That is a boxed mind's
spend, and model calls get 429 while `budget_usd_per_hour` is spent. With `web` the runtime's ask callback allows any
public host or `[workspace] domains` (`*.x` covers `x`; `api.anthropic.com`, WebFetch's preflight, stays allowed in
a narrowed list); IP literals and `localhost` never (the runtime refuses names that resolve to local, private or
metadata addresses); every destination asked for through the proxy is counted and sent as `host.report {egress}`
each minute (WebSearch runs at the provider and is not seen). Inside, `NO_PROXY` is emptied (the box's loopback is its own). Shapes (`mind.ts`
`shapeOf`, from `powers` in `open`/`set`): box + `workspace` = the `claude_code` tools preset with
`bypassPermissions`; box without `workspace`, or no box at all = `Agent`, `TaskStop`, `SendMessage`, `Skill` (+
`WebSearch` with `web`) under `dontAsk`; `isolation = "none"` = the preset unboxed for `engine` holders only. Always
denied: `ScheduleWakeup` (cron tools and `/loop`: `CLAUDE_CODE_DISABLE_CRON`), `RemoteTrigger`, `PushNotification`, `Artifact`, `SendUserFile`,
`AskUserQuestion`, `ListAgents`, `Skill(schedule)`, `Agent` with `isolation: "remote"` (`Subscopes.here`); `SendMessage` reaches a mind's own subagents only (`Subscopes.address`), other sessions'
messages are refused (`crossSessionInbound`), and the bridge is the only MCP server (`strictMcpConfig`); without `web` also `WebFetch`, `WebSearch`. The probe (start and `--check`): Linux, not root,
bwrap, socat, rg, a user namespace made by bwrap, a canary box (no secret file readable, not the machine's `/tmp`, its own `TMPDIR`, no other loopback port, the relay
reachable, the workspace writable), a credential the relay can add; failure = no boxes for anyone and `host.limit
workspace` with the fix (told again after every bridge gap). Memory over `[workspace] mem_mb` (the runner's whole
process tree; machinery told by `/proc/<pid>/exe`): the largest work process ends; files in the box's own tmpfs mounts over it (`boxMemoryFiles`, from `mountinfo`), or
its folder over `disk_mb` (allocated blocks): the box stops, a note to the mind (disk also `host.limit workspace`,
cleared once back under the cap; a folder still over it stops the box again only after growing by a tenth of the cap).
No per-box process limit (the kernel counts per user; the unit's `TasksMax` bounds all boxes). The workspace is
removed once the box's last process has ended after the mind closes; Claude Code's transcripts move to
`transcripts/<mind>.<id>-<closed at>` in `state_dir` first and go after 30 days (the owner's `cleanupPeriodDays`). A line's `lacks`
shows as `speaker lacks: …` in the envelope, with the mod's `allow` (who can give them) after it; a mind's own `allow`
goes into its instruction where it lacks a power. The plugin is loaded by path without its own MCP server
(`skipMcpDiscovery`), its skills and Claude Code's own, and its
`worker` subagent (Opus at medium effort by default, background; the mind may pass `model` and `effort` per task).
**A person's line never waits for the conversation** (`Mind.passOn`, `aside.ts`). Claude Code reads a line at the next
step of a running turn, so whatever a step is (a long answer, a bridge call, a shell command, several in a row, a
compaction, its own or ours), the line waits for its end. One rule for all of them: a line still unread after
`timing.unreadMs` (3 s; at once while the session says it is compacting) is taken back out of the queue
(`cancelAsyncMessage`, whose answer says whether Claude Code still had it: one reader) and answered by a copy of the
conversation, a fork of the session (`resume`, `forkSession`, `persistSession: false`) in a process and a box of its own.
Its system prompt, tools and history are the same, so the model reads them from its cache. Nothing running is touched.
The conversation gets the line in a note when a copy takes it, so that a "stop" or a change still reaches the work it is
about, its subagents' too, which a copy cannot write to (read at the next step; a turn of its own only when the running one
had no further step); and then what the copy said and did as `context` (`shouldQuery: false`: read with whatever comes next,
it starts no turn). The copy ends once its line is answered and its background tasks are over; the line of one that
fails, or that a stop, a crash or a stopped box ended, goes back to the conversation, after what the copy had already done
for it. Copies hear of each other: a new one is told of what the conversation has not read yet of others, and those at work
get the note of each line taken after theirs. Background work that ends with a process of the mind (a copy that dies, a box stopped at
its cap, the hourly budget) is told to the conversation, which tells the people. Why a copy and not something
lighter, all tried on Claude Code 2.1.358 (`engine.test.ts` holds the copy's side):

| Way | What it does |
|---|---|
| `priority: now` | cuts the turn: the answer being written is lost, and so is the result of a running bridge call |
| `backgroundTasks()` | moves shell commands (from about 3 s) and subagents only, not bridge calls or what the model writes |
| `CLAUDE_CODE_MCP_AUTO_BACKGROUND_MS`, `CLAUDE_CODE_AUTO_BACKGROUND_TIMEOUT_MS` | move every call at a time limit, cleanly, but whether or not anybody waits (an extra request for 5 to 9 % of all), one after another, and not what the model writes, which is most of the long waits left |
| a side question | sees the conversation, but has no tools and no `say` |

Replayed over the lines of two games (29.12.2026: 236 lines; 30.12: 96): the longest wait to be read 113 s and 41 s -> 4 s,
the 95th percentile 55 s and 14 s -> 4 s, for 2 to 4 % more requests (one a copy; at most twice that, when the note finds no running turn to be read in). In a box a copy asks the model about 0.5 s after it
took the line and holds about 280 MB while it lives.

**Long work still leaves the conversation** (`HAND_OVER` in `mind.ts`): the mind is told to hand it to a `fork` before it
plans it, a subagent with the whole conversation, so starting one is a sentence. A copy costs a process and knows only the
finished steps, so it is for what the mind did not foresee. The `almighty` MCP server is `alwaysLoad` (deferred, its tools were
looked up again after every compaction). A person's line is human input (`origin: human`); a note
(rule, mind, timer, server, host) a declared scheduled run (`origin: task-notification / scheduled-trigger`,
`CLAUDE_CODE_HOST_SCHEDULED_RUN=1`). Both are `client_composed`: Claude Code reads no syntax of its own in their text (the host's `/compact` is not, being
that syntax). Both go in with `priority: next`: Claude Code hands them to the model at the next
tool boundary of the running turn. Both in the base's envelope (`[player Alex · via chat ·
10:02:15 · delivery d7] text`). One person's adjacent lines in one poll (the mod's quiet window) go as one message, their envelopes one per line (`gathered` in `host.ts`), acked together (`also`). A person's `in:` part is sent when it changes since that
person's last line in this session (`speaker lacks`, a warning, on every line that has it) (`envelope.onlyChanges`; a change to nothing reads `nothing now`; said again after a
new process or a compaction, and on a redelivery). `host.ack` with the turn that read the message, with the turn's last text as `reply` when the turn
read one person's line alone and succeeded (the mod says it to the person when the turn did nothing for them). What a turn read
is Claude Code's own word (`command_lifecycle` per message: `started`, then `completed` or `cancelled`; announced in the SDK's
changelog, not in its types: `engine.test.ts` fails when it goes); the turn ends when its result is here and nothing it read is
open (`Mind.endTurn`). A failed start acks
nothing and the delivery goes in again; a turn that failed at the provider acks nothing, keeps what it read
outstanding (the session holds it) and after a backoff a short host `retry` note starts the next turn, which takes it
(`Pending.resumedBy`). Whether a mind works is `session_state_changed` and its live tasks; its rest is told once it has lasted half a
second (`timing.restMs`), since Claude Code wakes a turn on a finished task a few milliseconds later. After a host restart every mind's is told;
`host.session` when a session id is first known; `host.report {tasks, spend_usd, busy}` on `background_tasks_changed`,
when a mind starts to work and when it rests, and with a result after which it works on (one waits at a time and says it all; spend as differences of the session's running `total_cost_usd`); stop = `interrupt()` + `stopTask` for
every live task (5 s each, else the process is ended) + the stop line (human) after earlier deliveries +
`host.stopped` once that turn ended and everything handed over before it was read; pending stops live in the state
file and `host.stopped` is retried until accepted.
Restart: `host.minds` again (the mod redelivers unacked deliveries with their effects), resume by session id, a host
note naming the background tasks the restart ended; a dead process is resumed with backoff (`host.limit failed` after
three); a session Claude Code cannot resume starts fresh. `max_live` parks the least recently used idle mind (no turn,
no task), else the new one waits (`host.limit limit`); `budget_usd_per_hour` over a sliding hour kept in the state
file holds new turns and stops background tasks (`host.limit budget`); a provider rate limit or overload holds new turns from
Claude Code's first retry (`api_retry`) until the reset it names, else `model_limit_pause_s` or the next answered turn
(`host.limit model_limit`); a refused account is `host.limit failed` at once. The owner's stand-ins answer for an overloaded or missing model
(`fallbackModel` in `[claude_code]`, the owner's Claude Code settings: `claude-code.ts`). A new model, effort or token goes into the running session (`Mind.apply`), and after a bridge gap it gets a
new connection once it is idle (`Mind.reconnect`: Claude Code's calls reach a restarted server by themselves, but it
reads the list of tools only when it connects); only a new brief, base or powers, or a cleared model, restart it. Auth is Claude Code's own (API key, `setup-token`, `claude auth login`); boxes need a
credential in the host's environment for the relays to add (`ANTHROPIC_API_KEY`, `ANTHROPIC_AUTH_TOKEN`,
`CLAUDE_CODE_OAUTH_TOKEN` from `setup-token`): a bare `claude auth login` or a cloud provider cannot be relayed, and boxes
are then off. An optional local
control socket (`control_socket`, a Unix socket of mode 600; `src/control.ts`) takes `{"compact": "<mind>"}` and hands
that session Claude Code's `/compact` (a channel message, never a person's words); the live measurement's context
check forces compaction with it, since compaction is the session's own and the mod has no lever for it. `host.jsonl`
records `compact_request` and each `compact_boundary`. The same `/compact` goes by itself after a turn whose last
main-thread model request read more than `compact_at_tokens` (120 000; `compact_auto`; subagents' requests do not count),
once until a compaction, again only after another quarter of growth. It is the host's own, not Claude Code's smaller
`autoCompactWindow`, because that one runs inside a turn, whose people wait for all of it, while this one runs
between turns. Each request re-reads the whole context, so an
evening-long companion grew slower and dearer per line (06.12 B6; host test "a mind past compact_at_tokens…"). Stub minds (`stub_claude` > 0, test runs only): every mind
is the host's stub (`src/stub.ts`; the tests' fake Claude Code is the same class) instead of Claude Code; each turn
waits the set milliseconds, says one line to each person it read through the mind's own `/mcp` (`say`, text
`stub {"read": [...], "redelivered": [...]}` from the envelope heads, `envelope.readHead`), then ends in the same tick
as its last check, so no line is echoed as read without an answer; nothing is spent. Tests: `npm test` in
`mcp/gm/host/` (fake bridge over HTTP, the stub as fake Claude Code; `engine.test.ts` runs the real one against a local
stand-in for the model; no paid model, no server; `npm run pack && npm run
test:packed` runs the npm package an owner gets, installed into an empty folder).
`tools/live/` (README): the live measurement of CRITERIA §2b (checks 1-5 and the check-6 modes) against the product:
a NeoForge 1.21.1 trial server from the build's jar run outside Gradle (`server.py prepare|start|stop`: offline mode,
every scripted player an owner, the measurer's agent `driver`, the raid's zones), mineflayer players (`bots.js`:
button clicks as `/almighty act <id>`, a name spawned twice keeps one client), the real host (`mcp/gm/host`, started
as `node dist/src/main.js` in its own process group: a SIGKILL of the group ends it with its
minds, as the systemd unit's control group would) and the drivers (`drive.py` smoke and checks 2-5, `replay.py` check 1,
`raid.py` and `modes.py` check 6). Each run starts by closing every live mind and purging GM-written files (another
run's lines would be redelivered and its notes would reach new sessions). Scores read only what the run recorded
(`records.py`): the GM's replies are the mod's `to/<p>` events from a mind (the tap of `events` as `driver`, who holds
`observe.lines`), effects the audit's calls by minds plus the measurer's observer rules, answered lines the host's
results naming the delivery (`result.read`), background work the host's task sets, tool calls and reads Claude Code's
transcripts. `score.py` and `modes_score.py` turn them into the checks' numbers and the judge's facts. Tests:
`python3 -m unittest discover -s tools/live/tests` (the scores on made-up runs; CI).
`tools/hostcheck/` (read-only checks on the machine the GM host runs on; no sudo, no restart, PASS/FAIL lines, exit 1 on
a FAIL; each writes only a temp folder it removes): `disk-cap.sh` kills a writer shaped like a mind's Bash task and
compares what stays with the sweep's sum (`box.ts diskBytes`; a file deleted while its writer runs costs disk the sweep
cannot see), then reads the minds' folders against `disk_mb`; `box-closed.sh` starts one box for a throwaway mind with the
host's own code and config (or a build of `--from-git REF` in the temp folder) and checks from inside that `/srv`, the
homes, the Crafty folders and the other minds show nothing and that Claude Code still runs there.
The release load gate (VISION's scale axis; CI job "Нагрузочный тест" on a release) is the same rig without a model:
`drive.py gate` runs the host with stub minds and N players `lt_NN` (each line within a second of the start, then
after the answer plus 3-8 s; optionally the host SIGKILLed and restarted mid-run), and `gate.py` scores it: first
answer p50/p90/p95 (a player's k-th line is the k-th line delivery to its companion in `host.jsonl`, answered only by
a stub `to/<p>` line naming that delivery), late and lost lines, deliveries answered twice in one host life (answered
again after a restart is counted apart), replies not from the stub, MSPT and the lowest TPS. It fails a run on a lost,
unsent or missing line, a double answer, a foreign reply, a host not on the stub, a mind failure the host told, a
kicked bot, a killed host not started again, TPS below 18, or against the last release's gate file (`loadtest.json` on its release) a first
answer p90 past 1.5 times plus 1 s or TPS lower by more than 1.

`tools/perf/` (README) measures what the mod costs a server: one command plays fixed scenes on a real NeoForge 1.21.1
server from a built jar (`tools/live`'s server, players and load gate; no model) and gives time and allocations per tick by
package and the time of calls. A change made for speed shows its scene before and after in the PR.
