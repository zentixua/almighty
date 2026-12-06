# Plugin, GM host and live measurement

What ships beside the mod for agents and owners: the plugin and the GM host; and for us, the live measurement.

Plugin `plugin/almighty/` (README; marketplaces `.claude-plugin/marketplace.json`, `.agents/plugins/marketplace.json`):
GM skills in Claude and Agent Plugins formats, generated from the jar's notes `data/almighty/almighty/notes/`
(`scripts/export_skills.py`, CI `--check`); edit the notes, not `skills/`. Alongside it, `mcp/gm/host/` (README, contract C5 of the GM-session plan): the GM host, TypeScript on the official
Agent SDK (`@anthropic-ai/claude-agent-sdk`, pinned with a lock file). One stock Claude Code session (`query()` with
streaming input) per mind the mod opens; the mod owns routing, rights, scopes, files, the fence and every inbox, the
host only keeps processes. It is the mod's host agent on `/rpc` (`host.minds`, then a long poll `host.poll {after,
wait}` with `open|set|close|line|note|stop` items; the cursor is the mod's, the last one also in the host's state
file). Each mind connects the bridge's `/mcp` with its own token from the mod; its system prompt is the `claude_code`
preset with the base instruction (`file` `notes/almighty/base.md`, front matter stripped), the mind's brief and a
line on its own tools appended (not recorded, so a new brief or base applies at the next start); `settingSources: []`,
auto memory off. **Boxes (#618, FINAL.en.md):** each mind's whole Claude Code runs in a box of its own
(`box.ts`, `box-run.ts`, `box-spec.ts`): Anthropic's sandbox runtime (bubblewrap: own mount, PID and network
namespace, same uid, no root) as a library in one runner process per mind, started through the SDK's
`spawnClaudeCodeProcess` in its own process group (ending the mind ends the box). Writable: `minds/<m>/{work,home,
claude,tmp}` (`work` is the cwd, `claude` its `CLAUDE_CONFIG_DIR`); unreadable: the host user's home, `state_dir`,
`[workspace] deny_read`, except the host's packages, Node, the plugin and `~/.local/bin`. The only listed destination
is the mind's relay (`relay.ts`, `127.0.0.1:<port>` per mind: `/mcp`, `/rpc` with the mind's token, the rest to the
model API with the host's credential; the box holds dummies); with `web` the runtime's ask callback allows any public
host or `[workspace] domains`, private and local addresses never; every destination asked for is counted and sent
as `host.report {egress}`. Inside, `NO_PROXY` is emptied (the box's loopback is its own). Shapes (`mind.ts`
`shapeOf`, from `powers` in `open`/`set`): box + `workspace` = the `claude_code` tools preset with
`bypassPermissions`; box without `workspace`, or no box at all = `Agent`, `TaskStop`, `SendMessage`, `Skill` (+
`WebSearch` with `web`) under `dontAsk`; `isolation = "none"` = the preset unboxed for `engine` holders only. Always
denied: `Cron*`, `ScheduleWakeup`, `RemoteTrigger`, `PushNotification`, `Artifact`, `SendUserFile`,
`AskUserQuestion`; without `web` also `WebFetch`, `WebSearch`. The probe (start and `--check`): Linux, not root,
`unshare -Ur true`, bwrap, socat, rg, a canary box (no secret file readable, no other loopback port, the relay
reachable, the workspace writable), a credential the relay can add; failure = no boxes for anyone and `host.limit
workspace` with the fix. Memory over `[workspace] mem_mb`: the largest work process ends; disk over `disk_mb`: the box
stops, `host.limit workspace`, a note to free space. The workspace is removed when the mind closes. A line's `lacks`
shows as `speaker lacks: …` in the envelope. The plugin is loaded by path without its own MCP server
(`skipMcpDiscovery`), its skills and Claude Code's own, and its
`worker` subagent (Sonnet at medium effort by default, background; the mind may pass `model` and `effort` per task). A person's line is human input (`priority: next`, `origin: human`); a note
(rule, mind, timer, server, host) a declared scheduled run (`origin: task-notification / scheduled-trigger`,
`priority: later`, `CLAUDE_CODE_HOST_SCHEDULED_RUN=1`); both in the base's envelope (`[player Alex · via chat ·
10:02:15 · delivery d7] text`). `host.ack` when the result naming the message's uuid arrives (`user_message_uuids`;
a note, not echoed as a scheduled run, belongs to the turn that began after it was yielded; a zeroed result or a
turn that failed at the provider acks nothing and the delivery goes in again after a backoff);
`host.session` when a session id is first known; `host.report {tasks, spend_usd}` on `background_tasks_changed` and
each result (spend as differences of the session's running `total_cost_usd`); stop = `interrupt()` + `stopTask` for
every live task (5 s each, else the process is ended) + the stop line (human) after earlier deliveries +
`host.stopped` once that turn ended and everything handed over before it was read; pending stops live in the state
file and `host.stopped` is retried until accepted.
Restart: `host.minds` again (the mod redelivers unacked deliveries with their effects), resume by session id, a host
note naming the background tasks the restart ended; a dead process is resumed with backoff (`host.limit failed` after
three); a session Claude Code cannot resume starts fresh. `max_live` parks the least recently used idle mind (no turn,
no task), else the new one waits (`host.limit limit`); `budget_usd_per_hour` over a sliding hour kept in the state
file holds new turns and stops background tasks (`host.limit budget`); a provider rate limit holds new turns
(`host.limit model_limit`). Auth is Claude Code's own (API key, `setup-token`, `claude login`); boxed minds need a credential in the host's environment for the relays (API key, `ANTHROPIC_AUTH_TOKEN`, `setup-token`). An optional local
control socket (`control_socket`, a Unix socket of mode 600; `src/control.ts`) takes `{"compact": "<mind>"}` and hands
that session Claude Code's `/compact` (a channel message, never a person's words); the live measurement's context
check forces compaction with it, since compaction is the session's own and the mod has no lever for it. `host.jsonl`
records `compact_request` and each `compact_boundary`. Stub minds (`stub_claude` > 0, test runs only): every mind
is the host's stub (`src/stub.ts`; the tests' fake Claude Code is the same class) instead of Claude Code; each turn
waits the set milliseconds, says one line to each person it read through the mind's own `/mcp` (`say`, text
`stub {"read": [...], "redelivered": [...]}` from the envelope heads, `envelope.readHead`), then ends in the same tick
as its last check, so no line is echoed as read without an answer; nothing is spent. Tests: `npm test` in
`mcp/gm/host/` (fake bridge over HTTP, the stub as fake Claude Code; no model, no server).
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
The release load gate (VISION's scale axis; CI job "Нагрузочный тест" on a release) is the same rig without a model:
`drive.py gate` runs the host with stub minds and N players `lt_NN` (each line within a second of the start, then
after the answer plus 3-8 s; optionally the host SIGKILLed and restarted mid-run), and `gate.py` scores it: first
answer p50/p90/p95 (a player's k-th line is the k-th line delivery to its companion in `host.jsonl`, answered only by
a stub `to/<p>` line naming that delivery), late and lost lines, deliveries answered twice in one host life (answered
again after a restart is counted apart), replies not from the stub, MSPT and the lowest TPS. It fails a run on a lost,
unsent or missing line, a double answer, a foreign reply, a host not on the stub, a mind failure the host told, a
kicked bot, a killed host not started again, TPS below 18, or against the last release's gate file (`loadtest.json` on its release) a first
answer p90 past 1.5 times plus 1 s or TPS lower by more than 1.
