---
name: trial-server
description: Run a real dedicated server with the Almighty bridge and call it, e.g. to check a change GameTest cannot reach (the nested Groovy jar, the bridge, MCP clients).
---

# Trial server

GameTest has no bridge and does not load the nested Groovy jar the way a dedicated server does. Use a trial server
after build changes, bridge or MCP changes, or to see a change work for real.

## From Gradle (quick)

1. `./gradlew :1.21.1-neoforge:runServer` (directory `run/1.21.1-neoforge/server`). The first run needs `eula.txt`
   (`eula=true`) and `server.properties` with `server-ip=127.0.0.1` (cloud runs stay on loopback, no LAN announcement).
2. Call it: `ALMIGHTY_TOKEN_FILE=run/1.21.1-neoforge/server/config/almighty/token uv run mcp/almighty.py call status`.

## From the installer (the nested Groovy jar)

Gradle runs put Groovy on `additionalRuntimeClasspath` on 1.21.1, so they do not test the jar-in-jar. After build changes:

1. `./gradlew :1.21.1-neoforge:build`.
2. In a directory under `run/`: `java -jar neoforge-<version>-installer.jar --installServer`.
3. Put the node's jar from `versions/1.21.1-neoforge/build/libs` into `mods/`, set `server-ip=127.0.0.1`, accept the EULA,
   start the server.
4. Call `script` through `mcp/almighty.py call script '{"code": "1 + 1"}'` with that server's token.

Stop the server when done; nothing in `run/` is committed.

## With the GM host and bot players

`tools/live` (README) prepares and starts such a server outside Gradle (`server.py prepare|start|stop`), logs in
mineflayer players and runs the real host against it: `drive.py smoke` sends one `/gm` line and checks the reply and
the host's ack. It uses real models, so it costs money.
