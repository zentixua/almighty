# Resource pack hosting on the game port (spike E6.5, 2026-12-02)

Question (ADR-8, review I9): can the mod serve resource packs on the game port itself, so an owner whose host exposes
only that port needs nothing else? It has to work on NeoForge and Fabric, on 1.21.1 and 26.x. If it cannot, the
fallbacks are a separate read-only port or an owner URL.

**Answer: yes, on all five nodes.** A real protocol client got vanilla's pack push with a game-port URL, downloaded the
pack and the SHA-1 matched. Logins, the status ping and the legacy ping work unchanged. The server tick did not move
measurably, even while 3 GB of packs were being served. Recommendation: make the game port the default, with no
mixin. Keep an owner URL as the setting for setups where players do not reach the game server directly (proxies,
Minecraft-only tunnels).

Throwaway code: branch `spike-e6.5-packs` (never merged), `J/spike/GamePortPacks.java`, client scripts in
`tools/spikes/e6.5/`.

## How it works

- **Prior art.** Polymer's AutoHost (Fabric) does the same: `autohost/impl/netty/ProtocolSwitcher` reads the first two
  bytes of a connection. For `GE` (and other methods) it clears the pipeline and installs Netty's `HttpServerCodec`; it
  hooks the pipeline with a mixin (`autohost/mixin/ConnectionMixin`). Polymer also has a standalone web server
  provider, the separate-port fallback.
- **The hook, without a mixin.** After start, a handler is added to the pipeline of each listening TCP channel in
  `ServerConnectionListener.channels`, before Netty's `ServerBootstrapAcceptor`. The field has the same Mojang name and
  type on 1.21.1 and 26.x, and in-memory LAN channels are skipped. For each accepted connection that handler appends a
  sniffer. Vanilla's `ChannelInitializer` runs at registration and appends its own handlers after it, so the sniffer is
  always first. No loader event exists for this, and a pipeline hook needs no mixin.
- **The sniff.** A connection whose first bytes are `GET ` is HTTP. Nothing in Minecraft starts that way:
  - a frame starts with a VarInt length followed by packet id 0, so its second byte is never `E`;
  - the legacy ping starts with `0xFE`.

  Anything else gets its bytes back in one buffer, and the sniffer removes itself. `POST` and other methods are not
  sniffed: vanilla reads them as a broken frame and closes the connection.
- **HTTP.**
  - Only `GET /pack/<40 hex>.zip` is served, from `<world>/almighty/packs/`. Everything else gets 404, a request head
    over 8 KB gets 431, and every response is `Connection: close`.
  - The file goes out as a zero-copy `DefaultFileRegion`. The sniffer is the first handler, so no encoder sits between
    it and the socket.
  - Vanilla's 30 s read timeout is removed for HTTP connections, because it would cut a long download. A 10 s deadline
    for the request head replaces it.
  - Netty's HTTP codec is not used: 1.21.1 ships no `netty-codec-http` (26.x does). The request line is three plain
    tokens.
- **A URL each player can reach.** The sniffer also decodes the connection's handshake with vanilla's own
  `ClientIntentionPacket.STREAM_CODEC`, taking the host and port the player typed (after SRV resolution). It keeps them
  by remote address. A push then names `http://<that host>:<that port>/pack/<sha1>.zip`. One server gave two
  clients two different, correct URLs (`127.0.0.1:25621` and `localhost:25621`). The server never has to know its
  public name. This also removes Q2b's open point that `bridge.public_url` or an owner host is needed off loopback.

## Results

These are loopback runs on a shared 4-core host. Load average was 3–4, with another lane's load test running beside
them.

| Node | GET 200 / 404 / traversal 404 | 50 MB pack, SHA-1 | Status ping, legacy ping | Client login + push + download |
|---|---|---|---|---|
| 1.21.1 NeoForge (installed dedicated server, epoll and NIO) | yes | yes, 0.43–1.1 GB/s | yes | yes (mineflayer 4.39, two clients, two handshake hosts) |
| 26.1.2 NeoForge (dev server) | yes | yes | yes | yes |
| 26.1.2 Fabric (dev server) | yes | yes | yes | yes |
| 26.3 NeoForge (dev server) | yes | yes | yes | not run: mineflayer has no 26.3 protocol yet; the push code is the same record |
| 26.3 Fabric (dev server) | yes | yes | yes | as 26.3 NeoForge |

- **Cost per connection.** The sniff plus the handshake decode took 53 µs on average on a Netty IO thread, never the
  server thread (200 status pings). The first connections after start took about 380 µs each (cold).
