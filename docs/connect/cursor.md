# Cursor

English · [Русский](../ru/connect/cursor.md)

**Ask:** "Connect to my Minecraft server (Almighty) at <http://127.0.0.1:25650/mcp>". The agent adds it to
`~/.cursor/mcp.json` (or `.cursor/mcp.json` in the project).

**Or yourself:** run `/almighty connect` on the server and click the Cursor link, or add to `~/.cursor/mcp.json`:

```json
{ "mcpServers": { "almighty": { "url": "http://127.0.0.1:25650/mcp" } } }
```

**Sign in:** Cursor shows "Needs login" next to the server; click it, then type the code from the page:
`/almighty approve <code>`. Cursor registers itself (Dynamic Client Registration), which the server supports.

## Your app's own tools

Almighty decides only what the app may do **in the game**. The app's own tools, such as running shell commands, reading
and writing files or fetching web pages, are outside Almighty: the app and the machine it runs on decide them. Actions
in the outside world are not in Almighty's change journal and cannot be undone with it. Run the app where those tools
can do no harm (its own user or container, its sandbox on, no access to the server's files), or turn them off. The [GM
host](../../mcp/gm/host/README.md) does this by default: each mind's Claude Code runs in a box of its own, with only its
workspace inside and the bridge as its only way into the game ([Your app's own
tools](../guide/security.md#your-apps-own-tools)).
