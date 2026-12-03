# Game master on Claude Code

Optional extras for running the game master as one Claude Code session. Nothing here is needed to connect an agent:
any app connects to the mod's own MCP endpoint (`http://127.0.0.1:25650/mcp`) and signs in with a code
([guide](../../docs/guide/getting-started.md)), and the game master skills come from the
[Almighty plugin](../../plugin/almighty/README.md). Whatever belongs to one server (its CLAUDE.md, skills, session
settings) lives in that session's working directory.

Your app's own tools (shell, files, web) are outside Almighty: the session and the machine it runs on decide them, and
what they do is not in the server's journal. Run the session where they can do no harm, or turn them off
([your app's own tools](../../docs/guide/security.md#your-apps-own-tools)).

| Part | File | Status |
|---|---|---|
| Chat channel | `almighty-chat/`, a Claude Code plugin in the `almighty` marketplace (repository root) | Optional, Claude Code only: wakes the session the moment the server has something for it (`--channels plugin:almighty-chat@almighty`). Other apps poll `events {wait}` ([Game master mode](../../docs/guide/game-master.md)). |
| GM runner | `runner/` ([README](runner/README.md)) | For many players at once: one session per conversation, a master lane for long work, memory kept by the server, the owner's budget. |

## Chat channel

The channel ([channels](https://code.claude.com/docs/en/channels-reference)) follows the bridge's event feed
(`events {mine: true}`) and wakes the session only on what the server has for this agent:

- a player's message the server addressed to it: a private `/gm`, or a public chat line that names it, continues a
  conversation with it, or comes from a player alone on the server (the server decides, for every app alike);
- a rule's wake (`kind="wake"`): the session takes the rule's request with `requests.take`;
- a rule that was turned off, a stall of 2 s or more, and the bridge going down, coming back or the server restarting.

Each player message carries its `ticket`: the session passes it as `for` on every call it makes for that player, so
the server decides with that player's rights. Rights, the deny list, questions to players and the "thinking" line
above the hotbar are the server's, so the channel needs no names, owners or hooks.

Settings are environment variables of the session: `ALMIGHTY_URL` and `ALMIGHTY_TOKEN_FILE`, the bridge, as for the
adapter.

## Install

```sh
(cd mcp/gm/almighty-chat && npm ci)
claude plugin marketplace add /path/to/almighty && claude plugin install almighty-chat@almighty
```

The channel is not on the official allowlist. A managed policy can allow it (`allowedChannelPlugins` with the
`almighty` marketplace and the `almighty-chat` plugin), or the session can be started with
`--dangerously-load-development-channels`.

Start the session with `claude --mcp-config mcp.json --channels plugin:almighty-chat@almighty`, where `mcp.json`
connects to the mod under the name `almighty`: `{"mcpServers": {"almighty": {"type": "http", "url":
"http://127.0.0.1:25650/mcp", "headers": {"Authorization": "Bearer ${ALMIGHTY_TOKEN}"}}}}`. The channel needs Node.js 20 or newer.

## Tests

`node --test` in `almighty-chat/` tests which feed events wake the session (CI runs it and checks the syntax of the
channel and of `mcp/almighty.py` on every pull request).
