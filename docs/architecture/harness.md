# Plugin, GM host and load test

What ships beside the mod for agents and owners: the plugin, the GM host and the load-test rig.

Plugin `plugin/almighty/` (README; marketplaces `.claude-plugin/marketplace.json`, `.agents/plugins/marketplace.json`):
GM skills in Claude and Agent Plugins formats, generated from the jar's notes `data/almighty/almighty/notes/`
(`scripts/export_skills.py`, CI `--check`); edit the notes, not `skills/`. Alongside it, `mcp/gm/host/` (README, contract C5 of the GM-session plan): the GM host, TypeScript on the official
Agent SDK (`@anthropic-ai/claude-agent-sdk`, pinned with a lock file). One stock Claude Code session (`query()` with
streaming input) per mind the mod opens; the mod owns routing, rights, scopes, files, the fence and every inbox, the
host only keeps processes. It is the mod's host agent on `/rpc` (`host.minds`, then a long poll `host.poll {after,
wait}` with `open|set|close|line|note|stop` items; the cursor is the mod's, the last one also in the host's state
file). Each mind connects the bridge's `/mcp` with its own token from the mod; its system prompt is the `claude_code`
preset with the base instruction (`file` `notes/almighty/base`) and the mind's brief appended (not recorded, so a new
brief or base applies at the next start); `settingSources: []`, `permissionMode: dontAsk`, built-ins only `Agent`,
`TaskStop`, `TaskOutput`, `SendMessage`, `Skill`, with shell, file, web, cron, wake-up, remote trigger, push and
monitor denied; the plugin loaded by path without its own MCP server (`skipMcpDiscovery`), its skills only, and its
`worker` subagent (Sonnet, background). A person's line is human input (`priority: next`, `origin: human`); a note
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
(`host.limit model_limit`). Auth is Claude Code's own (API key, `setup-token`, `claude login`). Tests: `npm test` in
`mcp/gm/host/` (fake bridge over HTTP, fake Claude Code; no model, no server).
`tools/loadtest/` (README, scaling X7; still written for the deleted Python runner and the request queue: it drives
nothing until it is moved onto the host, the GM-session plan's WP9): the GM on a real dedicated server with mineflayer players (a fresh flat
world per run, server and GM pinned apart, host sampled by ancestry), a synthetic five-request scenario graded without
a model, stub sessions that log their own reply times (the rig's self-check), and `analyze.py` (first reply from the
audit and the client, done, silent, lost, recall, $ by request type from the ledger, host figures). Tests:
`python3 -m unittest discover -s tools/loadtest/tests`.
