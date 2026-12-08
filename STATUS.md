# game-1207b-build: status

Agent-Task: game-1207b-build. Tracking PR: #655. Updated 2026-12-08.

## Merged (each: unit tests + GameTest where the mod changed, CI "Сборка и тесты" green on every node, one `reviewer` round, rebased on fresh main before its merge)

| Item | PR | What |
|---|---|---|
| E | #656 | `job` list rows concise (value, output, undo_partial and `*_ms_max` only in detail) |
| C | #658 | A mind's unasked note says what changed (`rule 7 in mind:judge/screen off: …`) |
| A | #660 | `gm.call` in scripts takes the MCP tool names (`Tools.route`); a wrong name is a 404 that lists the tools |
| B | #659 | `rule list` with `detail` returns the script text; without it script bodies show as `true` |
| D | #662 | A box reads only what it is given: `/` denied, program roots re-opened read-only; probe step "the box cannot see into …" |
| 6 | #664 | `[voice] utterance_seconds` (default 60, the provider limit as verified; #663 tracks the provider's own maximum) |
| V, D checks | #666 | `tools/hostcheck/disk-cap.sh`, `tools/hostcheck/box-closed.sh` (+ `box-closed.mjs`) |
| checks follow-up | #667 (merged) | box-closed: the user unit's PATH; the served server and its Crafty checked by default |

Final main: `41e9e2f22cc920bf0886ee81524c7891d237b6c8` (after #667, which changes only `tools/hostcheck/`; the mod and
host in the archive are those of `2c642084021f7dae46b96659872eac728dfbf105`).

`docs/proposals/game-1207b/` was never on main (only on `claude/game-1207b-proposal`), so nothing to remove there; the
lasting facts are in `docs/architecture/` (minds.md, scripts-and-rules.md, harness.md, bots-compat-voice.md,
bridge-and-mcp.md).

## The two netcup checks

Both read-only: no sudo, no restart, write only a temp folder they remove; PASS/FAIL lines, exit 1 on any FAIL.

- `tools/hostcheck/disk-cap.sh [--state-dir DIR] [--cap-mb N]`: does a killed Bash task's output stay, and does the
  sweep's sum (`diskBytes`) count it; what a file deleted while still written costs unseen; the minds' folders
  against `disk_mb` (skipped when the state_dir is not readable by the caller).
- `tools/hostcheck/box-closed.sh [--host-dir DIR | --from-git REF] [--config FILE] [--state-dir DIR] [--home DIR] [--crafty DIR]`:
  one throwaway mind's box built by the host's own code; `/srv`, `/home/*`, Crafty and the real state_dir must show
  nothing inside, and Claude Code must answer `--version` inside.
  - The installed host (c6a5e08) predates #662 and is expected to FAIL; to check the closed box before installing:
    `tools/hostcheck/box-closed.sh --from-git main` (builds main's host in the temp folder; needs network for npm).
  - No restart of the GM host is needed for either script.
  - Run as the user the host runs as. Under the systemd unit's DynamicUser, its Environment= is read with
    `systemctl show`; what the caller cannot read outside is "nothing to compare", never a PASS.

## Netcup results (lead, 08.12 ~07:05 UTC, main 2c64208)

- `disk-cap.sh`: PASS (a killed task's output stays, stops growing, the sweep counts it; companion-zentixua 9 of 2048
  MiB). V: no sweep bug, no code change.
- `box-closed.sh --from-git main`: PASS (`/srv`, `/home/ubuntu`, the state_dir; Claude Code runs inside). Control: the
  installed host FAILs `/srv` as expected.

## Update archive from the release (current)

zentixua/test branch `almighty-incoming-1.0.0-alpha.1`: `INSTALL.md`, `almighty-1.0.0-alpha.1-update.zip`
(sha256 `0d79c0ad979c1ef39dd095671234e73a087b181356a2fa41ca6a3d834db43485`, also in `.sha256`). The jar is the
v1.0.0-alpha.1 release asset (sha256 `1fea998c…dcb7a`, the same as the release digest). Host and plugin come from tag
v1.0.0-alpha.1 (979b20b): all 8 files of `git diff c6a5e08..v1.0.0-alpha.1 -- mcp/gm/host plugin`. INSTALL.md lists the
PRs and has backup and rollback steps.

## Update archive (over c6a5e08), SUPERSEDED by the one above

zentixua/test branch `almighty-incoming-1207b`: `INSTALL.md`, `almighty-1207b-update.zip`
(sha256 `13fe6b43ad9716b2be8c4f97ea1a3160e4a1d29be56d33ea094d15b7c6cb4f25`, also in `.sha256`). Holds the
1.21.1-neoforge jar `almighty-1.0.0-alpha.1+1.21.1-neoforge.jar` (new name: the old jar is removed), the changed host
and plugin files, `SHA256SUMS`. No owner setting is required; `[voice] utterance_seconds` is optional (default 60) and
`[workspace] read_only` only if `--check`'s canary box fails.

## Needs Artem's word

- Any public release (GitHub release, Modrinth, CurseForge) of these changes.
