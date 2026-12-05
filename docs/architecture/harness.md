# Plugin, GM kit, runner and load test

What ships beside the mod for agents and owners: the plugin, the Claude Code GM kit, the runner for many players and the load-test rig.

Plugin `plugin/almighty/` (README; marketplaces `.claude-plugin/marketplace.json`, `.agents/plugins/marketplace.json`):
GM skills in Claude and Agent Plugins formats, generated from the jar's notes `data/almighty/almighty/notes/`
(`scripts/export_skills.py`, CI `--check`); edit the notes, not `skills/`. Alongside it, `mcp/gm/` (README): the GM as one Claude Code session, with the `almighty-chat/` chat channel (Node
plugin; E5.6: it only wakes the session on what the server addressed to the agent (`events {mine: true}`: `gm`,
addressed `chat`), a rule's `wake` (a feed event beside the system request, `rules/RuleActions`), a rule turned off,
a stall; the server decides addressing, rights, the deny list and the thinking line for every harness, so the hook
`crash_guard.py`, `recipes.py` and the channel's own router and permission relay are deleted). Tests: `node --test`
in `mcp/gm/almighty-chat/`.
`mcp/gm/runner/` (README, scaling X6): the shipped runner for many players, the memory study's E″ on the mod's own
methods (Python, Claude Agent SDK, uv-runnable): one dispatcher holds the only `requests.take` loop and renews every
lease; one kept SDK session per active conversation (front lane, Sonnet 5.5 low; suspended after 90 s idle, resumed by
id; new from the request's `context` after 10 minutes, a kill or the context cap; `max_live` 24 with LRU suspension,
a hard bound in bursts too, counting masters and consolidations; `session_mode = "stateless"` (E8.2, ADR-10; the default since E8.3, after E8.1's recall gate; `kept` stays an option) runs each request on one of `pool` warm processes
(`auto`: from free memory within `max_live`; while every process is spoken for, held requests not yet on one counted, the
dispatcher takes nothing and reports `capacity`, G48), `/clear`ed between requests, the mod's `context` the only memory (a new conversation waits for a turn to end); 4 process starts at once, 180 s each; a
resumed session's earlier cost never charged again; any exception a failed attempt retried on a fresh process, a request that keeps failing
requeued twice then told; a provider's rate limit or overload releases the request uncounted and is reported as
`model_limit`, never retried at once (G68); a master task taken after a lost lease, and a front turn retried after an attempt that acted or re-taken after one, is told to check what is done first (G70, G80); text without `say` is sent); `handoff` → `requests.handoff` lane `master` (Opus 5.5 medium,
a fresh session that tells the player); the consolidator (Haiku 5.5 low, 3 at once plus 2 urgent; routine ones wait
while a reply waits for a slot) through `memory.backlog`/`memory.consolidate` (gone from the mod with WP5: the
runner's consolidator is WP6's to replace with files); budget per hour (the agent's, shared by its runners through the server's spend sums, G20) and max workers → `requests.limit`, no model turn; only
Almighty's MCP tools (`tools=[]`, `ENABLE_TOOL_SEARCH=false`), the `almighty:base` note as the byte-stable prefix (re-read when it changes; `system_prompt` preset or plain), the mod's `almighty:requests` note and the GM's role first in each new session (E7.2, E7.4), the budget window read back from the ledger on restart;
`oom_score_adj` 1000; settings `runner.toml` (`ledger`: one JSON line per model call, with the first reply's parts, and
per budget crossing);
a hardened systemd example (its own user, the server's files out of reach, the token as a credential). Tests (no model, no server): `python3 -m unittest discover -s mcp/gm/runner/tests`.
`tools/loadtest/` (README, scaling X7): the runner on a real dedicated server with mineflayer players (a fresh flat
world per run, server and GM pinned apart, host sampled by ancestry), a synthetic five-request scenario graded without
a model, stub sessions that log their own reply times (the rig's self-check), and `analyze.py` (first reply from the
audit and the client, done, silent, lost, recall, $ by request type from the ledger, host figures). Tests:
`python3 -m unittest discover -s tools/loadtest/tests`.
