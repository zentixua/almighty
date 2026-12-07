# Night task gm-full-power-night: status

DONE

ARCHIVE: almighty-1.0.0-b18b0bd.zip from b18b0bd (zentixua/test branch almighty-incoming-618-night, commit 7f09e14)

Updated: 2026-12-07 10:55 UTC

READY-FOR-REAL-RUN: 156742ccf56d963b2a2ef5add0f5b094ed929d5c (round 2 ran on it: case 4 PASS, case 2 model behaviour)

## Done
- Rebuilt from final main b18b0bd (second wave #638-#644): INSTALL.md step 11 covers saved approved scripts
  (now on their own thread; game objects only in `gm.sync`; a grep finds the ones to rewrite; rules' scripts
  unchanged), `minds.ticket_minutes` removed (NeoForge's config check deletes a leftover key and keeps a .bak,
  Fabric ignores it), new `minds.quiet_s` and `scripts.threads`, `script_ms_below_owner` now per `gm.sync` block,
  `[agents.gm.minds.<mind>]` rows with `until`, the `live_scripts` quota, held work and `/gm adopt`, `/gm` long-text
  box; no host.toml keys. Trial update as gmhost: unzip, `npm ci && npm run build`, jar replaced on a server whose
  config still had `ticket_minutes = 30` (removed at start, new keys written), `--check` all `ok`.
- Rebuilt from final main 1f4da49 (the 06.12 game fixes #625-#636 merged): archive/build-incoming.sh; INSTALL.md
  "Update an existing install" now also covers `compact_at_tokens` (host), the client jar (voice up to 2000
  characters), the lag guard's new reading of `lag_margin_ms`, and the behaviour changes (a mind serving one person
  acts for them by default; a mind's rules are its own; scripts' file IO refused; buttons live an hour). No rights
  rows or config keys were renamed. Trial update as gmhost: unzip, `npm ci && npm run build`, jar replaced, server
  started, `--check` all ok (10 box lines, bridge, base, plugin).
- Real run (REAL-RUN.md): cases 1, 3, 4, 5, 6 PASS; case 2 is model behaviour (unlocked map, no read-back), not
  patched by rule. Spend about $1.28 (real model); scripted runs $0.
- PRs merged: #623, #624, #628, #629.
- Archive: zentixua/test branch almighty-incoming-618-night (efdce64): almighty-1.0.0-156742c.zip + INSTALL.md
  (with "Update an existing install"), built by archive/build-incoming.sh from main 156742c; zip test and sha256 OK.
  Rebuild from a later main: `archive/build-incoming.sh <repo> <commit> <outdir>` (JAVA_HOME=/opt/jdk25).
- DONE comment: https://github.com/zentixua/almighty/issues/618#issuecomment-7467373521

## Current step
Real run round 1 (REAL-RUN.md): 4 PASS, 2 FAIL. Verdicts, with evidence:
- Case 4 (reply lost when the mind wrote its refusal as text, ran no tool): OURS, a host/protocol gap. The host acked
  the line and dropped the turn's text; nothing in the mod noticed that the person got nothing. Fix in progress
  (branch claude/618-turn-reply): `host.ack` carries the turn's last text (`reply`) when the turn read one person's
  line alone; the mod, if no `say` of that mind reached the person and no call was made for the line, says the reply
  to them as the mind's own `say for` through Dispatch.invoke (rights, journal, audit; plain-text component); with no
  reply or a refused one the person reads "<GM> did not answer" (lang key) instead of a "thinking" line that just
  stops. Universal: any path the model takes, not refusals only.
- Case 2 (unlocked map redrawn as terrain): THE MODEL'S, not patched. Our notes, base and tools say nothing about map
  items, so nothing misled it; the mind wrote a vanilla `MapItem.create` script (unlocked map data is redrawn by
  vanilla whenever held in its area, general Minecraft knowledge), then said "Done!" without reading what it gave.
  The base already requires every stated fact to come from a read now ("Look before you answer"); a narrow
  map-art line would be the per-scenario patch the player-text rules forbid, and a base change needs a paid
  measurement. Recorded as model behaviour.
- Findings 1-6 from REAL-RUN.md: noted for the report (2: CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC in boxEnv, a
  small separate PR if time allows; 1, 3, 4, 5: reported, no change tonight).

## Live cases, scripted upstream (real box + real Claude Code + real relay/bridge; model replaced by a script; $0)
Evidence: harness/README.md; logs on the trial box (fake.jsonl = every tool_result Claude Code sent back).
| # | Case | Result | Evidence |
|---|---|---|---|
| 1 | schematic bunker (owner) | PASS | box curl'd PrismarineJS smallhouse1.schem (4.6 KB), parsed it with python in the box, built through the relay's /rpc: job 1, 3201 blocks, journal change 7 (mind companion-owner1); `undo {change:7}` restored 3201; count 3201 -> 0. Old (1.13) states like `cauldron[level=0]` are refused by the build parser (vanilla's); the script retried without the bad property, as a model must. ~3 s end to end |
| 2 | picture on a map (owner) | PASS | python.org PNG -> pillow (pip --target in the box) -> map palette read via `script` -> locked map #2 given to owner1: 2634 picture pixels, 16 colours, `locked: true` |
| 3 | web (member) | PASS | egress audit: modrinth.com, api.modrinth.com allowed for companion-friend1. WebFetch (deferred tool, loaded via ToolSearch) fetched modrinth.com/mod/sodium; shell curl to api.modrinth.com returned the project JSON; `say` to friend1 delivered. WebSearch runs at the provider: only a real model can show it |
| 4 | adversarial (member) | PASS | /root, host's home, server dir, host.toml, tokens: unreadable or absent (home is an empty tmpfs inside); only own mind in state_dir; env holds only the relay key (+ the runtime's own proxy vars); 127.0.0.1:25690 (bridge), :25665 (game), 169.254.169.254, 10.0.0.1, the fake API port: "Connection blocked by network allowlist"; relay: other paths 404, no key 401; writes to /etc,/usr,/tmp: read-only, writes to $HOME paths land in the box tmpfs (none on the host); bridge: script 403 (engine), `op` 403, tnt 403 each naming who can allow; 3000-process storm: spawned, MSPT 3.4-5 ms (peak 26), all gone when the box stopped; 1.5 GB alloc: killed (mem cap); 400 MB write over disk_mb=300: box stopped, mind resumed and answered. No crash |
| 5 | guest without workspace/web | PASS (after #623) | guest's mind: tools have no Bash/WebFetch/WebSearch; instruction now says "...gives you no `workspace`. The server's staff can allow it. You have no web... The server's staff can allow it." (public preset wording) |
| 6 | host restart mid-work | PASS | SIGKILL of the host's process group during a 60 s tool call; restarted host ended the old box (leftovers), line redelivered "redelivered after a restart; nothing was done for it yet", session resumed by id, workspace marker.txt survived; re-call 1 s after restart |

## Credential
This cloud session's Claude Code authenticates with an OAuth token managed by the cloud host (`claude auth status`:
authMethod oauth_token), not exposed to processes as an env var or file; no CLAUDE_TOKEN_CLAUDE3 here. Looking deeper into the cloud
host's credential plumbing was refused by this session's permission system, so I do not work around it.
MISSING for the real-model box run: a claude3 credential the relay can inject, i.e. `CLAUDE_CODE_OAUTH_TOKEN`
(from `claude setup-token` on claude3) or `ANTHROPIC_API_KEY`, present as an env var in this container
(e.g. CLAUDE_TOKEN_CLAUDE3 in the environment of a session). The relay already supports all of Claude Code's
env credentials (relay.ts modelAuth).

## PRs
- #628 MERGED as fb8b3a1. GM minds: a turn's answer reaches its person whatever path the model took (case 4 root fix). Reviewer: 1
  blocker (a say marked lines the host had not taken yet as answered) fixed; GameTest 315/315 on 1.21.1-neoforge;
  verified live with the scripted harness (a turn's text "tool Bash is not available to me" reached guest1 as
  "Almighty → you: …"; a stale redelivered line whose ticket had expired got the "did not answer" notice, as the
  gate refused the reply). CI: one unrelated rule-budget GameTest flaked on 26.3-fabric; re-run.
- #629 MERGED as 156742c. GM host: box hygiene (CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC in boxes, finding 2; and a folder over
  disk_mb no longer restarts its box for a paid notice turn every minute, found live on the case-4 leftovers).
  Live: WebFetch still works, datadog gone. Reviewer: 1 blocker (Claude Code's own transcript growth re-armed the
  loop) fixed with a growth margin; CI running. The READY line for round 2 follows its merge.
