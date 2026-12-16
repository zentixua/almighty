# Update Almighty

English · [Русский](../ru/install/updating.md)

Move a server to a new release of Almighty: the mod, the GM host, the plugin and players' clients.

## Before you update

- Read the release notes on the [releases page](https://github.com/zentixua/almighty/releases), first their "Before you
  update" part. Alphas and betas are marked Pre-release there and are never shown as Latest: take the newest version
  at the top. Until 1.0.0 a release may change a file without migrating it; the notes say what to do.
- Back up the world, `config/almighty/` ([files](../reference/files.md)) and the GM host's `host.toml`.
- Update the mod and the GM host together: the host must come from the same release as the mod. Stop the host
  first (step 1 below), update the mod, then finish the host.

## Update the mod

Stop the server, replace the jar in `mods/` with the new release's `almighty-<version>+<minecraft>-<loader>.jar` for
the same Minecraft version and loader (remove the old jar; two Almighty jars do not load), and start it. Your settings,
policy, agents and world data stay. In single-player, do the same in the game instance's `mods/`.

## Update the GM host

1. Stop the host: `systemctl stop almighty-gm-host`.
2. With the release asset, remove the old build and unpack the new `almighty-gm-host-<version>.tar.gz` the way you
   installed it, then install its packages:

   ```sh
   rm -rf /srv/almighty/mcp/gm/host/dist /srv/almighty/plugin/almighty
   tar -xzf almighty-gm-host-<version>.tar.gz -C /srv/almighty --strip-components=1
   cd /srv/almighty/mcp/gm/host && npm ci --omit=dev
   ```

   Your `host.toml` and `host.env` stay: the archive has only `host.example.toml`. With a clone, run in
   `/srv/almighty/mcp/gm/host`: `git checkout -- package-lock.json && git fetch origin tag v<version>`, then
   `git checkout v<version> && rm -rf dist && npm ci && npm run build`.
3. Compare your `host.toml` with the new `host.example.toml` and the release notes. The host refuses a setting it does
   not know (`unknown setting "…"`), so delete the ones the release removed
   ([GM host settings](../reference/gm-host.md)).
4. If the release changed or added systemd units (`almighty-gm-host*.service`, `almighty-gm-host-update.timer`; the
   notes say so), copy them to `/etc/systemd/system/` again, check their paths as on
   [the install page](gm-host.md#run-it-as-a-service), and run `systemctl daemon-reload`. To have the host keep its
   Claude Code current, enable the update timer ([Keep Claude Code current](gm-host.md#keep-claude-code-current)).
5. Start the host: `systemctl start almighty-gm-host`. If it does not stay up, `journalctl -u almighty-gm-host -n 20`
   says why. The server hands every unanswered line back to it, and each mind resumes its session; `/almighty minds`
   in the server console says `host connected`.

## Update the plugin

The GM host carries its own copy of the plugin, updated with the host. For the apps you connect yourself: the Almighty
plugin comes from the repository's marketplace. In Claude Code, run
`claude plugin marketplace update almighty && claude plugin update almighty@almighty`, then restart your sessions.
Other apps: reinstall it the way you installed it
([the plugin](https://github.com/zentixua/almighty/blob/main/plugin/almighty/README.md)).

## Players' clients

Players who use voice replace the jar in their client's `mods/` with the new release's jar for their Minecraft version
and loader. Players without it need nothing.

See also: [Install the GM host](gm-host.md) · [Release notes](../releases/README.md)
