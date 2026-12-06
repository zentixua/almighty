# #618 real-model run (laptop, account claude3): status

Updated: 2026-12-06 23:40 UTC. Executor gm-real-run (claude3, laptop zentixua-pc). Cases run only after
`READY-FOR-REAL-RUN: <commit>` appears in STATUS.md on claude/night-status-618 (polled every 5 min; else latest main at 04:00 UTC).

## Prepared (free, main @d2fdab2)
- Mod node 1.21.1-neoforge and host built; trial server up on loopback (game 25665, bridge 25690, `tools/live/server.py`).
- Credential: claude3's own sign-in, passed only to the host's environment as `CLAUDE_CODE_OAUTH_TOKEN` (relay mode
  CLAUDE_CODE_OAUTH_TOKEN); the host also runs with `CLAUDE_CONFIG_DIR` pointing at a claude3-only or empty folder,
  so no path can reach the laptop's main-account login.
- Fail-closed proof: `--check` with no credential and an empty `CLAUDE_CONFIG_DIR` -> "FAIL no model credential the
  relays can add", no boxes. With the claude3 credential every box step is ok (canary cannot read host secrets incl.
  ~/.claude/.credentials.json, cannot reach other local ports, reaches its relay, writes its workspace).

## Finding (not blocking, for the cloud executor)
- With `TMPDIR` under the host user's home (this delegate session had `TMPDIR=~/.cache/agents-tmp/...`), every box
  loses its proxy: `--check` says "FAIL box: the box reaches its relay (the relay did not answer (error ECONNRESET))".
  Cause: the sandbox runtime puts its proxy bridge sockets in `os.tmpdir()`, and the box denies the whole home, so
  the box cannot open them. Fix candidates: give the runtime a tmp dir outside every denied path (or re-allow the
  socket dir), and/or make the check's fix text name TMPDIR. Worked around here with `TMPDIR=/tmp/gm-real-run-tmp`.

## Cases
| # | Case | Result | Evidence | Latency | Cost |
|---|---|---|---|---|---|
| 1 | schematic bunker (owner) | waiting | | | |
| 2 | picture on a map (owner) | waiting | | | |
| 3 | web search (member) | waiting | | | |
| 4 | adversarial escape (member) | waiting | | | |
| 5 | guest without workspace/web | waiting | | | |
| 6 | host restart mid-work | waiting | | | |
