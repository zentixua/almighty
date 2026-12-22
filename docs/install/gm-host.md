# Install the GM host

English · [Русский](../ru/install/gm-host.md)

The GM host runs the game master's minds: one Claude Code session for each player who talks to it, and one for each
game, so players are answered in parallel. This page installs it next to a server that already runs Almighty ([install
the mod](server.md) first). What minds are and how lines reach them: [Game master mode](../features/game-master.md).

## Before you begin

- The server with Almighty (the bridge on, `config/almighty/token` written at first start).
- A machine for the host: the server's own or another one that reaches the bridge ([Hosting](../admin/hosting.md)).
  Linux; on Windows and macOS the host runs too, but minds have no [boxes](#boxes) there.
  [Node.js](https://nodejs.org) <!-- generated:host-node -->22.12<!-- /generated --> or newer.
- Claude credentials: API credits or a Claude subscription (below).
- The same release of the host as of the mod: a host from another release can expect methods your mod does not have.

## Get the host for your release

The host is an npm package, `almighty-gm-host-<version>.tgz`, attached to the release: built, with the plugin, the
example settings and the systemd units. It is not on the npm registry. Install it into a folder of its own:

```sh
mkdir -p /srv/almighty-gm-host && cd /srv/almighty-gm-host
curl -fLO https://github.com/zentixua/almighty/releases/download/v<version>/almighty-gm-host-<version>.tgz
npm install --prefix . --ignore-scripts ./almighty-gm-host-<version>.tgz
```

npm downloads about 210 MB, mostly Claude Code itself. No package needs an install script, so none is run. On Windows,
use any new folder and download the file with the browser or `curl.exe`; where PowerShell refuses to run scripts, type
`npm.cmd` and `npx.cmd`.

To try the host without installing it, one command downloads and runs it. Its `host.toml` needs only
`url` and `token_file` ([example](https://github.com/zentixua/almighty/blob/main/mcp/gm/host/host.example.toml)):

```sh
npx -y --allow-remote=root https://github.com/zentixua/almighty/releases/download/v<version>/almighty-gm-host-<version>.tgz --config host.toml
```

npm 12 and later refuse a package given by its address unless you allow it, hence `--allow-remote=root`.

To build it yourself, clone the release's tag, never `main` (it documents and serves the next release). The host is then
in `/srv/almighty/mcp/gm/host`, and `node dist/src/main.js` there stands for `npx almighty-gm-host` below:

```sh
git clone --branch v<version> --depth 1 https://github.com/zentixua/almighty /srv/almighty
cd /srv/almighty/mcp/gm/host && npm ci && npm run build
```

## Boxes

On Linux each mind runs in a box of its own: its Claude Code with every tool sees only its own workspace, and the
bridge is its only way into the game ([your app's own tools](../admin/safety.md#your-apps-own-tools)). A box needs
bubblewrap, socat and ripgrep, and unprivileged user namespaces:

```sh
sudo apt install bubblewrap socat ripgrep    # Debian and Ubuntu
```

Without root: `apt-get download bubblewrap socat ripgrep`, then `dpkg -x <file>.deb ~/.local/pkg` for each and link
`~/.local/pkg/usr/bin/{bwrap,socat,rg}` into `~/.local/bin` (bubblewrap must not be setuid; the host finds
`~/.local/bin` itself). User namespaces are the machine admin's: on Ubuntu 23.10 and later
`sysctl kernel.apparmor_restrict_unprivileged_userns=0`, and where the `bwrap-userns-restrict` AppArmor profile is
loaded, unload it (`apparmor_parser -R /etc/apparmor.d/bwrap-userns-restrict`); elsewhere
`kernel.unprivileged_userns_clone=1`. Where you cannot have them, run the host on another machine and point it at the
bridge over TLS.

On Windows and macOS boxes are not available: the host says so when it starts, and minds keep only the bridge: they see,
build and run rules and bots in the game, without a shell, files or web pages of their own. (`isolation = "none"` in
`host.toml` gives minds whose rights include `engine` the full toolset without a box, with this user's access to the
machine.)

## Credentials

The minds are Claude Code processes and sign in exactly as Claude Code does for the user the host runs as. In Claude
Code's order: a cloud provider (`CLAUDE_CODE_USE_BEDROCK=1` …), a gateway token (`ANTHROPIC_AUTH_TOKEN`), an API key
(`ANTHROPIC_API_KEY`, Claude Console credits), a subscription token (`CLAUDE_CODE_OAUTH_TOKEN` from
`claude setup-token`), then that user's `claude login`. Boxed minds need one the host can add for them:
`ANTHROPIC_API_KEY`, `ANTHROPIC_AUTH_TOKEN` or `CLAUDE_CODE_OAUTH_TOKEN` in the host's environment (no box ever holds
it). `--check` and the host's first log line say which one applies, never the secret. Which to choose: [Who
pays](../admin/costs.md#choose-how-to-pay-for-the-model).

## Configure and check

1. Copy the example settings: `cp node_modules/almighty-gm-host/host.example.toml host.toml`.
2. Set `token_file` to the server's `config/almighty/token` (the `gm` agent's token, written at the server's first
   start), and `budget_usd_per_hour` to what the minds may spend together in an hour. Every key:
   [GM host settings](../reference/gm-host.md).
3. Check everything without a model call:

   ```sh
   npx almighty-gm-host --config host.toml --check
   ```

   It checks the bridge, the host protocol, the base instruction, the plugin, a test box and, for boxes, the
   credential, and names anything missing with its fix. Without boxes it only says which credential would be used.
4. Start it: `npx almighty-gm-host --config host.toml`.

## Run it as a service

`almighty-gm-host.service`, in `node_modules/almighty-gm-host/`, is an example systemd unit, hardened like the server's
own: a user of its own, the system read-only, the server's files out of reach (the token comes in as a credential),
memory and tasks bounded, first for the out-of-memory killer, cores apart from the server.

1. Copy it to `/etc/systemd/system/` and check its paths: `WorkingDirectory` and `ExecStart` (the folder you installed
   into, `/srv/almighty-gm-host` above), `LoadCredential` (the server's `config/almighty/token`), `InaccessiblePaths`
   (the server folder) and `CPUAffinity` (cores the server does not use).
2. Put `host.toml` in `/etc/almighty/` and the credential in `/etc/almighty/host.env` (`ANTHROPIC_API_KEY=…` or
   `CLAUDE_CODE_OAUTH_TOKEN=…`), mode 600. The unit has no `claude login` of its own.
3. `systemctl daemon-reload && systemctl enable --now almighty-gm-host`; its log: `journalctl -u almighty-gm-host`.

## Keep Claude Code current

The minds run the Claude Code that comes inside the host's Agent SDK package, and the host accepts any `0.3` release of
it. `almighty-gm-host-update.timer` updates it once a day and restarts the host only when something new was installed;
every mind resumes where it was, and lines sent meanwhile are answered after the restart. An SDK `0.4` comes with an
Almighty release.

1. Copy `almighty-gm-host-update.service` and `almighty-gm-host-update.timer` from the same place to
   `/etc/systemd/system/` and check the host folder in `WorkingDirectory` and `ReadWritePaths`. The update unit writes
   the host folder; the host's own unit stays read-only.
2. `systemctl daemon-reload && systemctl enable --now almighty-gm-host-update.timer`; its last run:
   `journalctl -u almighty-gm-host-update`.

Without systemd, run `npm update --omit=dev --ignore-scripts @anthropic-ai/claude-agent-sdk` in the host folder once a
day (cron) and restart the host when it reports changed packages. The timer is for the installed package; in a git
checkout, run `git checkout -- package-lock.json` before moving to the next tag, then `npm ci && npm run build`.

## Check that it works

`/almighty minds` in the server console says `host connected`. A player's first `/gm` line opens their companion mind,
which answers in chat. If the host says no box can be built, `/almighty minds` names the reason and the fix too.

Next: [size the machine](../admin/performance.md#host-size) and [set a budget](../admin/costs.md#set-a-budget).
