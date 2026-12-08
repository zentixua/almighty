# Single-player and LAN

English · [Русский](../ru/install/single-player.md)

Try Almighty in a single-player or LAN world on your own computer, with an agent app on the same computer. For a
server other people join, [install it on a dedicated server](server.md).

## Turn the bridge on

The bridge starts only on a dedicated server unless you ask for it:

1. Put the jar for your version into the `mods/` folder of the game instance (the same jar as on a server).
2. Start the game once and open any world, so `config/almighty-common.toml` is written, then leave the world.
3. In that file set `integrated = true` under `[bridge]`.
4. Open the world again. The bridge listens on `127.0.0.1:25650` of your computer.

## Limits

- The bridge listens on loopback only: with another `bridge.host` it does not start in such a world, so friends on
  your LAN cannot connect agents to it.
- Resource packs the game master makes are not served from a single-player or LAN world (`packs.host` works on a
  dedicated server only).
- Everything else works as on a server: sign-in with a code, rights, undo. Approve the sign-in in chat with
  `/almighty approve <code>`, which needs commands allowed in that world.

Next: [connect your agent](../guide/getting-started.md#2-tell-your-agent-to-connect).
