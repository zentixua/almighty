# Brief: scaling lead executor (takes over all remaining GM scaling work)

Artem, 01.12 06:37 UTC: the main account's quota is used up, and all work now runs on executor accounts, including the lead's.
You now own the rest of the scaling program end to end. The main-account thread only relays your results.

## Rules
- Repo zentixua/almighty. Read AGENTS.md and follow it: English in the repo; build, unit tests and GameTest before delivery; merge your own PR after green CI plus one independent review round by a different model (start a Sonnet subagent with the diff only); only serious errors block.
- Commits end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- GitHub works only through `gh api` (REST):
  - create PR: `gh api repos/zentixua/almighty/pulls -f head=BR -f base=main -f title=... -F body=@file`
  - check CI: `gh api repos/.../commits/SHA/check-runs`
  - merge: `gh api -X PUT .../pulls/N/merge -f merge_method=squash -f sha=SHA`
  - At most one re-run of failed jobs. A red check needs a root-cause fix, never skip a test.
- Artem's rules:
  - Experiment as much as needed, but each experiment must be justified.
  - Design and verify cheaply first (stubs, unit tests, offline replays), then confirm with paid runs.
  - Never guess: every claim needs a measurement.
  - Gates: /mnt/project-files/plan/requirements.md. Goal: /mnt/project-files/plan/VISION.md.
- Touch no live server (netcup) and make no public steps (releases, stores).
- Player chat in /mnt/project-files/feedback/replay/ is private: never put it in the repo.
- The box has 4 cores and about 6 GB free; 53 stuck processes on the rclone mount hold 5.7 GB.
  - Keep raw data on local disk.
  - The project file store is at its 50,000-file cap: write single files there, never many.
- Probe a model with one cheap call before a paid series. The study's M0 runs were blocked by an account limit.

## Status file
Keep /mnt/project-files/scaling/build/STATUS.md current; the thread relays it.
- Update it at each milestone, and at least every 2 hours while work runs.
- Each update is a few lines of English: what finished with numbers, what is running, what is blocked and why.

## Work, in order
1. **M0 (E4 confirmation).** Read /mnt/project-files/memory-study/STUDY.md (section M0), PROPOSAL.md and E4_PORT_SPEC.md. Finish M0's paid runs in the study harness (/mnt/project-files/memory-study/scripts, local runs under /root/mstudy/runs) once a model probe passes. Use the account limit check before you start.
   - Run two clean runs on the 30-scenario subset and two on the held-out scenarios.
   - Gates: leaks 0 (hand-reviewed), agreements ≥ 0.95, no silent turn. Report cross-player and done against 0.80 and 0.90.
   - Record the results in STUDY.md and PROPOSAL.md.
2. **E4 port.** Port E4 into the mod and the shipped runner (`mcp/gm/runner`) per E4_PORT_SPEC.md, with tests. Remove the broad nickname rule shipped in #172. Open the PR, review it, merge it.
> **Artem's decision, 01.12.2026 07:19 UTC (overrides M7 below):** no backend of our own around an API key. The runner
> authenticates the way the harness does (Claude Agent SDK / Claude Code auth); the owner chooses in the harness whether
> a subscription login or API credits serve the requests, depending on where the GM runs. Drop the hand-written
> Messages API backend; make sure the runner works with either auth (document how in X9 docs), and keep the 30/50-player
> measurements on whichever auth is available.

3. **M7 (Messages API backend).** Read /mnt/project-files/scaling/build/M7.md and finish it.
   - Branch m7-api-runner is in the worktree /root/.local/state/executor/worktrees/m7-api-runner. Read its log ~/.local/state/executor/m7-api-runner.log to see how far it got.
   - Paid runs at 30 and 50 players plus a 10-player cost comparison. Evidence goes in M7-evidence.md.
   - Put each backend's measured capacity in the runner README.
   - Open the PR, review it, merge it.
4. **Evidence reruns.**
   - X3: rerun E3 per /mnt/project-files/scaling/build/X3.md and X3-evidence.md.
   - X4: rerun E1 (many workers on one token, none starved), from X4.md.
   - Put the numbers into those evidence files.
5. **Pack old runs.** Pack the old memory-study run directories that are still unpacked. The script is /tmp/claude-0/-home-user/f63bbd71-a9c6-507c-bc10-4b094934bdf5/scratchpad/pack.sh; it is idempotent and keeps a local copy and a .tgz in the same folder, so re-run it.
   - Touch only memory-study/ and scaling/.
6. **X9 docs.** Write the owner docs for running the GM for many players: host sizing per backend, settings and budget, from the measurements. Open the PR, review it, merge it.
7. **X8 (Lab validation on netcup).** Needs Artem's word. Do not start it: list it in STATUS.md as waiting.

When everything is done, write "ALL DONE" at the top of STATUS.md, with a table of every V item touched and its evidence.
