# SPIKE-levers: datapacks, resource packs, one rule language, files with history, the workshop, restart

Lane **levers** (Q2, Q2b, Q3b, Q8, Q9, Q10), 01.12.2026. Branch **`spike-levers`** (pushed, never merged), commits
`669561b..HEAD` on `fc90525`. Planning spike: throwaway code, numbers from runs in this container. The container is a
shared host: 4 cores, 16 GB, other lanes' servers and sessions alongside. Load average was 7–32 during the runs, and
the kernel's OOM killer fired several times, once on my modpack server. **Treat absolute times as upper bounds**;
the ratios and yes/no answers hold.

Paths: `J/` = `src/main/java/ua/zentix/almighty/`, `T/` = `src/devtest/java/ua/zentix/almighty/gametest/`. Vanilla
references are to the decompiled 1.21.1 sources of NeoForge 21.1.264 (the dev environment's
`sourcesAndCompiledWithNeoForge` jar). Model spend in this lane: about $0.06 (Q9, Haiku).

## Summary

| Q | Answer in one line |
|---|---|
| Q2 | Yes, a datapack lever works with vanilla's own reload on all 5 nodes, and rules survive it. But vanilla's reload holds the server thread for its whole length: 0.45–2.5 s bare. On the Open Skies pack: 0.58–0.68 s on a quiet host, and 9.0 s for the first reload after boot on a loaded one. Started off the server thread, the longest gap drops to 67–426 ms (Open Skies: 104–233 ms). So it needs a wrapper (off-thread start plus a lag-aware queue), not just lifting `reload` off the deny list. The path fence is needed: one test pack emptied `never_build`, replaced the `game_master` note and cut the vanilla effect table from 122 entries to 1. |
| Q2b | Yes. The bridge's own `HttpServer` serves a zip at `/pack/<sha1>.zip`. Vanilla's per-pack push reaches a real protocol client (mineflayer, 1.21.1), and the client downloads it with a matching SHA-1; pop arrives too. Plain http is accepted by the vanilla client (http or https, at most 250 MB). Nothing is re-sent on reconnect, so the lever must push again on join. The client needs a URL it can reach: no TLS needed, but `bridge.public_url`, or an owner-supplied host, is required off loopback. Geyser/Bedrock was not tested. |
| Q3b | Yes. Script rules ran as a declarative `then: [{script}]` action, each fire journaled into the rule's change. The full GameTest suite passed with it on every node (1.21.1 197/197, 26.1.2 Fabric 197/197, 26.3 Fabric 192/192, 26.3 NeoForge 191/191 twice). 26.1.2 NeoForge ran once, on a loaded host, with 9 undo-timing failures, and was not rerun. With the spike switched off, only the spike's own tests failed. Failures in some runs came and went on a loaded host and vanished on a quiet one. Recording costs −14 to +53 µs per fire at the median, which is noise-level against a 112–445 µs fire. |
| Q8 | Yes. File writes became records of the call's journal change: content-addressed blobs, before and after hashes, and compare-and-swap. `undo {change}` restored an owner note and `rules.json`, refused a file edited since (a conflict), and the reloader brought the live rules into line. All 5 nodes passed. Export/import of `config/almighty` and `<world>/almighty` without secrets or the journal works: owners, roles and rule creators came back by UUID on a fresh server. Two gaps: a rule made by an agent that the new server lacks keeps running, and offline and online UUIDs differ. |
| Q9 | Yes, with two layers. Outer: an OS boundary around the runner (hardened unit, own identity, egress allow list, `TasksMax`/`MemoryMax`). Inner: Claude Code's sandbox per session, with `dontAsk`, never `bypassPermissions`. Neither layer alone stopped every escape. The cost is about 205–225 MB per session (unchanged) and +0.5–1.6 s per session start. A datapack written inside cannot reach `world/datapacks/`, so workshop output enters the world only through a gated, journaled bridge lever. |
| Q10 | Yes, the mechanism works: countdown, vanilla stop (`halt(false)`), then exit with a code from a thread that waits for the server thread. Stop took 634 ms; rules, requests and the journal closed cleanly (no open change, rules reloaded, the block persisted). The shell-loop supervisor saw exit 75 and started the server again. A supervisor cannot be detected beyond hints (`INVOCATION_ID`, `P_SERVER_UUID`, container markers, parent process), and never whether it restarts. So it becomes an owner setting, and without one the result must say the server stays down until someone starts it. |