- **Server tick while serving** (1.21.1, one player online, 20 parallel downloads, three bursts = 60 × 50 MB). For
  comparison, the same burst was run from a separate Python HTTP server on the same host:

  | Run | Game port: 3 GB in | Game port: tick p95 | Separate server: 3 GB in | Separate server: tick p95 |
  |---|---|---|---|---|
  | 1 | 1.9 s | 14.8 ms | 3.4 s | 5.9 ms |
  | 2 | 1.6 s | 3.7 ms | 2.1 s | 7.0 ms |

  The idle baseline was 18.7 ms p95. So there was no difference beyond the host's noise. Zero-copy sends barely touch
  the CPU.
- **Abuse bounds.**
  - A request head that never ends is closed after 10 s.
  - A partial Minecraft handshake is still closed by vanilla's 30 s timeout: the sniffer holds at most 300 bytes, and
    the timeout handler stays in place for Minecraft connections.
  - An oversized head gets 431.
  - **Gap:** once the head is read there is no timeout left. Vanilla's read timeout was removed and the head
    deadline is cancelled, so a client that requests a pack and then stops reading holds a socket, the file
    descriptor and a vanilla `Connection` until it goes away. E6.6 needs a write-progress timeout (for example, close
    after 30 s without a completed write chunk) besides the download caps.
- **Vanilla client** (from Q2b, by source reading): it accepts plain `http`, packs up to 250 MB, and decline means a
  disconnect for a required pack. Nothing is re-sent on reconnect, so E6.6 must push again on join.

## Limits found

- **Proxies and tunnels.** Behind Velocity or BungeeCord, players connect to the proxy, and the handshake host is
  the proxy's. An HTTP request to that address reaches the proxy, not this server. The same applies to
  Minecraft-only tunnels and DDoS shields (TCPShield-like services, playit-style tunnels): they forward the Minecraft
  protocol only. Such owners need the owner-URL setting, or a separate port the proxy host forwards.
  The client's resource pack status (`FAILED_DOWNLOAD`) is the signal to tell the owner which setup they have. E6.6
  should report it in the push result and on the owner's line.
- **Other mods first in the pipeline.** A mod that adds its own first handler would see the bytes before the
  sniffer: a PROXY-protocol mod (HAProxy headers before any data) or another autohost. The PROXY header case still
  works if that mod strips the header before the sniffer. **Polymer AutoHost conflicts today.** The spike's sniffer
  answers every `GET` that is not one of its packs with 404 and closes the connection, so if it runs first,
  Polymer's `/eu.pb4.polymer.autohost/` downloads break. If Polymer runs first, it takes every `GE…` connection, so
  ours are never seen. E6.6 must pass a `GET` for any other path on unchanged (its bytes handed on, as for
  Minecraft) and test with Polymer installed on Fabric. Neither case was run here.
- **Bedrock (Geyser):** not covered. Bedrock packs are a separate `.mcpack` the owner installs in Geyser.
- **No TLS** on this path (the vanilla client does not need it). The content is public: it is sent to every player
  the push targets, and the name is the SHA-1 the client checks.
- **No per-address download limit** in the spike. With zero-copy sends, the cost of many downloaders is file
  descriptors, not CPU. E6.6 should cap concurrent downloads per address (for example 4) and in all (for example 64).

## An observation outside the spike

On a NeoForge 1.21.1 server whose stdin was a FIFO whose writer had exited, the console started executing the
50 MB pack's bytes as commands as soon as packs were served. The 60 s watchdog stopped the server.
NeoForge's `TerminalHandler` keeps reading after EOF ("continue reading after EOT"), and the console evidently read a
file that took the closed stdin's descriptor. With stdin from `/dev/null` (as systemd starts it) nothing of the
kind happened over 3 GB served, on NeoForge or Fabric. This comes from the test setup and NeoForge's console, and any
file the JVM opens would do the same. Do not start test servers with a stdin pipe that can close.

## Recommendation for E6.6

1. **Default host: the game port**, with the pipeline hook above (no mixin; the reason is in the class comment).
   Serve `GET /pack/<sha1>.zip` only, from the hash-named pack store. Apply the bounds above plus per-address and
   total download caps, a write-progress timeout, and pass-through of any other `GET` path (Polymer). `HEAD` answers
   without a body. A missing `channels` field logs and disables hosting instead of failing server start.
2. **URL per player from their handshake.** Add an owner setting `packs.public_url` (a base URL) for proxies, tunnels
   and CDNs. A separate read-only port remains an option only for a proxy host that forwards one extra port. It is
   the least needed of the three.
3. **Push on join and on change; pop on undo.** Report the client's status (accepted, downloaded, loaded, failed),
   so a failed download names the fix (set `packs.public_url`).
