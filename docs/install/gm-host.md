# Install the GM host

English · [Русский](../ru/install/gm-host.md)

The GM host runs the game master's minds: one Claude Code session for each player who talks to it, and one for each
game, so players are answered in parallel. This page starts it for a server that already runs Almighty ([install the
mod](server.md) first). What minds are and how lines reach them: [Game master mode](../features/game-master.md).

## Start it with one command

1. On the server's machine, install [Node.js](https://nodejs.org) <!-- generated:host-node -->22.12<!-- /generated -->
   or newer (Linux, Windows or macOS). The server must have run once with Almighty.
2. In a terminal, in the server's folder, run the command below with your mod's version. `/almighty minds` in the server
   console prints it ready to copy:

   ```sh
   npx -y --allow-remote=root https://github.com/zentixua/almighty/releases/download/v<version>/almighty-gm-host-<version>.tgz
   ```

   It downloads about 210 MB the first time. Where PowerShell refuses to run scripts, type `npx.cmd` instead of `npx`.
3. Answer two questions: what pays for the model and the most dollars the game master may spend in an hour (5
   suggested). For the first, give a Claude API key ([create one](https://platform.claude.com/settings/keys)), or press
   Enter to use Claude Code's own sign-in on this machine, such as a subscription ([Credentials](#credentials)). The
   host saves the answers for your user only, in `.almighty-gm-host` in your home folder, and starts.
4. When it says `connected to the server`, it works: write `/gm hello` in the game, and the game master answers in
   chat. `/almighty minds` in the server console says `host connected`.

The game master answers while this window is open; Ctrl+C stops it. The same command starts it again without questions.
To keep it running on Linux, [run it as a service](#run-it-as-a-service).

- **The server is on another machine.** Run the command in any folder: it also asks for the bridge's address and the
  token (the server's `config/almighty/token`). Open a tunnel first ([Hosting](../admin/hosting.md#the-gm-host-on-another-machine)).
- **A second server on the same machine.** The saved settings are for one server; in another's folder the command stops
  and says so. Give the second a [`host.toml`](../reference/gm-host.md#hosttoml) of its own, with its own `state_dir`:
  add `--config <file>`.
- **To change an answer,** edit `host.toml` or `host.env` in `.almighty-gm-host`, or delete that folder to be asked
  again.

## Boxes

On Linux each mind runs in a box of its own: its Claude Code with every tool sees only its own workspace, and the
bridge is its only way into the game ([your app's own tools](../admin/safety.md#your-apps-own-tools)). Boxes need an
ordinary user (not root), an API key or token ([Credentials](#credentials)) and three programs:

```sh
sudo apt install bubblewrap socat ripgrep    # Debian and Ubuntu
```

Ubuntu 23.10 and later also has to allow bubblewrap to make user namespaces. This is the profile [Claude Code's docs
give](https://code.claude.com/docs/en/sandbox-troubleshooting):

```sh
sudo tee /etc/apparmor.d/bwrap > /dev/null <<'EOF'
abi <abi/4.0>,
include <tunables/global>

profile bwrap /usr/bin/bwrap flags=(unconfined) {
  userns,
  include if exists <local/bwrap>
}
EOF
sudo systemctl reload apparmor
```

If the file `/etc/apparmor.d/bwrap-userns-restrict` exists, turn that profile off as well. It has the same name, `bwrap`,
so it can take the place of the one above, and no box starts under it:

```sh
sudo ln -sf /etc/apparmor.d/bwrap-userns-restrict /etc/apparmor.d/disable/
sudo apparmor_parser -R /etc/apparmor.d/bwrap-userns-restrict
sudo systemctl reload apparmor
```

On other systems that forbid user namespaces: `sysctl -w kernel.unprivileged_userns_clone=1`. Without root: `apt-get
download bubblewrap socat ripgrep`, then `dpkg -x <file>.deb ~/.local/pkg` for each and link
`~/.local/pkg/usr/bin/{bwrap,socat,rg}` into `~/.local/bin`.

Without boxes, as on Windows and macOS, the host says so when it starts and names the reason, and minds keep the bridge:
they see, build and run rules and bots in the game, without a shell, files or web pages of their own. (`isolation =
"none"` in `host.toml` gives minds whose rights include `engine` the full toolset without a box, with this user's access
to the machine.)

## Credentials

You choose what pays. The first run takes an API key; if you press Enter instead, it names the sign-in Claude Code
found on this machine (`claude auth login`) and uses that, without boxes. For boxes on a subscription, set
`CLAUDE_CODE_OAUTH_TOKEN` (below) before you start the host. A credential already in the environment is used and not
asked for, and not saved either: set it for every start.

The minds are Claude Code processes and sign in exactly as Claude Code does for the user the host runs as. In Claude
Code's order: a cloud provider (`CLAUDE_CODE_USE_BEDROCK=1` …), a gateway token (`ANTHROPIC_AUTH_TOKEN`), an API key
(`ANTHROPIC_API_KEY`, Claude Console credits), a subscription token (`CLAUDE_CODE_OAUTH_TOKEN` from `claude
setup-token`), then that user's `claude auth login`. With a token from `claude setup-token` minds run on Sonnet unless
you write `model = "opus"` in `[claude_code]` ([Models](../reference/gm-host.md#models)). Boxed minds need one the host
can add for them: `ANTHROPIC_API_KEY`, `ANTHROPIC_AUTH_TOKEN` or `CLAUDE_CODE_OAUTH_TOKEN` (no box ever holds it). The
host's first log line says which one applies, never the secret. Which to choose: [Who
pays](../admin/costs.md#choose-how-to-pay-for-the-model).

## Run it as a service

On Linux with systemd the host starts with the machine, as a user of its own that cannot reach the server's files. As
root:

1. Install the package into a folder of its own:

   ```sh
   mkdir -p /srv/almighty-gm-host /etc/almighty && cd /srv/almighty-gm-host
   curl -fLO https://github.com/zentixua/almighty/releases/download/v<version>/almighty-gm-host-<version>.tgz
   npm install --prefix . --ignore-scripts ./almighty-gm-host-<version>.tgz
   cp node_modules/almighty-gm-host/host.example.toml /etc/almighty/host.toml
   cp node_modules/almighty-gm-host/*.service node_modules/almighty-gm-host/*.timer /etc/systemd/system/
   ```

2. In `/etc/almighty/host.toml` set `budget_usd_per_hour` ([every key](../reference/gm-host.md)). Put the credential in
   `/etc/almighty/host.env` (`ANTHROPIC_API_KEY=…` or `CLAUDE_CODE_OAUTH_TOKEN=…`), mode 600; the unit has no
   `claude auth login` of its own.
3. In `/etc/systemd/system/almighty-gm-host.service` check `LoadCredential` (the server's `config/almighty/token`),
   `InaccessiblePaths` (the server's folder), `CPUAffinity` (cores the server does not use) and the memory limits.
4. Stop a host you started by hand (one host per server), then run
   `systemctl daemon-reload && systemctl enable --now almighty-gm-host`.

`journalctl -u almighty-gm-host` says `each mind runs in a box of its own`, or `NO BOXES` with the reason.

To build the host yourself, clone the release's tag, never `main` (it documents and serves the next release), into
`/srv/almighty`; in `/srv/almighty/mcp/gm/host` run `npm ci && npm run build`, and use `node dist/src/main.js` there.

## Keep Claude Code current

The minds run the Claude Code that comes inside the host's Agent SDK package. Under systemd
`almighty-gm-host-update.timer`, which you copied with the unit, updates it once a day and restarts the host only when
something new was installed; every mind resumes where it was. Turn it on with
`systemctl enable --now almighty-gm-host-update.timer`; its last run: `journalctl -u almighty-gm-host-update`. The host
accepts any `0.3` release of the SDK; `0.4` comes with an Almighty release.

Without systemd, a new Almighty release brings a newer Claude Code with it.

## Check that it works

`/almighty minds` in the server console says `host connected`. A player's first `/gm` line opens their companion mind,
which answers in chat. If minds have no boxes, `/almighty minds` names the reason and the fix. To check everything
without a model call, add `--check` to the command.

Next: [size the machine](../admin/performance.md#host-size) and [set a budget](../admin/costs.md#set-a-budget).
