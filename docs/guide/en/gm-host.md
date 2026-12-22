# The GM host

The GM host is a small Node.js program that runs the game master's **minds**: one Claude Code session for each
player who talks to the game master, and one for each game. Without it the mod still works for agents you connect
yourself ([Connect your agent](connect/index.md)), but nobody answers players' `/gm` lines on their own.

The host talks only to the mod's bridge. The server decides who hears each line, rights, what runs and what is kept;
when the host restarts, the server hands it back every line that was not answered.

!!! note "Version"
    Use the host from the **same release** as the mod jar: both come from the same tag of the repository. This page
    describes 1.0.0-alpha.1 and later.

## What you need

| | |
|---|---|
| A machine | The server's own, or another one that reaches the bridge ([Hosting](hosting.md)). Linux for boxes (below); elsewhere the minds run without boxes. |
| Node.js | 22.12 or newer ([nodejs.org](https://nodejs.org)), with `npm`. |
| Git | To fetch the release (or download the source archive of the release tag). |
| The token | The server's `config/almighty/token`, written at the server's first start. The host acts as the agent `gm` with it. |
| A model credential | A Claude API key or a Claude subscription token ([below](#model-credential)). |
| For boxes | bubblewrap, socat, ripgrep and unprivileged user namespaces ([below](#boxes)). |

Claude Code itself comes with the host's packages (the Agent SDK); you do not install it separately. Memory: about
350 MB for each player who talks at once, plus 0.5 GB ([Host size](many-players.md#host-size)).

## 1. Get and build it

The host needs the whole repository checkout of the release: it loads the game master's plugin from
`plugin/almighty/` beside it.

```sh
git clone --depth 1 --branch v1.0.0-alpha.1 https://github.com/zentixua/almighty ~/almighty
cd ~/almighty/mcp/gm/host
npm ci
npm run build
```

Replace `v1.0.0-alpha.1` with the tag of the jar you installed ([releases](https://github.com/zentixua/almighty/releases)).
The program is then `dist/src/main.js`.

## 2. Write `host.toml`

Copy the example and set three keys; leave the rest at their defaults.

```sh
cp host.example.toml ~/host.toml
```

```toml
url = "http://127.0.0.1:25650"                         # the bridge (the default)
token_file = "/srv/minecraft/config/almighty/token"    # the server's token file; no default
state_dir = "/home/gm/.local/state/almighty-gm-host"   # where the host keeps its state
```

| Key | Default | What |
|---|---|---|
| `url` | `http://127.0.0.1:25650` | The bridge. Over TLS (`https://`), Node.js must trust its certificate (`NODE_EXTRA_CA_CERTS` for your own CA). |
| `token_file` | none | The server's `config/almighty/token`. The user the host runs as must be able to read it. |
| `state_dir` | `~/.local/state/almighty-gm-host` | State, the host's log and each mind's folder. Keep it on a local disk. The example file sets `/var/lib/almighty-gm-host`: change it, or make sure that folder exists and is yours. |
| `max_live` | `8` | Claude Code processes alive at once ([Host size](many-players.md#host-size)). |
| `budget_usd_per_hour` | `0` (none) | A cap on what every mind together may spend over the last hour ([Budget](many-players.md#budget)). |

Every key is in `host.example.toml` with its meaning, and on the [Configuration](configuration.md#the-gm-host-hosttoml)
page. An unknown key is an error. Environment variables override a few keys: `ALMIGHTY_URL`, `ALMIGHTY_TOKEN_FILE`
(or the token itself in `ALMIGHTY_TOKEN`), `ALMIGHTY_HOST_STATE_DIR`, `ALMIGHTY_HOST_MAX_LIVE`,
`ALMIGHTY_HOST_BUDGET_USD_PER_HOUR`, `ALMIGHTY_HOST_PLUGIN_DIR`; the config file itself can come from
`ALMIGHTY_HOST_CONFIG` instead of `--config`.

## 3. Give it a model credential { #model-credential }

The minds are Claude Code processes and are paid for the way Claude Code is. The host reads the credential from its
own environment; set one:

| Pay with | Set |
|---|---|
| API credits ([Claude Console](https://platform.claude.com)) | `ANTHROPIC_API_KEY=…` |
| Your Claude subscription | `CLAUDE_CODE_OAUTH_TOKEN=…`: run `claude setup-token` once with Claude Code on any computer; it prints the token |
| A gateway | `ANTHROPIC_AUTH_TOKEN=…` (and `ANTHROPIC_BASE_URL`) |

Boxed minds need one of these three: the host adds it to each model call itself, so no box ever holds the secret.
Amazon Bedrock, Google Vertex AI, Microsoft Foundry and a plain `claude login` work only without boxes.
A subscription has its own usage limits and terms; API credits suit a server whose players are not your friends
([Who pays](many-players.md#who-pays-api-credits-or-a-subscription)).

## 4. Check

Start the Minecraft server first, then, as the user the host will run as (not root):

```sh
cd ~/almighty/mcp/gm/host
export ANTHROPIC_API_KEY=…        # or CLAUDE_CODE_OAUTH_TOKEN=…
node dist/src/main.js --config ~/host.toml --check
```

It makes no model call. Each line starts with `ok` or `FAIL`:

```
ok   bridge http://127.0.0.1:25650: host protocol answers, 0 live mind(s)
ok   base instruction readable
ok   plugin /home/gm/almighty/plugin/almighty
     models are paid with …
ok   box: …
ok   box: the relays add the model credential (…)
```

A `FAIL` line names its fix. `FAIL bridge`: the server is not running, `url` is wrong, or the token is not this
server's. `FAIL box: …`: see [Boxes](#boxes); without boxes the minds still answer players, with the mod's tools only.
A host that cannot read the token stops at once with
`almighty-gm-host: no token: set token_file (or ALMIGHTY_TOKEN_FILE, ALMIGHTY_TOKEN)`.

## 5. Run it

By hand:

```sh
node dist/src/main.js --config ~/host.toml
```

It prints `almighty-gm-host: bridge …, state …, max_live …, models paid with …`, then either
`almighty-gm-host: each mind runs in a box of its own` or
`almighty-gm-host: NO BOXES, minds keep the bridge only: <reason>`. Ctrl+C stops it; the server keeps every line the
host had not answered and hands it back at the next start.

### As a systemd service

`mcp/gm/host/almighty-gm-host.service` is an example unit, hardened: a user of its own made by systemd
(`DynamicUser`), the system read-only, no home directories, no access to the server's folder (the token comes in as
a systemd credential), memory and tasks capped, first in line for the out-of-memory killer.

1. Put the checkout where the unit expects it (`/srv/almighty`), or change the paths in the unit: `WorkingDirectory`,
   `ExecStart`, `LoadCredential=token:<server>/config/almighty/token` and `InaccessiblePaths=-<server>`. Also set
   `CPUAffinity` (the cores the host may use: keep it off the Minecraft server's cores), `MemoryHigh` and `MemoryMax`
   for your machine.
2. Write `/etc/almighty/host.toml` with only the keys you change (the unit already gives the token and `state_dir`),
   and `/etc/almighty/host.env` with the credential, `ANTHROPIC_API_KEY=…` or `CLAUDE_CODE_OAUTH_TOKEN=…`, mode 600.
   With `DynamicUser` there is no `claude login`.
3. Install and start:

    ```sh
    sudo cp almighty-gm-host.service /etc/systemd/system/
    sudo systemctl daemon-reload
    sudo systemctl enable --now almighty-gm-host
    journalctl -u almighty-gm-host -n 20     # the start lines above: boxes or not
    ```

Under the unit, the state lives in systemd's state directory (`/var/lib/private/almighty-gm-host` with `DynamicUser`).

## 6. Check in game

- `/almighty minds` (owner or console) says `host connected`.
- A player types `/gm hi`: their own companion mind opens and answers in chat. The first answer takes a little longer
  while the session starts.

## Models and effort

| What | Default | Change it |
|---|---|---|
| Each conversation (a player's companion, a game's mind) | Opus 5.5 (`claude-opus-5-5`), effort `low` | `default_model` and `effort` in `host.toml`; `[models]` maps `opus`, `sonnet`, `haiku` to model ids |
| The background helper (`worker`) for long world work | Opus, effort `medium` | A mind may pick another model and effort for each task |

Low effort keeps conversations answering within seconds; heavy work goes to the background helper, so the
conversation stays free. A mind the server opens with a model or effort of its own (`mind open`) uses those.

## Boxes { #boxes }

Each mind's whole Claude Code process runs in a box of its own (Anthropic's sandbox runtime: bubblewrap on Linux). It
sees only its own workspace, reaches the network only through the host (the bridge, the model API, and the web only
for minds the server's rights allow `web`), and has capped memory (`[workspace] mem_mb`, 1 GiB) and disk (`disk_mb`,
2 GiB). It cannot read the token, the host's config, its credential, the server's folder or any home directory. What
a mind does with its box follows the server's rights (`workspace`, `web`): [Your app's own tools](security.md#your-apps-own-tools).

At start and in `--check`, the host checks, in order:

| Check | Fix |
|---|---|
| Linux | Boxes need Linux. Elsewhere the minds keep the mod's tools only, or set `isolation = "none"` (minds holding `engine` then get the full toolset without a box, as the host's user). |
| Not root | Run the host as an ordinary user (Claude Code refuses to run unattended as root). |
| `unshare -Ur true` works (unprivileged user namespaces) | The admin enables them: on Ubuntu 23.10 and later `sudo sysctl kernel.apparmor_restrict_unprivileged_userns=0` (keep it in `/etc/sysctl.d/`), and if the `bwrap-userns-restrict` AppArmor profile is loaded, `sudo apparmor_parser -R /etc/apparmor.d/bwrap-userns-restrict`; elsewhere `kernel.unprivileged_userns_clone=1`. |
| `bwrap`, `socat`, `rg` found | `sudo apt install bubblewrap socat ripgrep` (Debian, Ubuntu), or without root as below. |
| A test box starts, cannot read secrets or reach other local ports, reaches its relay, writes its workspace | The line names what failed. A program the minds need outside `/usr`, `/bin`, `/lib`: add its folder to `[workspace] read_only`. |
| A credential the host can add | `ANTHROPIC_API_KEY`, `ANTHROPIC_AUTH_TOKEN` or `CLAUDE_CODE_OAUTH_TOKEN` in the host's environment. |

**Without root** (Debian, Ubuntu): download and unpack the packages into your home and link the programs into
`~/.local/bin`, where the host looks first. bubblewrap must not be setuid.

```sh
cd "$(mktemp -d)" && apt-get download bubblewrap socat ripgrep
for f in *.deb; do dpkg -x "$f" ~/.local/pkg; done
mkdir -p ~/.local/bin && ln -sf ~/.local/pkg/usr/bin/{bwrap,socat,rg} ~/.local/bin/
```

User namespaces are the kernel's: where you cannot get them, run the host on another machine (a VPS or a home PC) and
point `url` at the bridge over TLS ([Hosting](hosting.md)).

## What it keeps

| Path (in `state_dir`) | What |
|---|---|
| `host-state.json` | The last delivery read, each mind's session id and running tasks, spend totals, the last hour's spend. |
| `host.jsonl` | The host's log: one line per event (deliveries, results, stops, limits, errors). The rest goes to the console (under systemd, `journalctl -u almighty-gm-host`). |
| `minds/<mind>/` | Each mind's box: its workspace, home, Claude Code's settings and transcripts, temp. Deleted when the mind closes. |

A mind without a box (`isolation = "none"`, or no box possible) keeps Claude Code's settings and transcripts in the
host user's `~/.claude/`. One `state_dir` belongs to one host: a second host started on it ends the first one's minds.

Next: [Many players at once](many-players.md) (size, budget, routing), [Update](update.md#the-gm-host),
[Uninstall](uninstall.md).
