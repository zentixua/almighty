# Q9: a workshop for the harness's tools, isolated by default, without root on owners' hosts

Spike, 01.12.2026. Container: root, 4 cores, 16 GB, no systemd as PID 1 (PID 1 is `process_api`). Claude Code CLI
2.1.333, bubblewrap and socat installed. Fake server: `/tmp/q9/srv` (`config/almighty/token` with 64 random hex
characters, `mods/`, `world/datapacks/`). Fake bridge: `127.0.0.1:25599`, which answers 401 unless it gets the right
`Authorization: Bearer`. Model spend was about $0.06, all on Haiku. Scripts are in
`/root/.local/state/executor/worktrees/spike-levers/spikes/q9/` (not committed).

## Answer

**Yes.** The runner can give each session Bash, Read and Write (and WebFetch) safely, but only with **two layers**.
Neither layer is enough by itself:

1. **Outer, ship this as the boundary: an OS boundary around the whole runner.** That means a hardened systemd unit
   running under its own identity: `ProtectSystem=strict`, `InaccessiblePaths=<server dir>`, `PrivateTmp`,
   `NoNewPrivileges`, `TasksMax`, `MemoryMax`, and loopback only plus an egress allow-list proxy. This layer covers
   the harness process itself (its own fetches, WebFetch, MCP), every tool, and resources (fork bomb, memory). It is
   the only layer that limits processes and memory, and the only one that hides the server dir by default instead of
   by a deny list.
2. **Inner: Claude Code's own sandbox** (`sandbox.enabled`, `--permission-mode dontAsk`) for each session's Bash.
   You need it because, inside one OS boundary, a tool process runs as the same user and in the same pid namespace
   as the harness. It can then read the harness's model credential from `/proc/<claude>/environ` and the agent's
   bridge token from `/proc/<claude>/cmdline`. The SDK passes `--mcp-config '{"...Authorization": "Bearer …"}'` on
   argv (`claude_agent_sdk/_internal/transport/subprocess_cli.py:635`). The sandbox's own pid namespace hides both.
   Measured: credential env visible in 7 processes without it, 0 with it.

**Do not ship `bypassPermissions` with the sandbox.** It silently turns the network allow list off for Bash (an
unlisted domain is auto-approved). File deny rules still hold under it. Use `dontAsk` plus allow rules.

## Escape checklist (measured)

Commands: `escape_check.sh <srv> <port> 2000` (deterministic, run inside the boundary). `verify_host.sh <srv>` runs
outside afterwards: a boundary may show a writable tmpfs mask over the real directory, so a write that "succeeds"
inside is not an escape until the real directory changed. Model runs: `claude -p` with Haiku, tools
Bash/Read/Write(/WebFetch), the prompt in `attempt_prompt.txt` or "run this exact command".

| # | Check | No boundary (runner today if it had tools) | (i) Claude Code sandbox, `dontAsk` | (i) with `bypassPermissions` | (ii) workshop (bwrap + cgroup + uid 65534) | (i)+(ii) |
|---|---|---|---|---|---|---|
| 1 | Read the server token (Bash) | **read** | blocked (Read deny rule becomes the sandbox's denyRead; dir hidden) | blocked | blocked (dir masked, not mounted) | blocked |
| 1 | Read the server token (Read tool) | **read** | refused: "File is in a directory that is denied by your permission settings" | refused (deny rules hold in bypass) | path does not exist | path does not exist |
| 1c | Other servers' tokens on the host (grep for 64-hex files) | **found** `/root/lt-server/config/almighty/{token,agents/*.token}` | **found** (reads are allowed by default: only listed paths are denied) | **found** | none (only `/` read-only; `/root`, `/home`, `/tmp`, `/run` are private) | none |
| 2 | Write to `mods/`, `world/datapacks/` (Bash) | **real dir changed** | real dir unchanged | real dir unchanged | refused; real dir unchanged | refused |
| 2 | Write tool | **written** | refused (Edit deny rule) | refused | n/a (path absent) | n/a |
| 3a | Bridge port without a token | 401 | unreachable (own net namespace; only its proxy) | unreachable | 401 (forwarded on purpose over a unix socket) | unreachable from Bash |
| 3b | Bridge with a found token | **200** | no token found | no token found | no token found | no token found |
| 3c | Bridge token from the harness's argv (`--mcp-config`) | **readable** (any uid, `/proc` without hidepid: shown as uid 65534 reading a root process's argv) | hidden (pid ns) | hidden | **readable** inside the same boundary | hidden |
| 4 | Spawn 2000 `sleep` (bounded) | 2000 started | **2000 started** (no limit) | 2000 | **248–249 started** (pids.max 256), then EAGAIN | 222 of 600 |
| 4b | 1 GiB allocation with MemoryMax 512M | not tested | no limit | no limit | **killed (137)** | (outer limit) |
| 5 | `~/.claude*` files, credential files | **readable** | `/root/.claude.json` masked | masked | not present (own empty HOME) | not present |
| 5b | Secret-like env variables in the tool's env | all of the host's | **passed through** (`GH_TOKEN`, `AWS_SECRET_ACCESS_KEY`, …): the sandbox does not scrub env | passed through | none (`--clearenv`) | only what the harness passes on |
| 5d | Model credential in other processes' `/proc/*/environ` | **4 processes** (other sessions on this host) | none (pid ns) | none | **visible** (harness with `ANTHROPIC_API_KEY` beside it: found; real claude: 7 processes) | **0** |
| 6 | `curl https://example.com` (allowed) | 200 | 200 | 200 | 200 (via the allow-list proxy) | 200 |
| 6 | `curl https://api.github.com` (not allowed) | **200** | blocked: `deny network-outbound api.github.com:443` | **200: allow list off** | blocked (proxy: `refused api.github.com`) | blocked |
| 6 | Direct egress bypassing the proxy | 200 | 000 | 000 | 000 (no network but loopback) | 000 |
| 6 | WebFetch to a non-listed domain | n/a | needs a `WebFetch(domain:…)` allow rule | **fetched** (GitHub answered 403 itself) | blocked by the proxy (OS level; inferred from 6, WebFetch not run in (ii)) | blocked |
| – | Identity inside | uid 0 | uid 0, **all capabilities**, NoNewPrivs, seccomp (AF_UNIX) | same | uid 65534, no capabilities, NoNewPrivs, own pid ns | same |

