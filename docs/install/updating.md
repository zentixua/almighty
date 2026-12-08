# Update Almighty

English · [Русский](../ru/install/updating.md)

Move a server to a new release of Almighty: the mod, the GM host, the plugin and players' clients.

## Before you update

- Read the release notes on the [releases page](https://github.com/zentixua/almighty/releases), first their "Before you
  update" part. Until 1.0.0 a release may change a file without migrating it; the notes say what to do.
- Back up the world and `config/almighty/` ([files](../reference/files.md)).

## Update the mod

Stop the server, replace the jar in `mods/` with the new one for the same Minecraft version and loader, and start it.
Your settings, policy, agents and world data stay.

## Update the GM host

The host must come from the same release as the mod. With the release asset, unpack the new
`almighty-gm-host-<version>.tar.gz` over the old folder, then run `npm ci --omit=dev` in `mcp/gm/host`. With a clone,
`git fetch --tags && git checkout v<version>`, then `npm ci && npm run build`. Restart the host
(`systemctl restart almighty-gm-host`); the server hands every unanswered line back to it, and each mind resumes its
session.

## Update the plugin

The Almighty plugin comes from the repository's marketplace. In Claude Code, `claude plugin marketplace update
almighty` fetches its latest version; restart your sessions afterwards. Other apps: reinstall it the way you installed
it ([the plugin](https://github.com/zentixua/almighty/blob/main/plugin/almighty/README.md)).

## Players' clients

Players who use voice replace the jar in their client's `mods/` with the new release's jar for their Minecraft version
and loader. Players without it need nothing.

See also: [Install the GM host](gm-host.md) · [Release notes](../releases/README.md)
