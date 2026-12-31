---
paths:
  - "src/main/java/ua/zentix/almighty/mcp/**"
  - "src/main/java/ua/zentix/almighty/bridge/**"
  - "src/main/java/ua/zentix/almighty/Api*.java"
  - "src/main/resources/assets/almighty/mcp/**"
  - "mcp/almighty.py"
  - "src/test/java/ua/zentix/almighty/mcp/**"
  - "src/test/resources/mcp/**"
---

# Bridge and MCP

Every transport calls `Dispatch.invoke`, the one choke point for the gate, deny list, pause and audit; the `Caller`
comes from the request, never from parameters. Parse parameters on the bridge thread; touch the world only on the
server thread (`GmServer.onMain` or a job). Details: [bridge-and-mcp.md](../../contributing/architecture/bridge-and-mcp.md)
(with the method list) and [core.md](../../contributing/architecture/core.md). Before adding a tool, consider a script or rule;
`docs/reference/tools.md` is generated from `tools.json` (`scripts/gen_tools_md.py`).

## Pitfalls

- MCP (`mcp/`): `POST /mcp` on the bridge port, hand-written on the bridge's `HttpServer` (the Java SDK's modern
  server rejects legacy `initialize` and needs a servlet container). Both eras on one endpoint without sessions:
  legacy `initialize` (Codex CLI 0.172: 2025-06-18; Claude Code channels need it) and modern 2026-07-28 (Claude
  Code 2.1.332 probes `server/discover` first and stays modern). Modern headers must match the body (400, -32020);
  unknown versions 400, -32022. `McpProtocolTest` replays requests recorded from both clients
  (`src/test/resources/mcp/`); re-record with a new client release. Tool argument checks live in `Tools.route`, a method's in
  its row of `policy/Methods` (a new parameter goes there and into `docs/develop/methods.md`, by the same name as the tool's); tool errors are `isError` results, not protocol errors.
  Instructions: the base's core (`Base.core()`), then the notes; its first 250 characters say what the server is, that its tools are the way to the game and that rights come only from
  the server (Codex lists a deferred server by those; Claude Code's tool search starts from them), notes one line
  each, under 3,000 characters (Claude Code cuts at 4,096). No shipped text withholds an action by its kind
  (`NotesTest.noShippedTextWithholdsByKind`); tool annotations match `Methods.readOnly` (`ToolsTest.annotationsMatchReadOnly`). Results: a plain summary line (`mcp/Brief`) before compact JSON within the method's budget (`mcp/ResultBudget`: a
  cut keeps the shape and names the call for the rest; never pretty-print); `status`/`job` concise unless `detail`; a 202
  `pending` is an ordinary result; refusals carry their fields. No `structuredContent`: Codex then shows the model
  only that and drops text and images. `?profile=compact` (5 tools: status, events, view, act, file), `?images=false` and `?worker=<name>` per URL; `[agents.<name>] profile, images` in `policy.toml` are
  that agent's defaults (the URL overrides them); `allow_from` (IP addresses or CIDR ranges, `policy/AddressRange`) is
  where its token is accepted (`Bridge.authenticate`: 403 `not_allowed_from`, counted as a failed attempt).
- The bridge grants operator level 4 and, with scripts (`scripts.enabled`, default true), arbitrary code in the
  server JVM as its OS user (files, processes). Listen only on loopback or a host-only network (`bridge.host`).
- Cloud bridge-server tests use loopback (`server-ip=127.0.0.1`, no LAN announcement).
