# Gemini CLI

English · [Русский](../ru/connect/gemini-cli.md)

**Ask:** "Connect to my Minecraft server (Almighty) at <http://127.0.0.1:25650/mcp>". The agent runs `gemini mcp add`.

**Or yourself:**

```sh
gemini mcp add -t http -s user almighty http://127.0.0.1:25650/mcp
```

**Sign in:** in a session, `/mcp auth almighty`; the browser shows the page with a code; type
`/almighty approve <code>` on the server. The server supports the discovery and registration Gemini CLI uses.

Checked with Gemini CLI 0.71.1: `gemini mcp add` writes the entry; the sign-in needs an interactive session with a
Google account, which was not run here.

## Your app's own tools

Almighty decides only what the app may do **in the game**. The app's own tools, such as running shell commands, reading
and writing files or fetching web pages, are outside Almighty: the app and the machine it runs on decide them. Actions
in the outside world are not in Almighty's change journal and cannot be undone with it. Run the app where those tools
can do no harm (its own user or container, its sandbox on, no access to the server's files), or turn them off. The [GM
host](../../mcp/gm/host/README.md) does this by default: each mind's Claude Code runs in a box of its own, with only its
workspace inside and the bridge as its only way into the game ([Your app's own
tools](../guide/security.md#your-apps-own-tools)).

Gemini CLI can run its own tools in a sandbox (`--sandbox`).
