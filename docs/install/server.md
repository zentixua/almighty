# Install on a dedicated server

English · [Русский](../ru/install/server.md)

Put Almighty on a Minecraft server that runs NeoForge or Fabric, start it and check the bridge is up. This page is
for the server owner.

## Before you begin

- A dedicated server you can stop, start and copy files to, with the loader and Java for your version
  ([requirements](README.md#requirements)).
- The jar for that Minecraft version and loader, from the [releases](https://github.com/zentixua/almighty/releases).

## NeoForge

1. Stop the server.
2. Put `almighty-<version>+<minecraft>-neoforge.jar` into the server's `mods/` folder.
3. Start the server.

## Fabric

1. Stop the server.
2. Put `almighty-<version>+<minecraft>-fabric.jar` and [Fabric API](https://modrinth.com/mod/fabric-api) for the
   same Minecraft version (at least the one in the [requirements](README.md#requirements)) into `mods/`.
3. Start the server.

## Hosting panels

On Crafty, Pterodactyl, Pelican and similar panels, upload the jar with the panel's file manager into the server's
`mods/` folder, then restart the server from the panel. The panel's console is the server console: the "Almighty
ready" line appears there, and commands typed there count as the console's. How an agent reaches a bridge inside a
panel: [Hosting and remote access](../admin/hosting.md).

## The first start

Players install nothing. When the server is ready, the console says:

```text
Almighty ready - tell your AI agent: "connect to my Minecraft server at http://127.0.0.1:25650/mcp" (all ways: /almighty connect)
```

The first start writes `config/almighty-common.toml` ([settings](../reference/configuration.md)) and
`config/almighty/policy.toml` ([permissions](../admin/permissions.md)). A fresh install is a friends' server: every
verified player may talk to the game master, and on its own it acts as an ordinary member would.

## Check that it works

Type `/almighty connect` in the server console: it prints the bridge's MCP address and how to add it in each agent app.
If the console has no "Almighty ready" line, see
[Troubleshooting](../help/troubleshooting.md#installing-and-connecting).

Next: [connect your agent](../guide/getting-started.md#2-tell-your-agent-to-connect).
