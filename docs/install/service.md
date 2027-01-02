# Run the host as a service

English · [Русский](../ru/install/service.md)

Run the GM host under a Linux user of its own that cannot reach the server's files, started by systemd and not by the
mod. For owners who want that separation; everyone else uses [the command](README.md#the-command).

You need root, [Node.js](https://nodejs.org) <!-- generated:host-node -->22.12<!-- /generated --> or newer, and the mod
running on the server.

1. Install the package into a folder of its own, with your mod's version:

   ```sh
   mkdir -p /srv/almighty-gm-host /etc/almighty && cd /srv/almighty-gm-host
   curl -fLO https://github.com/zentixua/almighty/releases/download/v<version>/almighty-gm-host-<version>.tgz
   npm install --prefix . --ignore-scripts ./almighty-gm-host-<version>.tgz
   cp node_modules/almighty-gm-host/host.example.toml /etc/almighty/host.toml
   cp node_modules/almighty-gm-host/*.service node_modules/almighty-gm-host/*.timer /etc/systemd/system/
   ```

2. Put `ANTHROPIC_API_KEY=…`, or `CLAUDE_CODE_OAUTH_TOKEN=…` from `claude setup-token`, into `/etc/almighty/host.env`,
   mode 600. With a key set `budget_usd_per_hour` in `/etc/almighty/host.toml`; with a token write `model = "opus"`
   under `[claude_code]` there, or minds run on Sonnet ([every key](../reference/gm-host.md)).
3. In `/etc/systemd/system/almighty-gm-host.service` check `LoadCredential` (the server's `config/almighty/token`),
   `InaccessiblePaths` (the server's folder), `CPUAffinity` and the memory limits.
4. Start it, with the timer that keeps its Claude Code current:

   ```sh
   systemctl daemon-reload && systemctl enable --now almighty-gm-host almighty-gm-host-update.timer
   ```

`journalctl -u almighty-gm-host` says `each mind runs in a box of its own`, or `NO BOXES` with the reason and the fix.

**To update,** stop the unit, repeat the `curl` and `npm install` lines with the new version, and start it. Your
settings and the minds' sessions stay. Update the mod at the same time: both must come from one release.

**To remove it:**

```sh
systemctl disable --now almighty-gm-host almighty-gm-host-update.timer
rm -r /etc/systemd/system/almighty-gm-host* && systemctl daemon-reload
```

Then delete `/srv/almighty-gm-host`, `/etc/almighty` and `/var/lib/almighty-gm-host`.

See also: [GM host settings](../reference/gm-host.md) · [The GM host](gm-host.md)
