# The GM host

English · [Русский](../ru/install/gm-host.md)

The GM host is the program that thinks for the game master. It runs Claude Code: one session, called a mind, for each
player who talks to it and for each game, so players are answered in parallel. [The command](README.md#the-command)
installs it; this page is for changing it later.

## How it runs

The mod looks for the host in `almighty-host` in the server's folder, then in your home folder, and starts it with the
server or the world. It stops with them, and the mod starts it again if it dies. If another host is already connected,
such as one you run [as a service](service.md), the mod starts none.

`/almighty minds` in the server console says `game master connected`, or why it is not. The settings are in `host.toml`:
[GM host settings](../reference/gm-host.md).

## Change how you pay

Run the command again in the same folder with `--pay key` or `--pay subscription`, then restart the server:

```sh
curl -fsSL https://zentixua.github.io/almighty/install.sh | bash -s -- --pay key
```

On Windows:

```powershell
powershell -ExecutionPolicy ByPass -c "& ([scriptblock]::Create((irm https://zentixua.github.io/almighty/install.ps1))) --pay key"
```

It also sets the hourly cap anew: 5 US dollars with a key, none with a subscription.

A subscription and a key work the same in the game. The minds sign in as Claude Code does, so the host also takes a
cloud provider or a gateway from its environment, such as `CLAUDE_CODE_USE_BEDROCK=1` ([Claude Code's
order](https://code.claude.com/docs/en/authentication)).

## The workspace

On Linux each mind can have a workspace: its own shell, files and web pages, inside a box that holds nothing else. Your
server's files, the keys and other programs do not exist in there; the bridge is its only way into the game
([your app's own tools](../admin/safety.md#your-apps-own-tools)).

A box needs an ordinary user, not root, and three small programs with permission to make boxes. That is what the
command asks `sudo` for. On Windows, on macOS, on rented panels and for root there are no boxes, and minds keep
everything they do in the game: they see, build, and run rules and bots.

If there are no boxes, `/almighty minds` names the reason. Run the command again to try once more.

## Keep Claude Code current

Claude Code comes with the host and is updated with it ([Update Almighty](updating.md)).

See also: [GM host settings](../reference/gm-host.md) · [Control what it costs](../admin/costs.md) ·
[Performance](../admin/performance.md#host-size)
