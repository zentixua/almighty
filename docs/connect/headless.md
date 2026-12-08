# Scripts, CI and headless runs

English · [Русский](../ru/connect/headless.md)

Runs without a browser (`claude -p`, the Agent SDK, `codex exec`, CI, your own scripts) use an agent token: a
secret the server creates for one agent and keeps in a file only the server's owner can read.

1. In the server console: `/almighty agent add ci` → "Agent ci added; its token is in
   `config/almighty/agents/ci.token`". The token itself is never printed.
2. Put the token where the run reads it, as an environment variable (never in a config file or shell history):
   `export ALMIGHTY_TOKEN="$(cat /path/to/server/config/almighty/agents/ci.token)"`.
3. Point the client at the server with the header taken from that variable:

Claude Code (`--mcp-config` file or `.mcp.json`; Claude Code expands `${VAR}`):

```json
{"mcpServers": {"almighty": {"type": "http", "url": "http://127.0.0.1:25650/mcp", "headers": {"Authorization": "Bearer ${ALMIGHTY_TOKEN}"}}}}
```

Codex (`~/.codex/config.toml`):

```toml
[mcp_servers.almighty]
url = "http://127.0.0.1:25650/mcp"
bearer_token_env_var = "ALMIGHTY_TOKEN"
```

Checked: `claude -p` with only this entry read the server status, ran commands and read a map picture. A run that
already signed in with a code (on the same computer) needs no token: the stored login works headless too.

Many parallel runs on one token (one worker per conversation): give each its own name with the header
`X-Almighty-Worker: <name>` (or `?worker=<name>` at the end of the address). Each name gets its own
`calls_per_minute`, and all of them together at most `agent_calls_per_minute`
([Permissions](../guide/permissions.md#quotas)).

To accept the token only from the CI machine, add `allow_from = ["203.0.113.7"]` under `[agents.ci]` in
`policy.toml` and run `/almighty reload` ([Hosting](../admin/hosting.md#approving-sign-ins-on-a-remote-server)).

`/almighty revoke ci` replaces the token (the old one stops at once); `/almighty agent remove ci` ends the agent.

The command line `uv run mcp/almighty.py call status` (and `follow` for every event stream) uses the same token, in
`ALMIGHTY_TOKEN` or `ALMIGHTY_TOKEN_FILE`. `uv run mcp/almighty.py mcp` is a stdio relay for apps that cannot speak
HTTP.

## Your app's own tools

Almighty decides only what the app may do **in the game**. The app's own tools, such as running shell commands, reading
and writing files or fetching web pages, are outside Almighty: the app and the machine it runs on decide them. Actions
in the outside world are not in Almighty's change journal and cannot be undone with it. Run the app where those tools
can do no harm (its own user or container, its sandbox on, no access to the server's files), or turn them off. The [GM
host](../../mcp/gm/host/README.md) does this by default: each mind's Claude Code runs in a box of its own, with only its
workspace inside and the bridge as its only way into the game ([Your app's own
tools](../guide/security.md#your-apps-own-tools)).

A headless run has nobody to ask before a tool runs: allow only Almighty's tools in the app's settings.
