# opencode

English · [Русский](opencode.ru.md)

**Ask:** "Connect to my Minecraft server (Almighty) at http://127.0.0.1:25650/mcp". The agent runs
`opencode mcp add` or edits `opencode.json`.

**Or yourself:** add to `opencode.json` (project) or `~/.config/opencode/opencode.json`:

```json
{ "$schema": "https://opencode.ai/config.json", "mcp": { "almighty": { "type": "remote", "url": "http://127.0.0.1:25650/mcp" } } }
```

**Sign in:** `opencode mcp auth almighty` opens the page with a code; type `/almighty approve <code>` on the server.
opencode registers itself and connects as agent `opencode`. Checked with opencode 1.19.6: sign-in, then
`initialize` and `tools/list` with the new token.

opencode also reads skills from `.claude/skills` and `.agents/skills`: copy `plugin/almighty/skills/*` there for the
game master skills.

## Your app's own tools

Almighty decides only what the app may do **in the game**. The app's own tools, such as running shell commands,
reading and writing files or fetching web pages, are outside Almighty: the app and the machine it runs on decide
them. Actions in the outside world are not in Almighty's change journal and cannot be undone with it. Run the app
where those tools can do no harm (its own user or container, its sandbox on, no access to the server's files), or turn
them off. The [GM runner](../../../mcp/gm/runner/README.md) does this by default: its model sessions have no built-in tools, and its systemd
unit runs as its own user with the server's files out of reach.
