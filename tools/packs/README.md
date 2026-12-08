# Resource pack check (E6.6)

A real protocol client (mineflayer, 1.21.1) against a dedicated server with Almighty: it logs in on the game port,
gets vanilla's pack push, downloads the pack from the URL it names and checks the SHA-1, and logs every pop.
GameTest cannot do this (no network client), so it is the manual check behind `GmPacksGameTests`.

1. A dedicated 1.21.1 NeoForge server (`java -jar neoforge-<version>-installer.jar --installServer`) with the node's jar
   in `mods/`, `server-ip=127.0.0.1`, `online-mode=false`, and `config/almighty/policy.toml` with `preset = "private"`
   and `[agents.gm] ceiling = "owner"` (packs are an admin's right; a fresh install's agent acts as a member).
   Start it with stdin from `/dev/null` (`./run.sh nogui < /dev/null`): a closed stdin pipe makes NeoForge's console
   read stray bytes (contributing/design/resource-pack-hosting.md).
2. `npm ci` in `tools/live` (mineflayer), or set `MINEFLAYER` to a mineflayer module.
3. Add a pack for everyone through the bridge (`uv run mcp/almighty.py call pack '{"action": "add", "name": "check",
   "players": "all", "files": {"pack.mcmeta": "{\"pack\":{\"pack_format\":34,\"description\":\"check\"}}"}}'`).
4. `node tools/packs/client.js 127.0.0.1 <port> PackTester 8000`: an `add_resource_pack` line with a game-port URL,
   then `download: 200, matches: true`. Run it again: the push comes again (vanilla re-sends nothing on reconnect).
5. With the client connected, `undo {change}` of step 3: a `remove_resource_pack` line.

Result on 02.12.2026 (1.21.1 NeoForge 21.1.264, loopback): push with `http://127.0.0.1:25671/pack/<sha1>.zip`, download
200, SHA-1 match; the same on reconnect; the undo restored `packs.json` and the client got the pop; `GET`/`HEAD` 200,
a traversal path handed to vanilla (closed, nothing served).
