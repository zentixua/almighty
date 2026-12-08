# Game master on Claude Code

Optional: nothing here is needed to connect an agent. Any app connects to the mod's own MCP endpoint
(`http://127.0.0.1:25650/mcp`) and signs in with a code ([quick start](https://github.com/zentixua/almighty/blob/main/docs/start/quick-start.md)); the game
master skills come from the [Almighty plugin](../../plugin/almighty/README.md).

| Part | Folder | What it is |
|---|---|---|
| GM host | [`host/`](host/README.md) ([install it](../../docs/install/gm-host.md)) | The game master's minds for a whole server: one stock Claude Code session per mind the mod opens (a companion per person by the owner's default route, judges, quest characters, team advisors), through the official Agent SDK. The mod decides who hears what, rights, scopes and files; the host keeps the processes. |

Your app's own tools (shell, files, web) are outside Almighty: the session and the machine it runs on decide them, and
what they do is not in the server's journal. The host's minds have none of them; another app's session should run
where they can do no harm, or with them off ([your app's own tools](../../docs/admin/safety.md#your-apps-own-tools)).
