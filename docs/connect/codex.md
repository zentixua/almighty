# Codex and the ChatGPT desktop app

English · [Русский](../ru/connect/codex.md)

The same for the Codex CLI, the Codex IDE extension and **the ChatGPT desktop app in Codex mode** (they share
`~/.codex/config.toml`). This is the way to use Almighty with a ChatGPT plan: Codex is included in every plan, Free
included.

**Ask:** "Connect to my Minecraft server (Almighty) at <http://127.0.0.1:25650/mcp>". Codex edits its config (outside
the workspace, so it asks first). Start a new session afterwards.

**Or yourself:**

```sh
codex mcp add almighty --url http://127.0.0.1:25650/mcp
codex mcp login almighty
```

**Sign in:** `codex mcp login almighty` opens the browser page with a code; type
`/almighty approve <code>` on the server, as the page says ([who may approve, and what the app
gets](../guide/getting-started.md#3-approve-the-sign-in-with-its-code)). `codex mcp list` then shows `Auth: OAuth`. It
connects as agent `codex` (or the name you gave).

**Plugin (optional):**

```sh
codex plugin marketplace add zentixua/almighty
codex plugin add almighty@almighty
```

Headless (`codex exec`): the stored login works; for CI use an agent token with `bearer_token_env_var`, see
[headless.md](headless.md).

## Your app's own tools

Almighty decides only what the app may do **in the game**. The app's own tools, such as running shell commands, reading
and writing files or fetching web pages, are outside Almighty: the app and the machine it runs on decide them. Actions
in the outside world are not in Almighty's change journal and cannot be undone with it. Run the app where those tools
can do no harm (its own user or container, its sandbox on, no access to the server's files), or turn them off. The [GM
host](../../mcp/gm/host/README.md) does this by default: each mind's Claude Code runs in a box of its own, with only its
workspace inside and the bridge as its only way into the game ([Your app's own
tools](../guide/security.md#your-apps-own-tools)).

Codex runs its own commands in its sandbox (`--sandbox read-only` or `workspace-write`); `danger-full-access`
gives them the whole machine.
