# Claude Code

English · [Русский](../ru/connect/claude-code.md)

Works in the terminal and in the Code tab of the Claude desktop app.

**Ask:** "Connect to my Minecraft server (Almighty) at <http://127.0.0.1:25650/mcp>". Claude Code runs
`claude mcp add` itself (you allow it once) and tells you to sign in. If it first tries the address directly, the
server answers that no key or token is needed and names the `claude mcp add` command to run.

**Or yourself:**

```sh
claude mcp add --transport http --scope user almighty http://127.0.0.1:25650/mcp
```

**Sign in:** in a session, `/mcp`, choose `almighty`, Authenticate (or `claude mcp login almighty` in a terminal).
The browser shows a code; type `/almighty approve <code>` on the server, as the page says ([who may approve, and what
the app gets](../guide/getting-started.md#3-approve-the-sign-in-with-its-code)). Claude Code keeps and refreshes the
login
itself. It connects as agent `claude-code` (or the name you gave).

Keep the name `almighty`: the optional chat channel and hooks match tools named `mcp__almighty__*`.

**Plugin (optional):** game master skills and the server entry in one step:

```sh
claude plugin marketplace add zentixua/almighty
claude plugin install almighty@almighty
```

Headless (`claude -p`, the Agent SDK): the stored login works there too; for CI use an agent token, see
[headless.md](headless.md). To answer players as they write, see [Game master mode](../guide/game-master.md).

## Your app's own tools

Almighty decides only what the app may do **in the game**. The app's own tools, such as running shell commands, reading
and writing files or fetching web pages, are outside Almighty: the app and the machine it runs on decide them. Actions
in the outside world are not in Almighty's change journal and cannot be undone with it. Run the app where those tools
can do no harm (its own user or container, its sandbox on, no access to the server's files), or turn them off. The [GM
host](../../mcp/gm/host/README.md) does this by default: each mind's Claude Code runs in a box of its own, with only its
workspace inside and the bridge as its only way into the game ([Your app's own
tools](../guide/security.md#your-apps-own-tools)).

Claude Code asks before it runs a shell command or edits a file unless you allowed it; its permission and
sandbox settings decide what it may reach.
