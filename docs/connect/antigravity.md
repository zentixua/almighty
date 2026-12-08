# Antigravity

English · [Русский](../ru/connect/antigravity.md)

**Ask:** "Connect to my Minecraft server (Almighty) at <http://127.0.0.1:25650/mcp>". The agent edits
`~/.gemini/config/mcp_config.json` (or `<workspace>/.agents/mcp_config.json`).

**Or yourself:** add to that file (the app shows its path under MCP Servers → Copy Config File Path):

```json
{ "mcpServers": { "almighty": { "serverUrl": "http://127.0.0.1:25650/mcp" } } }
```

**Sign in:** Customizations → Installed → MCP Servers → Authenticate next to `almighty`. The browser shows the
server's page with a code; type `/almighty approve <code>` on the server. The browser then lands on Antigravity's
page with an authorization code: paste it into **Enter authorization code** and Submit.

**Plugin (optional):** `agy plugin install https://github.com/zentixua/almighty`.

## Your app's own tools

Almighty decides only what the app may do **in the game**. The app's own tools, such as running shell commands, reading
and writing files or fetching web pages, are outside Almighty: the app and the machine it runs on decide them. Actions
in the outside world are not in Almighty's change journal and cannot be undone with it. Run the app where those tools
can do no harm (its own user or container, its sandbox on, no access to the server's files), or turn them off. The [GM
host](../../mcp/gm/host/README.md) does this by default: each mind's Claude Code runs in a box of its own, with only its
workspace inside and the bridge as its only way into the game ([Your app's own
tools](../guide/security.md#your-apps-own-tools)).
