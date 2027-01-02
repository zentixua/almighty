# Install Almighty for your user

English · [Русский](../ru/install/agents.md)

For an AI agent with a terminal whose user asked for Almighty, an AI game master for Minecraft. One command installs it,
and arguments answer every question, so it never waits for a person.

## Before you run it

1. **Find the server's folder:** the one with `server.properties` and `mods/`. For single player there is none.
2. **Ask your user how to pay:** their Claude subscription or a Claude API key. Nothing else tells you. For a server
   open to anyone recommend the key, since a subscription is meant for personal use.
3. **Ask them to stop the server** if it is running, and to start it afterwards, or do both if they let you.

With an API key, ask them to put it into the environment as `ANTHROPIC_API_KEY`: an argument stays in the shell's
history.

## Run it

On Linux and macOS the arguments follow `bash -s --`. For a friends' server paid with a key:

```sh
cd /path/to/server
curl -fsSL https://zentixua.github.io/almighty/install.sh | bash -s -- --pay key --players friends --owner Alex
```

On Windows:

```powershell
powershell -ExecutionPolicy ByPass -c "& ([scriptblock]::Create((irm https://zentixua.github.io/almighty/install.ps1))) --pay key --players friends --owner Alex"
```

Without a terminal the command never waits: when an answer is missing, it names the argument and ends with exit
code 1. Run it again with that argument.

**With a subscription** your user has to sign in themselves, and how depends on the machine:

- **A server on Linux that does not run as root, single player on Linux, or a rented panel:** ask them to run
  `claude setup-token` in a terminal, then give what it prints with `--token`. The token is a secret.
- **Anything else:** give `--pay subscription`. Claude Code opens their browser, or prints a link.

## Arguments

| Argument | What it answers | When |
|---|---|---|
| `--server <folder>` | The server's folder | When you do not run the command in it |
| `--player` | Single player: installs the host for this user's own worlds | Instead of `--server` |
| `--panel` | Makes an archive for a [rented panel](panel.md) in the current folder | Instead of `--server` |
| `--arch arm64` | The panel's machine has an ARM processor | With `--panel`; `x64` without it |
| `--pay subscription` or `--pay key` | How Claude is paid | Always for a new install. Given again, it changes that |
| `--key <key>` | The API key, in place of `ANTHROPIC_API_KEY` | With `--pay key` |
| `--token <token>` | What `claude setup-token` printed | With a subscription, see above |
| `--players friends` or `--players anyone` | Who plays there | A new server without a whitelist, and `--panel` |
| `--owner <name>` | The owner's Minecraft name | A new server without exactly one level-4 operator, and `--panel` |
| `--remove` | Removes the host and the mod | See [Uninstall Almighty](uninstalling.md) |
| `--help` | Prints this list | |

An answer that is not needed does no harm. On a server already set up the command changes neither its players nor its
owner; change those [in the game or the console](../admin/permission-tasks.md).

## Check the result

Start the server. Its console says that the game master is connected, and `/almighty minds` in the console says
`host connected`. Then ask your user to write `/gm hello` in the game: installed means that the game master answers.

Tell your user who owns the server, how they pay, and with a key the spending cap.

See also: [Installation](README.md) · [GM host settings](../reference/gm-host.md) ·
[Troubleshooting](../help/troubleshooting.md)