---

## Q2. Datapack lever: reload, refresh, revert, fence

**Experiment.** `T/GmSpikeLeverGameTests.datapackReloadAndRevert`, on every node:
1. Write `world/datapacks/almighty-spike/` with these files:
   - a `#load` and a `#tick` function (a scoreboard counter);
   - a recipe and a loot table;
   - `data/almighty/tags/block/never_build.json` with `replace: true` and no values;
   - `data/almighty/almighty/notes/game_master.md`;
   - `data/minecraft/almighty/effects/vanilla.json` with only `kill`;
   - a note of its own.
2. `packRepository.reload()`, then vanilla's own `datapack enable "file/almighty-spike"` (the reload a lever would
   run).
3. Measure the wall-clock gap between ticks, a task-latency probe from another thread, and the time until the
   function exists.
4. Check what refreshed, then `datapack disable`, then check what reverted.
5. Last phase: the same enable/disable through `server.reloadResources(ids)` called **from another thread**.

Dedicated server: `spikes/q2/pack_reload_probe.py` against the Open Skies pack. There the stall is the longest wait
of a bridge `status` call, polled every 70 ms; those calls run at tick end, so they wait out the stall. That is 73 server-side mods from
`open-skies-friends/pack` (packwiz, NeoForge 21.1.268) plus its `jars/` (Incoming, osdiag), on a local server.

### Results

The longest server-thread stall (tick gap) for vanilla `datapack enable`/`disable`, in ms. Several runs per node;
the baseline tick gap is in brackets.

