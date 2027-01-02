# Connect your agent

English · [Русский](../ru/connect/README.md)

Besides the game master, you can connect an agent app of your own, such as Claude Code or Codex: to look at the world,
build or change settings from it. Nobody needs this for the game master to work ([Quick
start](../start/quick-start.md)).

## Connect and approve

1. Say to your app, on the same machine as the server:

   ```text
   Connect to my Minecraft server (Almighty) at http://127.0.0.1:25650/mcp
   ```

   It adds the server to its own settings; some apps show the new tools only in a new session. For a server elsewhere:
   [Hosting and remote access](../admin/hosting.md).
2. The app opens a sign-in page with a four-digit code. Type it in the game as the server's owner, or in the server
   console:

   ```text
   /almighty approve 4821
   ```

3. Ask it "show me a map of spawn".

On a server without an owner, the first verified level-4 operator who approves in game becomes the owner, and that first
app gets the owner's rights. With `online-mode=false` type the command in the console ([Verified
players](../admin/permissions.md#verified-players)).

## Every app

The server speaks MCP at `http://<address>:25650/mcp` (from the same machine: `http://127.0.0.1:25650/mcp`). Every app
below can add it when you ask in plain words ("connect to my Minecraft server (Almighty) at ..."); each page also
gives the one line to run yourself. No key or token is needed: an app that reaches the address without signing in is
told so, with the commands that connect Claude Code and Codex. Sign-in is the same everywhere: the app opens a page
with a four-digit code, and you type `/almighty approve <code>` in the server console or, as an owner, in game.

An app connected here gets the same 15 tools as the game master's minds, but it is not a mind: it acts with its own
token's rights, and players' lines reach your own app only while the GM host is not running. The minds themselves run in
the GM host ([Game master mode](../features/game-master.md)).

`/almighty connect` in the console (or in the game, as an operator) prints the address, these lines and clickable
links for the apps that have install links.

| App | Page | Checked end to end |
|---|---|---|
| Claude Code (terminal, and the Code tab of the Claude desktop app) | [claude-code.md](claude-code.md) | Yes: asked in words, signed in with a code, then used headless |
| Codex CLI, the Codex IDE extension, **the ChatGPT desktop app in Codex mode** | [codex.md](codex.md) | Yes: `codex mcp add`, sign-in with a code, reconnects as its own agent |
| Cursor | [cursor.md](cursor.md) | Settings from Cursor's docs; not run here (needs a desktop) |
| VS Code (Copilot agent mode) | [vscode.md](vscode.md) | Settings from VS Code's docs; not run here (needs a desktop) |
| opencode | [opencode.md](opencode.md) | See the page |
| Gemini CLI | [gemini-cli.md](gemini-cli.md) | See the page |
| Antigravity | [antigravity.md](antigravity.md) | Settings from Antigravity's docs; not run here |
| Local models: LM Studio, Goose, Cline, Continue, Ollama through them; GLM (z.ai) | [local-models.md](local-models.md) | Settings from each app's docs |
| Scripts, CI, `claude -p`, `codex exec` (no browser) | [headless.md](headless.md) | Yes: `claude -p` with an agent token |
| claude.ai, Claude Desktop chat, ChatGPT on the web (advanced: needs a public address) | [cloud.md](cloud.md) | No: needs a public HTTPS address |

ChatGPT users: use the **ChatGPT desktop app in Codex mode** (it runs Codex on your computer, included in every
ChatGPT plan). ChatGPT in the browser connects from OpenAI's servers, so it needs your server on a public HTTPS
address; see [cloud.md](cloud.md).

Small local models: add `?profile=compact&images=false` to the address for 6 short tools and no pictures.

Every app also has its own tools (shell, files, web): Almighty neither decides nor journals them. See
[Safety and security](../admin/safety.md#your-apps-own-tools).