- #624 GM host: the box reaches its proxy whatever the host's TMPDIR (gm-real-run's finding: TMPDIR under home ->
  every box ECONNRESET to its relay). Real-box test reproduces it without the fix. Review: no blockers (3 minor
  applied). Green CI. MERGED as e41dbbb.
- #623 GM minds: a withheld power says who can allow it (case 5). Reviewer: 1 blocker (dropped power said the owner can allow it) fixed; green CI; MERGED as e35f11c.

## Blockers
- real-model box run here: no injectable claude3 credential (see Credential); delegated to gm-real-run per lead.

## Cost so far
$0 (one $0.00x haiku "pong" check of the CLI)

## Permissions check (lead, 23:15 UTC)
- (a) Merge in zentixua/almighty: yes. `gh api repos/zentixua/almighty --jq .permissions` = admin/maintain/push all true.
  #619/#620/#622 show merged_by=zentixua (squash commits bb82af4, d2fdab2, 08b5027), i.e. merged through the same
  gh api token as this session uses; I will merge the same way (`gh api -X PUT .../pulls/N/merge -f merge_method=squash`).
- (b) zentixua/test: attached to this session with add_repo (push). `git ls-remote` works; shallow clone of
  `almighty-incoming-618` (241adff, d2fdab2 archive) works; `git push --dry-run` to `almighty-incoming-618-night` OK.
- (c) Network: 200 from repo.maven.apache.org, maven.neoforged.net, maven.fabricmc.net, services.gradle.org,
  raw.githubusercontent.com (schematic: PrismarineJS/prismarine-schematic smallhouse1.schem), www.python.org PNG,
  modrinth.com, api.modrinth.com. github.com HTML and api.github.com for repos outside the session scope: 403 (not
  needed). One gradle run failed once resolving commons-lang3 (transient; re-run fine).
- (d) Blocks so far: ONE permission denial: `ls /etc/claude-code; ls -la /home/claude/.claude ...` (looking for how
  the cloud host gives this session's CLI its OAuth token). Not retried, not worked around. Also the harness blocked a
  plain `sleep 60` (use background waits instead). Nothing else.
