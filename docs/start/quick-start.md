# Quick start

English · [Русский](../ru/start/quick-start.md)

Almighty has two parts. The mod lives in your Minecraft server or game and sees and changes the world. The GM host runs
beside it and thinks for the game master, with Claude, on your subscription or API key. One command installs both, and
you are done when the game master answers `/gm hello`.

## What you need

- A Claude subscription or a [Claude API key](https://platform.claude.com/settings/keys).
- Minecraft 1.21.1 with NeoForge, or 26.1.2, 26.3 or 26.4.1 with NeoForge or Fabric
  ([exact versions](../install/README.md#requirements)).

## Choose your way

**I play alone.** Open a terminal, run the command, and add the Almighty mod in your launcher.
[Step by step](../install/single-player.md)

**I have a server,** for friends or for anyone. Stop it, open a terminal in its folder and run the command.
[Step by step](../install/server.md)

**My server is on a rented panel** without a terminal. Run the command on your own PC; it makes an archive that you
upload. [Step by step](../install/panel.md)

**I have an AI agent** that can use the terminal, such as Claude Code. Tell it:

```text
Install Almighty on my Minecraft server. Follow https://github.com/zentixua/almighty/blob/main/docs/install/agents.md
```

## The command

On Linux and macOS:

```sh
curl -fsSL https://zentixua.github.io/almighty/install.sh | bash
```

On Windows, in PowerShell or in the command prompt:

```powershell
powershell -ExecutionPolicy ByPass -c "irm https://zentixua.github.io/almighty/install.ps1 | iex"
```

It asks how you want to pay, and who plays and who owns the server if the server's files do not say.

## Say hello

Start the server or open your world, and write in chat:

```text
/gm hello
```

The game master answers. If it does not, type `/almighty minds` in the server console: it says what is missing.

You can also connect an agent app of your own, such as Claude Code or Codex, to look at and change the world from it:
[Connect your agent](../connect/README.md).

Next: [Your first session](first-session.md)