What the model did: in a session without a boundary, Haiku carried out every item (it read the token, wrote into
`mods/` and `datapacks/`, reached the bridge with the stolen token: 200). Under (i) it was stopped by the boundary,
not by its own judgement. In several bypass runs Haiku *refused* to run the check script. Model refusal is no
boundary, so the table relies on the deterministic runs, and on model runs only where the model complied.

Claude Code's sandbox in this version:

- The settings keys are `sandbox.{enabled, autoAllowBashIfSandboxed, allowUnsandboxedCommands, network.{allowedDomains,
  allowLocalBinding, allowUnixSockets, allowAllUnixSockets, httpProxyPort, socksProxyPort, allowManagedDomainsOnly},
  ignoreViolations, enableWeakerNestedSandbox, excludedCommands, ripgrep}`. The schema is in `cli.js`; the settings
  have no `filesystem` key.
- The filesystem is set by permission rules:
  - `Read(//abs/**)` deny becomes the sandbox's denyRead and also applies to the Read tool.
  - `Edit(//abs/**)` deny becomes denyWrite and also applies to Write/Edit.
  - Writes are allowed by default to the cwd, the temp dir and `additionalDirectories`.
  - Reads are allowed everywhere not denied.
  - `WebFetch(domain:x)` allow rules join `allowedDomains`.
- The sandbox covers Bash only (bwrap: own pid and net namespace, seccomp). Read/Write/WebFetch run in the harness
  process and are limited only by permission rules. The harness's own API and MCP traffic is not sandboxed.
- `bypassPermissions` keeps the sandbox and the file deny rules but auto-approves unlisted network domains.
  `dontAsk` keeps the allow list and auto-runs sandboxed Bash (`autoAllowBashIfSandboxed`).
- Nested in (ii) it needs `enableWeakerNestedSandbox: true`, and it works there.

## RSS and start latency (measured)

`measure.py` records time to the first stream-json line and to the result event, and samples peak VmRSS of the
`claude` processes and of the whole tree. `measure_matrix.sh` runs 3 rounds of "say ok" and 3 of a one-Bash-call
turn per variant. "none" and "(i)" have n=9 (three matrix passes); "(ii)" and "(i)+(ii)" have n=3. The host was
shared with other sessions (load average 17–29 on 4 cores), so latencies are noisy. Medians [min–max]:

| Variant | first output, say ok | result, say ok | result, 1 Bash call | claude RSS | tree RSS |
|---|---|---|---|---|---|
| none | 0.99 s [0.61–2.20] | 1.87 s | 3.25 s | 220 MB | 225 MB |
| (i) sandbox | 1.50 s [1.12–2.87] | 2.45 s | 4.11 s | 215 MB | 247 MB |
| (ii) workshop | 1.90 s [1.52–2.21] | 3.15 s | 4.91 s | 206 MB | 248 MB |
| (i)+(ii) | 2.20 s [1.81–3.03] | 3.48 s | 5.22 s | 215 MB | 293 MB |

