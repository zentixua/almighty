# Ship Almighty in a modpack

English · [Русский](../ru/install/modpacks.md)

Put Almighty in a modpack's server files, optionally on players' clients for voice and client programs, and know what
the pack cannot carry. For modpack makers.

## Before you begin

- The jar for the pack's Minecraft version and loader from the
  [releases](https://github.com/zentixua/almighty/releases) ([Requirements](README.md#requirements)). On Fabric the
  pack needs Fabric API.
- Almighty needs no other mod, and players join with an unmodified client.

## Add it as a server-side mod

Almighty runs on the server; mark it server-only so launchers do not download it for players:

| Pack format | How |
|---|---|
| packwiz | In the mod's `.pw.toml`, `side = "server"` (with a `[download]` `url` to the release jar) |
| Modrinth (`.mrpack`) | Put the jar in `server-overrides/mods/`, so only servers get it |
| CurseForge | Put the jar in the server pack's `mods/` only |

The jar's own metadata loads on both sides: a client with it joins servers without Almighty, and a server with it
accepts clients without it.

## The client part

The same jar on a player's client adds [voice](../players/voice.md) and lets the game master run
[programs](../features/client-programs.md) in that player's game. To offer it, ship the jar on
the client side too (packwiz `side = "both"`, or `overrides/mods/` in a `.mrpack`); players without it lose nothing.
Voice works only where the server owner has set an ElevenLabs key ([Voice](../features/voice.md)).

## What the pack does not carry

- **The GM host** and its sign-in. Each server's owner runs [the command](README.md#the-command) once in the server's
  folder; where the pack is packwiz it leaves the pack's jar alone. Until then players are told the game master is away.
- **Secrets.** Never ship `config/almighty/` from your own test server: it holds agents' tokens, signed-in apps and the
  voice key. The mod writes a fresh one on first start. Ship only `config/almighty-common.toml` if you want other
  defaults ([Configuration](../reference/configuration.md)).
- **Each server's rights.** Owners and roles belong to the server that runs the pack ([How permissions
  work](../admin/permissions.md)).

Mods in the pack can tell the game master how to use them with notes and effect tables, without depending on Almighty
([For mod authors](../develop/mod-authors.md)).

## Licence

Almighty is licensed [GPL-3.0-only](https://github.com/zentixua/almighty/blob/main/LICENSE). You may ship the jar in a
pack; keep its licence and its source available, which the public repository already does for an
unmodified release. A modified jar must be shared under the same licence with its source.

## Check that it works

Start a server from the pack: its console prints "Almighty ready". A client from the pack without the client jar joins
it.

See also: [Requirements](README.md) · [Install on a dedicated server](server.md) · [Voice](../features/voice.md) ·
[FAQ](../help/faq.md)
