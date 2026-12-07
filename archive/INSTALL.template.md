# Almighty 1.0.0: install and update (issue #618: GM minds with the full Claude Code toolset)

This archive is a snapshot of `main` at commit `@FULL@` of zentixua/almighty. Its directory `almighty/` holds the
repository's files that the server and the GM host need. Nothing here is a release; the steps below are the
standard path: an update ends in exactly the state a fresh install with this version reaches.

| Path in the archive | What |
|---|---|
| `mods/almighty-1.0.0+<mc>-<loader>.jar` | The mod, one jar per game version and loader; take the one your server runs |
| `almighty/mcp/gm/host/` | The GM host (TypeScript sources, `package-lock.json`, `host.example.toml`, the systemd unit) |
| `almighty/plugin/almighty/` | The GM plugin (skills and the `worker` subagent) the host loads |
| `almighty/docs/` | The guide (en + ru) and the architecture pages |
| `SHA256SUMS` | Checksums of every file above |

What changed for owners (details in `almighty/mcp/gm/host/README.md`, "The box"):
- A mind whose rights include `workspace` runs Claude Code's full toolset (shell, files, subagents) in a box of its
  own: only its own folder is writable, the server's files and the host's secrets are unreadable, and the world is
  reached only through the bridge with the mind's rights. `web` adds the web from inside the box.
- The rights table has two new rows, both default `member`: `almighty.workspace` and `almighty.web`. `almighty.web`
  replaces `almighty.web.read`, and the `view` kind `web` is gone (a mind with `web` fetches pages itself).
- A mind that lacks a power (`workspace`, `web`, `engine`), or hears a person who lacks one, is told who can allow
  it, as every bridge refusal says; nothing to configure.
- The host needs bubblewrap, socat and ripgrep (no root needed) and user namespaces; without them every mind fails
  closed to the bridge's toolset and the mod shows "No workspace boxes: …" in `/almighty minds`.

## Requirements

- The server: Minecraft 1.21.1 (NeoForge or Fabric), 26.1.2 or 26.3, as before.
- The GM host machine: Linux (x86-64 or arm64), Node.js 22.12 or newer, git not needed. Unprivileged user namespaces
  (see "Sandbox prerequisites"). The host runs as an ordinary user, never root.

## Fresh install

1. Stop the server, put the matching jar into `mods/`, start it. The bridge writes `config/almighty/token`.
2. On the host machine, as the user the host runs as:
   ```sh
   unzip almighty-1.0.0-@SHORT@.zip -d ~
   ln -sfn ~/almighty-1.0.0-@SHORT@/almighty ~/almighty         # the host and its plugin live here
   cd ~/almighty/mcp/gm/host && npm ci && npm run build
   cp host.example.toml ~/host.toml                         # set url, token_file, budget_usd_per_hour
   ```
3. Sandbox prerequisites (next section), then `node dist/src/main.js --config ~/host.toml --check`: every line must
   say `ok`, including the `box:` lines.
4. Start it: `node dist/src/main.js --config ~/host.toml`, or the systemd unit `almighty-gm-host.service` (README).

## Sandbox prerequisites (no root)

The host finds `bwrap`, `socat` and `rg` on its PATH or in `~/.local/bin`. With root, `apt-get install bubblewrap
socat ripgrep` is all. Without root (Debian and Ubuntu):

```sh
mkdir -p ~/.local/pkg ~/.local/bin && cd ~/.local/pkg
apt-get download bubblewrap socat ripgrep
for f in *.deb; do dpkg -x "$f" .; done
ln -sf ~/.local/pkg/usr/bin/bwrap ~/.local/pkg/usr/bin/socat ~/.local/pkg/usr/bin/rg ~/.local/bin/
```

bubblewrap must not be setuid (a user-local copy never is). User namespaces are the kernel's: if `unshare -Ur true`
fails, or `--check` reports that the canary box does not start, the machine's admin enables them once:
- Ubuntu 23.10 and later: `sysctl -w kernel.apparmor_restrict_unprivileged_userns=0` (persist it in
  `/etc/sysctl.d/`), and if `/etc/apparmor.d/bwrap-userns-restrict` exists, `apparmor_parser -R
  /etc/apparmor.d/bwrap-userns-restrict`;