| Node | enable | disable | off-thread enable | off-thread disable |
|---|---|---|---|---|
| 1.21.1 NeoForge | 779, 919, 2548, 1334 [12–191] | 635, 898, 1682, 824 | 426 | 362 |
| 26.1.2 NeoForge | 894 [18] | 1107 | 204 | 170 |
| 26.3 NeoForge | 2288, 1083, 952, 1105, 740 [15–47] | 1363, 693, 800, 1032, 616 | 253, 167, 137, 169 | 224, 163, 374, 124 |
| 26.1.2 Fabric | 1531, 776, 464, 825, 810 [3–40] | 1044, 730, 320, 398, 686 | 112, 88 | 67, 164 |
| 26.3 Fabric | 915 [14] | 795 | (not run) | – |
| **Open Skies pack, 1.21.1, dedicated**, quiet host (load ≈4) | 582 (live after 731) | 681, 621 (live after 843, 768) | 233, 166 | 112, 104 |
| Open Skies pack, first reload after boot, loaded host (load ≈30) | **9.0 s** (Incoming's stall watch: "Server thread stalled for 9.0 s in a tick", stack `DataPackCommand.enablePack` → `MinecraftServer.reloadResources:1521` → `managedBlock`) | (server OOM-killed by the host) | – | – |

- **Why it stalls.** `MinecraftServer.reloadResources` ends with `if (this.isSameThread()) this.managedBlock(future::isDone)`
  (`MinecraftServer.java:1547-1548`). Vanilla's `/reload` and `/datapack` run on the server thread, so no tick runs
  until the whole reload is done. The thread still drains queued tasks meanwhile, which is why the probe saw only
  120–1054 ms while ticks stopped for the whole reload. Called from another thread, only the server-thread parts
  wait: the pack open, the listeners' apply steps and the final swap (`thenAcceptAsync(…, this)`). That is the
  67–426 ms column.
- **Refresh: yes.**
  - The tick function ran: score 21 after 20 ticks.
  - Recipes went 1318→1319 (1.21.1), 1545→1546 (26.1.2), 2042→2043 (26.3); the loot table was present.
  - `notes {id: "spike:hello"}` was served with source `datapack:almighty-spike`.
  - The effect table re-read itself (`Effects.table()` compares the resource manager's identity).
- **Rules survive: yes.** A tick rule's `fired` went 39 → 60 → 81 across enable and disable on every node. The bus
  is untouched by a reload.
- **Disable reverts:** functions (score frozen at 21), recipes and the loot table all reverted. Notes, tags and the
  effect table were restored too (`gmNoteRestored=true`, `bedrockNeverBuild=true`, 122 entries). **What stays is
  everything the pack's code did meanwhile:** the `spike` scoreboard objective created by `#load` remained
  (`objectiveStays=true`).
- **The fence is needed (measured, all 5 nodes):**
  - `never_build` with `replace: true` and no values: `Blocks.BEDROCK.defaultBlockState().is(NEVER_BUILD)` went
    `true → false`. Bedrock, command blocks and spawners become buildable below owner (`J/policy/ContentLimits.java:107`).
  - `game_master` note: served from `datapack:almighty-spike` with the pack's text. That is the runner's cached
    prefix and the base (`J/knowledge/Notes.java:31-35`).
  - `data/minecraft/almighty/effects/vanilla.json`: the effect table went from 122 entries to 1. `kill` became
    `chat.all`; `gamemode` became unlisted, so it decides as `mods`.
  - Subtlety: files with other names merge in `ResourceLocation` order, which is **path first, then namespace**
    (`ResourceLocation.java:180-186`, used by the `TreeMap` at `J/policy/effect/EffectTable.java:212`). So
    `data/<ns>/almighty/effects/spike.json` loses to `vanilla.json` ("s" < "v"), and pack priority plays no part.
- **Advancements, crafted items, worldgen** (not measured, from vanilla's design):
  - Advancements granted, items crafted from a pack recipe and loot generated into chests stay after disable, as
    the objective did.
  - Worldgen registries (dimensions, biomes, structures) are not reloadable: a pack's worldgen applies only at the
    next world load. Chunks generated meanwhile keep it for good.
  - All three are "not undoable" by journal.

**Implications for the architecture.**
- **Reload needs a wrapper.** `reload` cannot simply leave the deny list as a liftable default, because the vanilla
  path stops ticks for the whole reload: 0.45–2.5 s bare, 0.6–0.7 s on the shipped modpack on a quiet host, and 9 s on its first reload after boot on a loaded
  host.
- **The pack lever's reload:** call `reloadResources(ids)` from a bridge or worker thread (measured: the longest gap
  falls 3–10×). Serialise reloads, at most one at a time. Coalesce requests within a window. Defer while the lag
  guard is on. Tell the agent "applied in N ms".
- **Vanilla's own `/reload` and `/datapack enable` typed by the GM** go through the same wrapper or stay refused:
  `datapack` is today only `server.admin` in `vanilla.json:28`, which already lets the GM stall the server.
- **Ruled out:** a lever that writes a pack and runs vanilla `/reload` on the server thread.
- **Path fence for packs the GM writes:**
  - refuse `data/*/almighty/**`;
  - refuse `data/almighty/**` (the mod's tags);
  - refuse every tag the mod reads as a classifier (`#almighty:never_*`, `#almighty:explosive`,
    `#almighty:driven_by_rider`).
  - The fence covers the GM's packs only. An owner's own datapack stays the owner's way to change the rights data
    (it is a file the owner put there).
- **The rights table also needs to know** that a pack enable/disable is undoable by file (the pack directory under
  journal history, Q8) but its effects are not. So the lever's row is "pack: owner default, liftable", and the
  effect reader marks `#load`/`#tick` functions as running every tick with the creator's rights. That points to
  checking the pack's functions through `ContentLimits` at write time.
- **Undoable vs not:**
  - undoable: the pack files and the enable state (journal file records);
  - not undoable: scoreboard objectives and scores, advancements, items crafted or looted, chunks generated,
    entities summoned by the pack's functions. The last is partly undoable with Q5's entity journal, if functions
    run inside a change.

## Q2b. Resource packs from the bridge

**Experiment.**
- `J/pack/PackServer.java` is mounted on the bridge's own `HttpServer` at `/pack/` (`J/mcp/Mcp.java:83`). It serves
  `<world>/almighty/packs/<sha1>.zip`: GET only, the name must be 40 hex characters, no token.
- `J/spike/Packs.java` sends vanilla's `ClientboundResourcePackPushPacket`/`PopPacket`. A Groovy script cannot: on a
  dedicated server, Groovy's metaclass for the packet loads `net/minecraft/client/Minecraft` and fails with "invalid
  dist DEDICATED_SERVER".
- Client: mineflayer 4.39.0 on 1.21.1 (`spikes/q2b/pack_client.js`). It logs the packets,
  downloads the URL, checks the SHA-1 and answers accepted, downloaded, loaded.

**Results (dedicated 1.21.1 server, loopback):**
- `curl /pack/<sha1>.zip` returned 200 with 2560 bytes. `/pack/../config/almighty/token` and
  `/pack/%2e%2e%2fconfig.zip` returned 404.
- Push: the client got `add_resource_pack` with `forced: true`, `promptMessage: "A sound for the quest"`, the URL and
  the hash. Its download returned 200 with 2560 bytes in 102–308 ms, and **sha1 matches: true**.
- Pop: `remove_resource_pack` with the same UUID arrived.
- **Reconnect:** the second session got **no** pack: nothing is re-sent.
- **Vanilla client behaviour** (from the client sources, not run; no display here):
  - The client accepts `http` and `https` only (`ClientCommonPacketListenerImpl.java:233-241`).
  - It shows the prompt while the server entry's pack setting is "Prompt", the default
    (`ClientCommonPacketListenerImpl.java:209-216`).
  - For a required pack, Decline disconnects the client itself (`ClientCommonPacketListenerImpl.java:405-406`).
  - The pack size limit is 262 144 000 bytes, 250 MB (`DownloadedPackSource.java:170`).
  - Each download sends `X-Minecraft-Username`, `X-Minecraft-UUID`, the version and the pack format
    (`DownloadedPackSource.java:176-186`). These are unverified, so for logging only.
  - On leaving a server the client pops every pack (`DownloadedPackSource.java:419-420`).
- **26.x:** `Packs.java` compiled unchanged on all 26.x nodes (the full build passed there), so the packet API is the
  same. mineflayer's data lists 26.1, but a 26.x server was not driven with a client (memory on the shared host).
- **Bedrock (Geyser): not tested** (no Bedrock client). From Geyser's design (a guess, unverified here): Geyser does
  not translate Java resource packs; Bedrock packs go in Geyser's own `packs/` folder. So the Bedrock leg of this
  lever is a separate `.mcpack` the owner installs.

**Implications.**
- **TLS is not needed.** The vanilla client takes plain http.
- **But the URL must be reachable from every player's machine**, and the bridge listens on loopback by default. Off
  loopback the bridge needs TLS (plan 7.2, `Tls.plainRefusal`) or `bridge.allow_plain_http_off_loopback`.
- **Options:**
  - (a) Serve `/pack/` on the bridge behind `bridge.public_url` or a reverse proxy. This exposes the bridge port.
  - (b) **A separate, read-only pack listener**: own port, GET `/pack/<sha1>.zip` only, plain http allowed off
    loopback because it serves only public, hash-named content.
  - (c) An owner-supplied host, where the lever uploads or prints the zip and the owner gives the URL.
  - Recommended default: **(b), with (c) as a setting.** It keeps the bridge's "never plain off loopback" rule intact
    (a guess at the right trade-off: the pack listener has no auth and no state, so its exposure is the zip files
    themselves).
- **The lever keeps state.** It is "packs active for whom": every join re-pushes in the configuration phase or at
  login. Pop on undo. A required pack is an owner-default row: it kicks decliners.
- **Ruled out:** the GM pushing packs from Groovy, and a lever that pushes only once.

## Q3b. One rule language: script rules as a journaled declarative action

**Experiment** (`J/rules/Rules.java`, `J/rules/Guard.java`, `J/GmServer.java:1281-1284`):
- `rule.add {script}` is parsed into `Decl(when, [Action("script")])`. `when` is now allowed beside a script.
- `act()` runs the script action through `guard.journaled(creator, rule, …)` (`J/rules/Rules.java:600`), which is
  `Journal.with(ruleChange(c, rule))`: the same per-rule change, open for up to 1200 ticks, that declarative commands
  use.
- The creator's rights check (`creatorLacks`: `ENGINE` for a script, `RULES`/`COMMAND`/`OBSERVE_PLAYERS` otherwise)
  is unchanged. It runs before any action.
- Flag file `/tmp/almighty-spike-off` switches the spike off for baseline runs.

**Results.**
- **Behaviour with the unchanged suites:**
  - 1.21.1 passed 197/197 twice; a third run failed `lagGuardPausesGmRules` while the host's baseline tick gap was
    191 ms (the host lagged for real).
  - 26.3 Fabric passed 192/192. 26.1.2 Fabric passed 197/197; another run failed `delayedStrikeInWindowUndone`.
  - NeoForge 26.1.2: 9 undo-timing failures in one loaded run. NeoForge 26.3: `aHangingLanternDropsNothingOnUndo`.
  - **Off/on comparison** on 26.3 NeoForge, on a quieter host (load ≈5), alternating off, on, off, on:
    - spike off: only the spike's own two tests failed, both times (as they must);
    - spike on: **191/191 passed, both times**.
    - So the earlier failures were the host's load, not the change.
  - `GmScriptGameTests` and `GmRuleGameTests` (both rule languages) passed in every run.
- **Undo:** the new test `scriptRuleJournaled` has a script rule on every tick toggling one block. The rule's change
  `"rule spike-writer"` listed 239 positions, and `undo {change}` marked it undone.
- **Tick cost of recording:** per fire, a script plus one `setblock`, 200 fires each way, the setting alternating
  every 20 ticks:

  | Run | off p50 / mean | on p50 / mean |
  |---|---|---|
  | 1.21.1 #2 | 330.5 / 387.4 µs | 333.3 / 380.8 µs |
  | 1.21.1 #3 | 280.6 / 300.9 | 293.2 / 302.1 |
  | 1.21.1 #4 | 310.7 / 342.1 | 335.3 / 369.2 |
  | 26.1.2 Fabric | 141.9 / 182.3 | 163.3 / 183.4 |
  | 26.1.2 Fabric #2 | 127.8 / 203.2 | 114.3 / 473.3 |
  | 26.1.2 NeoForge | 194.9 / 294.3 | 200.2 / 239.7 |
  | 26.3 NeoForge | 146.0 / 496.2 | 161.2 / 271.0 |
  | 26.3 NeoForge (quiet) #1 | 153.2 / 373.1 | 182.2 / 310.1 |
  | 26.3 NeoForge (quiet) #2 | 111.9 / 166.3 | 165.0 / 219.7 |

  The median difference is −14 to +53 µs, and the means go both ways: noise-level on this host. The upper bound is
  about 50 µs per fire, against the 2.5 ms per tick that a rule made below the owner may use. A recorded write costs one palette lookup and a
  buffered stream write (`J/audit/Journal.java`), so a guess of a few µs.

**Implications.**
- **The shape of the one reaction lever:** `rule {event, when?, then: [cancel | emit | say | command | script | wake]}`.
  Every action runs as the creator, through the same per-fire rights check, inside the rule's journal change.
  - Script stays an action (owner-only `engine`), not a second language.
  - `wake` (Q3) slots in as one more action.
  - The two `fire` branches (`spec.script() != null` vs `decl`) collapse into one.
- **Journaling every fire is affordable,** so script-rule writes stop being an undo hole (AUDIT L2.12).
- **Caveat for the design:** while a script action runs, everything the server thread does is recorded into the
  rule's change: bot actions it drives, tasks it drains. That is right for undo, but the change can get large. A
  rule's change already rolls over after 1200 ticks.
- **Ruled out:** keeping two rule languages with separate rights paths.

## Q8. Everything as files: one history, undo as journal records, export

**Experiment.**
- `J/audit/FileHistory.java`: inside a journal change, a file write records `{root, path, before, after}` (SHA-256)
  into the change. The texts live content-addressed in `changes/files/<sha>.txt`, and the record makes the change
  kept. `undo {change}` restores newest first, but only while the file's hash still equals `after`
  (compare-and-swap); anything else is a conflict. Reloaders per path prefix then run: `config:policy.toml` →
  `Policies.reload`, `world:rules.json` → `Rules.reloadPersisted`.
- Hooked into four writers:
  - the policy writer (`ConfigFiles.apply`);
  - the notes and scripts writer (`ConfigFiles.write`, which today keeps **no** history at all, a third write path
    beside the policy and norms ones);
  - `Rules.save`;
  - `GmServer.revert` (`J/GmServer.java:2137`).
- Test `fileWritesUndoneAsChanges`: (1) create an owner note, undo, the file is gone. (2) Write twice, edit by hand,
  undo, a conflict, and the hand edit stays. (3) A persisted `rule.add`, undo, `rules.json` restored and the rule
  gone from `rules`.

**Results (all 5 nodes, the same lines).**
- `{"files": {"restored": ["config:notes/spike.md"]}}`, file gone.
- `{"files": {"restored": [], "conflicts": ["config:notes/spike.md (changed since)"]}}`, text "by hand" kept.
- `rule.add` change `files: [{root: world, path: rules.json, before, after}]`, then the undo restored it and the rule
  was gone.

**Export/import** (`spikes/q8/portable.py`, dedicated 1.21.1):
- **State built on server A:**
  - a persisted `survivor` rule made by `gm`;
  - a `helper-rule` made by a second agent `helper`;
  - owner PackTester (`3736d1d5-…`, the offline UUID of `OfflinePlayer:PackTester`);
  - PackTester's role builder for 2 h;
  - a resource pack, memory, requests and `world.toml`.
- **Export:** 7 files, 6.5 KB. Left out: `config/token` and `config/agents/helper.token` (secrets), and
  `world/changes/**` (the journal stays with its world).
- **Import** into a fresh server B (new world, other ports): owners and roles came back by UUID, both rules came back
  with their creators, and the profile was the same.
- **Gap 1:** `helper-rule` **kept running** on B, where agent `helper` has no token. A creator is a name, and an
  unknown agent falls to the gate's default (ceiling admin).
- **Gap 2:** UUIDs are portable only within one identity mode. Offline v3 UUIDs come from the name, online ones from
  Mojang, so moving between an offline and an online server changes every owner, role and creator.

**Implications.**
- **Files and world changes share one undo lever.** It needs one rule: every writer goes through `FileHistory` inside
  a change, and console or owner writes open a change too (today only bridge calls do).
  - The policy's own `policy.history/` and the norms' `norms.history/` collapse into it.
  - The policy's compare-and-swap (proposal against base text, `J/policy/ConfigFiles.java`) is the same hash check.
- **Undo of a file needs a reloader per kind:**
  - policy → reload;
  - rules → re-read persisted rules;
  - roles and grants → re-read;
  - memory → its writer thread must re-read.

  And it is **exact only for state that lives wholly in the file.** Rules that are not persisted live only in memory,
  so `rules.json` undo cannot touch them. Either every rule is persisted or rule undo is an action-level inverse
  ("remove the rule this change added"). The second fits the journal better (a guess).
- **What travels:** config and world state without secrets, plus agents' **names** (so rules can bind), plus an
  identity-mode marker. On import:
  - rules whose creator agent is unknown are marked `unloaded`;
  - a UUID mode change triggers a mapping step (name → new UUID), or the import refuses.
  - The journal travels only with its world (block records mean nothing elsewhere).

## Q9. Harness workshop: tools isolated without root

Done by a sub-agent from a brief. Full findings are in `spikes/q9/Q9-findings.md` with every command and settings
file; the unit file is `spikes/q9/almighty-gm-workshop.service`.

- **Today, with tools on and no boundary:** a Haiku session read the server token, wrote into `mods/` and
  `world/datapacks/`, and reached a fake bridge with the stolen token (200). It also found another server's real
  tokens on this host.
- **(i) Claude Code's sandbox alone:**
  - It blocks the listed paths for Bash, Read and Write (deny rules `Read(//…)`/`Edit(//…)` feed the sandbox) and
    blocks network outside the allow list.
  - But reads are open by default (other servers' tokens were found), there is no process or memory limit (2000/2000
    sleeps), env secrets pass through, and the sandbox covers Bash only.
  - `bypassPermissions` **turns the network allow list off** (api.github.com 200).
- **(ii) OS boundary alone** (emulated: bwrap, uid 65534, cgroup v1 pids 256 and memory 2G, egress proxy; no systemd
  here):
  - It blocked the token, both write paths, egress and other servers' tokens. It capped processes at about 249 and
    killed a 1 GiB allocation.
  - But a tool can read the harness's model credential from `/proc/<pid>/environ`, and the agent's bridge token from
    the harness's argv (the SDK passes `--mcp-config` with the header on argv).
- **(i)+(ii): every check blocked.**
- **Cost per session:**
  - claude RSS stays 205–225 MB, against the guide's 170–210 MB.
  - Time to result for "say ok": 1.87 s without a boundary, 2.45 s with (i), 3.48 s with (i)+(ii). Most of (ii)'s
    extra is the emulation wrapper; production would start the proxy once (a guess).
- **Units:**
  - The shipped-unit draft passes `systemd-analyze verify`; `systemd-analyze security --offline` rates it 3.4 OK,
    against 9.0 UNSAFE for today's runner unit.
  - The rootless `systemd-run --user` line is written but not run.
  - Not testable here: real systemd, a real separate user, `DynamicUser=`.
- **Workshop output and `world/datapacks/`:** a datapack built in the workshop stayed in its work dir. The world's
  dir is unwritable in both layers.

**Implications.**
- **The boundary to ship:** a hardened unit with its own identity, plus Claude Code's sandbox per session in
  `dontAsk` (`bypassPermissions` leaves `sessions.py` once tools exist).
  - Credentials go through `LoadCredential=` or 0600 files. Better: the egress proxy injects the model key.
  - On hosts without systemd, the same with bwrap plus a cgroup, or a container.
- **`web.read`:** it can leave the jar for our runner only if the runner enables WebFetch per session from the
  request's `rights` (the per-player gate), and the audit line is accepted as lost. Keep it in the jar for tool-less
  harnesses.
- **Workshop outputs need a bridge lever:** they enter the world only through gated, journaled bridge levers (`pack`
  from Q2/Q2b, `file`). The workshop is no reason to widen `file`.

## Q10. Controlled restart

**Experiment.**
- `J/spike/Restart.java` plus `/almighty restart <seconds> [exit]` (`J/command/AlmightyCommand.java`). It counts down
  in chat, then calls `server.halt(false)`.
- A non-daemon thread joins the server thread and then calls `System.exit(code)`. On the server thread, `System.exit`
  would deadlock: the server's shutdown hook joins the server thread.
- Dedicated 1.21.1 under a shell-loop supervisor (`spikes/q10/loop.sh`, as owners' `start.sh` loops do). Console input
  goes through a FIFO.

**Results.**
- **Countdown:** "Server restarts in 3/2/1 s", then "Server restarting now" (19:36:38–42).
- **Stop:** `Stopping server` → `Saving players` → `Saving worlds` → chunks of 3 dimensions → "All dimensions are
  saved" → `SPIKE Q10 server thread ended 634 ms after halt; exiting with 75`.
- **The loop saw `exit=75`** and started again 1 s later. The bridge answered `status` again once NeoForge had booted:
  about 77 s of boot on this host at load average 32. Vanilla's "Done" time was 2.8 s; the rest was FML loading.
  - Command → bridge down: 3.3 s, the countdown.
  - Command → bridge back: 88.7 s.
- **State closed cleanly:**
  - `changes/index.json` had no `"open"` entries, and the `command` change was kept with its position.
  - The persisted rule came back on its own (`rules` after the restart).
  - The gold block placed before the restart was there after it.
  - `requests.json` was present.
- **An earlier attempt is void:** I replaced the jar under the running server, and it crashed with
  `NoClassDefFoundError` and exit 1. That is a lesson for an update lever: never swap the jar of a running server; swap
  it between stop and start.
- **Supervisor detection:** the hints were `{"parent": "/usr/bin/dash ./run.sh nogui", "known": false}`.
  - The direct parent is `run.sh`, not the loop: who restarts is invisible.
  - What can be read is only `INVOCATION_ID`/`NOTIFY_SOCKET` (a systemd unit, per `systemd.exec(5)`; untested here,
    no systemd), `P_SERVER_UUID` (Pterodactyl), `/.dockerenv` and `/run/.containerenv`, `STY`/`TMUX`.
  - None of these tells whether the process is restarted: systemd `Restart=` and Docker restart policies are not
    visible from inside.

**Implications.**
- **The restart row:**
  - owner-only by default and liftable (VISION principle 2);
  - one implementation: countdown, vanilla stop, exit code from a joiner thread;
  - setting `restart.exit_code`.
  - A non-zero code (75 measured) is restarted by a shell loop, systemd `Restart=on-failure|always`, and Docker
    `unless-stopped`. A panel may show a crash for non-zero (a guess, untested).
- **Owner setting `restart.supervised = true|false`**, default unknown. When it is not true, the result tells the
  agent: "The server stops now and starts again only if its host restarts it; this server does not know of a
  supervisor." The agent then says that, honestly (base: no deceiving about real things). The lever never pretends a
  restart.
- **The bridge comes back with the server.** Agents and runners must re-poll; the runner's lease logic already
  survives a missing bridge. Requests are restored queued from `requests.json`.
- `stop` stays refused for agents (a stop without a supervisor is a stop). `restart` becomes the lever.
- **Ruled out:** restarting from inside the JVM (a new process from Java: the deny list's own rule, no supervisor
  semantics), and `System.exit` on the server thread (deadlock).

## What of the spike code is reusable

- **Reusable as a base:**
  - `FileHistory` (the content-addressed blobs, the compare-and-swap restore, reloaders);
  - the journal's `files` records;
  - the `script` action in `act()` and `Guard.journaled`;
  - `Restart`'s stop-and-exit sequence and supervisor hints;
  - `PackServer` (as the separate pack listener);
  - `portable.py`'s include/exclude lists;
  - Q9's unit file and sandbox settings.
- **Throwaway:**
  - the GameTest's measuring scaffolding;
  - the flag file;
  - `Packs` as a static helper (the lever needs state per player);
  - `/almighty restart` without setting or persistence.