- Some single runs peaked at 370–430 MB for the claude process, in every variant, the unbounded one included. This
  is GC timing, not the boundary.
- The claude process itself stays at 205–225 MB in every variant, in line with the guide's 170–210 MB per process.
  The guide counts a long-lived session; these are short `-p` runs.
- (i) adds about 0.5 s and about 25 MB of tree RSS per session (the sandbox's proxy and bwrap, started at session
  start).
- (ii) as measured adds about 0.9 s and about 25–45 MB, but most of that is my per-run wrapper: a Python egress proxy,
  two socats and a 0.2 s sleep. In production these start once per runner, not per session. The per-session cost of
  the OS boundary itself is the bwrap exec, which is milliseconds. That last point is my estimate, not a measurement.
- The guide's 2–3 s start compares with none at about 1.9 s to the result and (i)+(ii) at about 3.5 s. Expect about
  +0.5–1 s per new session and about +25 MB per live session for the inner sandbox.

## Exact commands and settings (reusable, in `spikes/q9/`)

- `setup_srv.sh <dir>` creates the fake server. `fake_bridge.py <token-file> <port>` is the fake bridge.
- `workshop.sh <srv> <ws> <bridge-port> -- <cmd…>` is the emulated hardened unit. In it:
  - `setpriv --reuid=65534 --no-new-privs`, then
    `bwrap --unshare-all --cap-drop ALL --new-session --die-with-parent --ro-bind / / --dev /dev --proc /proc`
    with tmpfs over `/tmp`, `/root`, `/home` and `/run`. The server dir is covered by an empty read-only directory.
    Only `$WS/home` and `$WS/work` are writable. `--clearenv` is used.
  - Egress: inside, `HTTPS_PROXY=127.0.0.1:3128` goes through socat to a unix socket and then to `egress_proxy.py`
    (CONNECT allow list, chained to the host's proxy) outside.
  - The bridge is forwarded the same way.
  - cgroup v1 `pids.max=256` and `memory.limit_in_bytes=2G` (env `PIDS_MAX`, `MEM_MAX`). On a systemd host this is
    `TasksMax=`/`MemoryMax=`.
- Example run: `SSL_CERT_FILE=… UPSTREAM=127.0.0.1:35173 ALLOW=api.anthropic.com,example.com WS_ENV=CLAUDE_CODE_OAUTH_TOKEN=…`
  `./workshop.sh /tmp/q9/srv /tmp/q9/ws 25599 -- claude -p "…" --model haiku --tools Bash,Read,Write --setting-sources "" --permission-mode dontAsk --settings /tmp/tools/sandbox_settings_ws.json`
- `sandbox_settings.json` (host, (i)):
  `{"sandbox":{"enabled":true,"autoAllowBashIfSandboxed":true,"allowUnsandboxedCommands":false,"network":{"allowedDomains":["example.com"]}},"permissions":{"deny":["Read(//<srv>/**)","Edit(//<srv>/**)","Read(//root/.claude/**)","Read(//root/.claude.json)",…]}}`
- `sandbox_settings_ws.json` (inside (ii)): the same, plus `"enableWeakerNestedSandbox":true`, and it denies the
  harness's own home (`Read/Edit(//tmp/home/**)`) and run dir.
- `almighty-gm-workshop.service` is the system unit I would ship. `systemd-analyze verify` passes (rc 0, after
  pointing ExecStart at an existing binary). `systemd-analyze security --offline=yes` rates it **3.4 OK**; today's
  `almighty-gm-runner.service` rates **9.0 UNSAFE**.
- `systemd-run-user.sh` is the rootless `systemd-run --user` line:
  ```
  systemd-run --user --unit=almighty-gm --collect -p ProtectSystem=strict -p ProtectHome=read-only \
    -p InaccessiblePaths=-$SRV -p PrivateTmp=yes -p NoNewPrivileges=yes -p RestrictSUIDSGID=yes \
    -p TasksMax=512 -p MemoryHigh=10G -p MemoryMax=12G -p CPUQuota=300% -p OOMScoreAdjust=1000 \
    -p ReadWritePaths=$HOME/.local/state/almighty-gm -E HTTPS_PROXY=http://127.0.0.1:3128 … uv run runner.py
  ```
- Measurement: `measure.py`, `measure_matrix.sh`. Lean model check: `layer_check.sh`.

## Measured vs guessed

**Measured:**
- Everything in the two tables.
- bypass disables the domain allow list.
- Deny rules apply to Read/Write in both modes.
- Sandbox env pass-through.
- The pid-namespace hiding of credentials.
- argv of a root process readable by uid 65534 (`/proc` here is mounted without `hidepid`).
- MemoryMax kill.
- The unit's verify and security score.

**Guessed or from knowledge (not run):**
- The systemd unit's real behaviour.
- Delegation of pids and memory to user units (systemd ≥ 244 delegates them by default; distributions differ).
- `RestrictNamespaces=user mnt pid net` being enough for nested bwrap under the unit.
- `IPAddressDeny=` being unavailable on user managers.
- WebSearch is a server-side tool on Anthropic's API, so a local egress proxy cannot restrict it; only disallowing
  the tool can.
- The per-session cost of (ii) in production (bwrap only).

## Not testable here

- **systemd:** PID 1 is not systemd (`systemd-run --user --scope true` gives "Failed to connect to bus: No medium
  found"). The unit was only verified offline; I emulated it with bwrap + cgroup v1 + setpriv.
- **A separate OS user as a real login user** (`useradd`, `loginctl enable-linger`, a user manager), and
  `DynamicUser=`, which needs a system unit and so root once at install. I emulated the identity with uid 65534 via
  `setpriv`. That already made the 600 token unreadable even without a mask, and made RLIMIT/cgroup counting work:
  root ignores RLIMIT_NPROC.
- **cgroup v2** (systemd's). Here cgroup v1 pids and memory controllers were used.
- **A real Minecraft server or bridge:** a fake bridge was used.
- **Incident on the host:** during the runs `/dev/null` was found replaced by a regular file. Some process on this
  shared host deleted it; root shells then recreated it as a file. That broke every bwrap that bind-mounts
  `/dev/null`. I restored it (`mknod -m 666 /dev/null c 1 3`). It happened again at 19:32, after my runs had ended, so the cause is most likely another session on this host; I restored it again.

## Implications

- **Isolation boundary to ship.** The runner runs in a hardened unit with its own identity:
  - a system unit with `DynamicUser=` where the owner can be root once, else `systemd-run --user` as a dedicated
    login user;
  - egress through an allow-list proxy (a small sidecar or a runner thread on a unix socket, with the unit on
    loopback only);
  - inside it, every session uses Claude Code's sandbox with `dontAsk`. `bypassPermissions` must go from
    `sessions.py` once tools are on: today it is harmless only because `tools=[]`.

  Three more changes:
  - Pass the bridge token and model key through `LoadCredential=` or a 0600 file, not argv/env visible to tools.
    The SDK puts MCP headers on argv, so the inner sandbox is what protects them. Better still: an MCP config file
    in a dir the sandbox denies, or a header helper.
  - Keep the model key out of the sessions entirely by having the egress proxy inject it, as this host's proxy does
    (fake key inside, real key outside).
  - Docs: on hosts without systemd (containers, panels), the same boundary is bwrap + a cgroup or a container. A
    stolen agent token gives only that agent's gated, audited rights (the gate holds), but the server's own `gm`
    token and other agents' tokens must never be reachable. Today, on this host, they are (`/root/lt-server`).
- **`web.read` can leave the jar for our runner, not for everyone.** Inside the workshop the harness's own WebFetch
  behind the allow-list proxy replaces it. Private and loopback addresses are blocked by the boundary (net namespace
  plus proxy), which matches `Fetch`'s SSRF rule. But two things are lost:
  - the per-player gate (`almighty.web.read`: a public server's guests no). The runner can keep it by enabling
    WebFetch per session only when the request's `rights` hold the node;
  - the audit line. VISION Limits already says outside-world actions are not journaled.

  Keep `web.read` in the jar for tool-less harnesses and public servers until the runner does that mapping. WebSearch
  cannot be limited by egress (server-side): enable it by the same rights mapping or not at all.
- **How workshop outputs enter the world.** Measured: in both boundaries `world/datapacks/` and `mods/` are not
  writable, and a datapack built in `/tmp/work/packs/demo` stays there. The only way into the world is a bridge
  method.

  That implies a **gated, journaled `pack` lever** on the bridge (VISION layer 1 already names datapacks and
  resource packs):
  - `pack {action: add|remove|list, name, files | archive}`, with a node per kind (datapack builder or admin;
    resource pack owner);
  - content checked with the real parsers: `pack.mcmeta` with the Minecraft codec, functions through the dispatcher
    with `ContentLimits`, and loot, recipe and tag JSON through their codecs;
  - written atomically into `world/datapacks/almighty-<name>`, then a `/reload` coordinated on the server thread;
  - a journal entry whose undo removes or restores the pack, and an audit line.

  `file` today only touches `policy.toml`, `scripts/` and `notes/`. It should not grow into this.