- Debian and others: `sysctl -w kernel.unprivileged_userns_clone=1`.
Where that cannot be had, run the host on another machine that reaches the bridge, or set `isolation = "none"` in
`host.toml` (no boxes: only minds holding `engine` get the full toolset, unboxed; everyone else the bridge's).

## Update an existing install

For an install made from an earlier archive or a checkout (the host in some `almighty/mcp/gm/host`, a `host.toml`,
perhaps the systemd unit). Lines a person was waiting on are kept: the mod hands every unanswered line back to the
host when it reconnects.

1. **Stop the host** (`systemctl stop almighty-gm-host`, or end the process). Its state (`state_dir`: sessions, the
   budget window, the log) stays and is used again.
2. **The mod:** stop the server, replace the old `almighty-*.jar` in `mods/` with the matching one from `mods/`,
   start the server.
3. **Rights.** The rights table moves from `web.read` to `web` and adds `workspace`; no migration exists or is
   needed when you kept the defaults. Check your own overrides:
   ```sh
   grep -rn "web.read" <server>/config/almighty/ <server>/world/datapacks/ 2>/dev/null
   ```
   Rename every `web.read` you find to `web` (in `config/almighty/rights/*.json` defaults, LuckPerms nodes
   `almighty.web.read` → `almighty.web`, `drop` lists in briefs). The defaults are `workspace = member`,
   `web = member`: on a friends' server players get both, on a public server guests get neither, on a private one
   only the owner. To change one, e.g. boxes only for builders: `config/almighty/rights/minds.json` with
   `{"defaults": {"workspace": "builder"}}`; it applies within two seconds.
4. **The host:** unpack this archive beside the old install and point the host at it (the old folder stays as a
   fallback):
   ```sh
   unzip almighty-1.0.0-@SHORT@.zip -d ~
   cd ~/almighty-1.0.0-@SHORT@/almighty/mcp/gm/host && npm ci && npm run build
   ```
   A checkout instead: `git fetch && git checkout @FULL@`, then the same `npm ci && npm run build`. Then make the
   paths that named the old folder name this one (`plugin_dir` in `host.toml` if you set it, `WorkingDirectory` and
   `ExecStart` in the unit), or keep a symlink such as `~/almighty` and move it: `ln -sfn ~/almighty-1.0.0-@SHORT@/almighty ~/almighty`.
5. **`host.toml`:** compare it with the new `host.example.toml`. New keys (all optional; the defaults are the
   intended setup):
   ```toml
   isolation = "box"        # "none" only where boxes cannot be had (see above)
   [workspace]
   mem_mb = 1024            # per box; over it the largest work process ends
   disk_mb = 2048           # per mind's folder; over it the box stops
   domains = []             # with web: [] any public host, else only these (e.g. ["*.modrinth.com"])
   deny_read = []           # folders no box may read beside the host's home, its state, its secrets and the server
   read_only = []           # folders under those a box may read
   ```
   and at the top level:
   ```toml
   compact_at_tokens = 120000   # compact a mind after the turn that took its context past this (0: only Claude Code's own)
   ```
   If the host's token is not read from the server's own `config/almighty/token` (an `ALMIGHTY_TOKEN` variable, a
   copied file, systemd's `LoadCredential`), name the server's folder in `deny_read`, e.g. `deny_read =
   ["/srv/minecraft"]`; `--check` prints a note when it cannot tell.
6. **Sandbox prerequisites** (section above), as the host's user.
7. **The systemd unit**, if you use it: copy the new `almighty-gm-host.service` over yours and re-apply your paths,
   cores and memory. It no longer sets `PrivateUsers`, `RestrictNamespaces` or `SystemCallFilter` (bubblewrap needs
   them off) and allows `AF_NETLINK`. Then `systemctl daemon-reload`.
8. **Check:** `node dist/src/main.js --config ~/host.toml --check` (under systemd: run it as the unit's user with the
   same environment). Every line must start with `ok`; the box lines read like:
   ```
   ok   box: unprivileged user namespaces
   ok   box: bubblewrap: /home/mc/.local/bin/bwrap
   ok   box: socat: /home/mc/.local/bin/socat
   ok   box: ripgrep: /home/mc/.local/bin/rg
   ok   box: a canary box starts
   ok   box: the box cannot read host secrets
   ok   box: the box cannot reach other local ports
   ok   box: the box reaches its relay
   ok   box: the box writes its workspace
   ok   box: the relays add the model credential (CLAUDE_CODE_OAUTH_TOKEN)
   ```
   A `FAIL` line names its fix. The models' credential must be one the relay can add: `ANTHROPIC_API_KEY`,
   `ANTHROPIC_AUTH_TOKEN` or `CLAUDE_CODE_OAUTH_TOKEN` (`claude setup-token`); a bare `claude login` or a cloud
   provider cannot be relayed and turns boxes off.
9. **The client part** (only players who installed the optional client jar for voice): give them the new jar too. A
   spoken message now arrives whole, up to 2000 characters; an old client still works but cuts long speech.
10. **What the 06.12 game fixes change for you** (no step needed unless you rely on the old behaviour):
    - `lag_margin_ms` / `lag_hold_seconds` (`[defaults]` in `config/almighty/policy.toml`) keep their names and
      defaults, but the lag guard now reads the measured tick rate (a tick counts the time between ticks once the
      server falls more than one tick a second behind). A server where you raised `lag_margin_ms` to quiet the old
      guard may want it lower again; the bridge's `status` (`tps`) shows the measured rate.
    - Rights: no table rows changed. A mind serving one person now acts for them without naming them (`for`), within
      that person's rights as before; rules a mind makes belong to that mind (its stop and undo cover them).
    - Scripts that read or write files are refused (on top of the crash-prone list); a script run past its time cap
      says so instead of ending silently.
    - Chat: one reply arrives as one message; a refused button click is logged and told to the mind that sent it;
      buttons stay clickable for an hour.
    - The host and its plugin (skills, base) come with the new folder; nothing to copy by hand.
11. **What the second wave (#638-#644) changes for you.** One check is needed (scripts); the rest is optional:
    - **Saved scripts: check them.** A script now runs on its own thread, never the server's, and reaches the world
      only through the game master's methods (`gm.call('<method>', [...])`, `gm.command`, `gm.emit`, `gm.sleep`).
      Game objects (`server`, players, levels, a mod's state, `gm.player`, `gm.level`, `gm.bot`, `gm.commandAs`,
      `gm.fields`) are reached only inside `gm.sync { server, g -> ... }`; a script that names a game class outside
      it is refused before it runs. Find the approved scripts that need rewriting:
      ```sh
      grep -lE "server\.|gm\.(player|level|bot|ship|commandAs|fields)\(|ServerPlayer|BlockPos|Level" \
        <server>/config/almighty/scripts/*.groovy 2>/dev/null
      ```
      Each file listed: move the lines that touch game objects into `gm.sync { server, g -> ... }` (`g.player(name)`
      instead of `gm.player(name)`) and return plain data from it, or replace them with `gm.call(...)`/`gm.command`.
      **Rules with a script do not change:** a rule's script still runs on the server thread with `server`, `gm`
      and `state` as before. `script_ms_below_owner` (`[defaults]` in `policy.toml`) now bounds one `gm.sync` block,
      not a whole script; a script below the owner has no overall time cap (it stops when cancelled, at its
      `timeout_s`, or with its scope). The `script` method's `timeout_ms` is gone (`wait`, `timeout_s`, `sync_ms`).
    - **`config/almighty-common.toml`:** `minds.ticket_minutes` is removed: a mind's call now acts as the person
      whose words its turn carries, with no time window. A leftover `ticket_minutes = 30` needs no edit: on NeoForge the config check removes it at the first start and rewrites the file (the log says `Configuration file .../almighty-common.toml is not correct. Correcting`, and the old file stays as `config/almighty-common-<n>.toml.bak`); on Fabric it is ignored and stays in the file, harmless (delete it if you like). New keys, written with their defaults at the
      first start: `minds.quiet_s = 3` (a person's lines within 3 s reach the mind as one turn; `0`: each at once)
      and `scripts.threads = 2` (scripts running at once, 1 to 16; more wait for a free thread).
    - **Rights table:** no rows changed. A section `[agents.gm.minds.<mind>]` in `policy.toml`, with an optional
      `until = 2026-12-07T23:00:00` (your `timezone`) and its own `grant`/`deny`/`deny_in`, gives or refuses rights
      through one mind only, e.g. for an event; players see it in `/gm who` while it lasts. New quota
      `live_scripts` (`[quotas]` in `policy.toml`; every profile sets `1`): scripts running at once below the owner,
      per player or for the agent's own work.
    - **Held work, `/gm adopt <scope>`:** a rule or build whose person lost the rights it needs (demoted, a grant
      ended) now waits instead of running on; admins are offered `[Adopt]`, and `/gm adopt <scope>` makes it act
      with the adopter's rights. Nothing to set.
    - **`/gm` alone** opens a box for a long message (up to 2000 characters): a game dialog on 26.x; on 1.21.1 only
      with the optional client jar (step 9), otherwise the old one-line menu.
    - The host sends minds shorter tool results and envelopes (nothing to set); `host.toml` has no new keys.
12. **Start the host** and look: its log says `each mind runs in a box of its own`; in game `/almighty minds` shows no
   "No workspace boxes" line. A quick test in game: `/gm write a small Python script in your workspace that prints
   the first ten primes, run it and tell me the output`.

## Undo the update

Stop the host, put the old jar back, rename `web` back to `web.read` where you renamed it, point the host back at
the old folder and restore your old `host.toml` and unit, start both. The boxes' folders (`state_dir/minds/<mind>/`)
can be deleted.
