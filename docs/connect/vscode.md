# VS Code (Copilot agent mode)

English · [Русский](../ru/connect/vscode.md)

**Ask:** "Connect to my Minecraft server (Almighty) at <http://127.0.0.1:25650/mcp>". The agent runs `code --add-mcp`
or edits `mcp.json`.

**Or yourself:** click the VS Code link from `/almighty connect`, or run:

```sh
code --add-mcp '{"name":"almighty","type":"http","url":"http://127.0.0.1:25650/mcp"}'
```

**Sign in:** VS Code asks to authenticate the server; allow it, then type the code from the page:
`/almighty approve <code>`.

## Your app's own tools

Almighty decides only what the app may do **in the game**. The app's own tools, such as running shell commands, reading
and writing files or fetching web pages, are outside Almighty: the app and the machine it runs on decide them. Actions
in the outside world are not in Almighty's change journal and cannot be undone with it. Run the app where those tools
can do no harm (its own user or container, its sandbox on, no access to the server's files), or turn them off. The [GM
host](../../mcp/gm/host/README.md) does this by default: each mind's Claude Code runs in a box of its own, with only its
workspace inside and the bridge as its only way into the game ([Your app's own
tools](../guide/security.md#your-apps-own-tools)).
