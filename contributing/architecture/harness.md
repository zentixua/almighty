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
denied: `ScheduleWakeup` (cron tools and `/loop`: `CLAUDE_CODE_DISABLE_CRON`; such a timer fires after `/gm stop` too), `RemoteTrigger`, `PushNotification`, `Artifact`, `SendUserFile`,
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
**A person's line goes into Claude Code's own queue** and is read when Claude Code reads it: at the next step of the running
turn. Whatever a step is (a long answer, a bridge call, a shell command, several calls in a row, a
compaction), the line waits for its end; it cuts nothing, is not lost and is read once (`engine.test.ts`, with the real Claude
Code). Background work that ends with the process because the host ended it (a box stopped at its cap) is told to the
conversation, which tells the people.

**Long work leaves the conversation** by the mod's base instruction (`gm/base.md`): people wait, their lines are read only
between steps, so what is more than one or two quick calls goes at once to a helper, of the kind the mind chooses, as in any
Claude Code.

**A helper may speak.** In Claude Code a subagent cannot speak to the person: its report goes to whoever started it, who tells. Here
`say` is the way to people and to other minds, and a helper has it too, in its own scope (`Subscopes.stamp`), so two may answer one
line. Nothing decides who speaks; they settle it, knowing how it is. That minds and helpers are one game master to a person, and
that what was told is in `to/<name>`, stands in the description of `say`: the one text every speaker has, since of the subagents only a
fork has the mind's instruction (any other starts with its own definition, the mind's prompt and the tools). Neither the mind nor
a helper is handed what the other said meanwhile: it is in `to/<name>`, which both read with the mind's token (`ApiStreams.reader`).
The report wakes the mind or is read at its next step (`engine.test.ts`). **What a mind has not read when its process ends is told to it
once.** Claude Code keeps a finished task's word in the process's memory, so the host keeps its name (`MindState.unread`; never
its report, which holds others' words, a quoted envelope too) until a
turn that began after it ends well, or the mind rests; one that works again or that was stopped is not kept. When the process ends,
however it ends, these and the live tasks go over to `MindState.lost` (`carry`), which the word to go on or the stop line names; a
helper tells its result again when written to. A line a turn was on goes in again under a new uuid (Claude Code passes over one its
transcript has), and its envelope says so.

The `almighty` MCP server is `alwaysLoad` (deferred, its tools were
looked up again after every compaction). A person's line is human input (`origin: human`); a note
(rule, mind, timer, server, host) a declared scheduled run (`origin: task-notification / scheduled-trigger`,
`CLAUDE_CODE_HOST_SCHEDULED_RUN=1`). Both are `client_composed`: Claude Code reads no syntax of its own in their text.
Both go in with `priority: next`: Claude Code hands them to the model at the next
tool boundary of the running turn. Both in the base's envelope (`[player Alex · via chat ·
10:02:15 · delivery d7] text`), each line with its person's `in:` and `speaker lacks`. One person's adjacent lines in
one poll (the mod's quiet window) go as one message, their envelopes one per line (`gathered` in `host.ts`), acked
together (`also`): Claude Code itself would answer each in a turn of its own.
`host.ack` with the turn that read the message, with the turn's last text as `reply` when the turn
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

**The word to go on** (`Mind.due`, one note at most) sends a mind on with its own work: after a refused turn that had read
nothing (a background task's end woke it), and when its process ended under its work. It is the host's lowest word: handed over
alone, when no turn runs, nothing else is left to read and no stop is unconfirmed (`pump`). So people go first, and a stop meets
it either still here, where reading the stop drops it, or in its own turn, which the interrupt ends; in the moment between
(`recall`) the host takes it back, or ends the process when Claude Code already has it. What the hourly budget stopped gets no
such word. While it waits the report names it as a task (`waits-to-go-on`) without `busy`: the mod keeps the work for whom it was,
and a limit it was told of still holds, since nothing runs.
That an earlier usage limit is over for the mind's own model is said in its instruction (`LIMITS`, `mind.ts`), not in this
note: what the mind answers before the note needs it too. A helper on another model may still be limited.

Restart: `host.minds` again (the mod redelivers unacked deliveries with their effects), resume by session id, and after the
first poll (`goOn`) that word to each mind with work under way (`MindState.working`: busy, or the word was due; or tasks). It
says (`endedNote`) since when the process was gone, which tasks ended with it, that what runs on the server itself went on, and
that what a command of the mind's own drove (bots led by a script in its shell) stopped with it. What is left of each task
Claude Code says itself on resuming (a helper's transcript is kept and it goes on when written to; a command's output file), so
the note must not call them gone (`engine.test.ts`). A dead process is resumed with backoff (`host.limit failed` after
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
are then off. A long
conversation is compacted by Claude Code itself at `[claude_code] autoCompactWindow` (200 000, so at about 167 000), before
the next request, in the middle of a turn too; the host only logs it (`compact_boundary` in `host.jsonl`).
The live measurement's context check brings one about by restarting the host with
`CLAUDE_AUTOCOMPACT_PCT_OVERRIDE`. Stub minds (`stub_claude` > 0, test runs only): every mind
is the host's stub (`src/stub.ts`; the tests' fake Claude Code is the same class) instead of Claude Code; each turn
waits the set milliseconds, says one line to each person it read through the mind's own `/mcp` (`say`, text
`stub {"read": [...], "redelivered": [...]}` from the envelope heads, `envelope.readHead`), then ends in the same tick
as its last check, so no line is echoed as read without an answer; nothing is spent. Tests: `npm test` in
`mcp/gm/host/` (fake bridge over HTTP, the stub as fake Claude Code; `engine.test.ts` runs the real one against a local
stand-in for the model; no paid model, no server; `npm run pack && npm run
test:packed` runs the npm package of the systemd way, installed into an empty folder; `npm run archives && npm run test:installed` runs the install
command from the release's files without Node.js in its path).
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

## The installed host and the mod that starts it

One command installs the host (`mcp/gm/host/install/`), the mod starts it. This is all the two know of each other.

**Where.** The mod looks for `host.json` in `<server>/almighty-host/`, then in `~/.almighty-host/` of the user the server or the
game runs as; the first found is used. In single player `<server>` is the game's folder. No `host.json`: no host is installed.

```text
almighty-host/               (on a player's PC ~/.almighty-host/)
  host.json                  {"run": ["host-<v>/node/bin/node", "host-<v>/app/dist/src/launch.js"]}: all the mod reads
  host-<v>/node, app         one version: its own Node.js, the host with its packages and Claude Code; replaced as a whole
  host.toml, host.env        the owner's settings, the model's credential and any variable of Claude Code's; updates never touch them
  claude/                    Claude Code's own sign-in, in a server's folder (on a PC it is the user's ~/.claude)
  state/<server>/            the host's state for one server (`server`: the one whose folder this is)
```

**Starting.** When the bridge listens, the mod runs `run`, each entry relative to the folder of `host.json`, with that folder as the
working directory and in the environment `ALMIGHTY_URL` (the bridge as it really listens, port included), `ALMIGHTY_TOKEN_FILE`
and `ALMIGHTY_SERVER` (the server's folder), all absolute. It first makes `run[0]` executable if it is not: a panel's file manager may
have dropped that. It starts none while a host is connected, and gives one that runs as a service 5 seconds to
connect (a waiting host asks every 2). The mod never downloads, updates or signs in, and passes no secret on. Variables of Claude Code's that the server itself
was started with are not the host's: it drops them and takes those in `host.env`.

**Output.** What the host writes (stdout and stderr, whole lines of plain text, few) is for the server's console and log.

**Ending.** The mod holds the host's stdin open and writes nothing. Closing it means: end. The system closes it too, however the
server ends. The host ends its minds and exits within 10 seconds; after that the mod ends it and its descendants.

**Ending by itself.** Whatever the exit code, the mod ends what the host left (the descendants it saw) and starts it again: after
1 second, doubled each time up to 5 minutes, from 1 again once a host has lived a minute. It reads `host.json` anew each
time. A missing sign-in is such an end, with a line that says what to do.

**Versions.** The launcher (`launch.ts`) asks the mod its version: `initialize` on `/mcp` with the host's token, `serverInfo.version`
up to the `+`. When it is not its own, the launcher fetches that version beside itself and hands over to it; when it cannot, it runs on
as it is and says so. The mod has no part in this.

**What the installer asked** is for the mod to apply, once: `config/almighty/install.json`, written only where there is no
`config/almighty/policy.toml` yet:

```json
{"players": "friends", "owner": "069a79f4-44e9-4726-a5be-fca90e38aaf5"}
```

`players` is `friends` or `anyone`; `owner` (a UUID) is left out when it is not known. At its first start, when it writes `policy.toml`,
the mod takes them in and removes the file; with a `policy.toml` there it only removes it. What follows from them is the mod's to
decide, since it alone knows the login mods: with `online-mode=false` and none of them, no owner is written, and `friends`
becomes `identity = "offline"`.
