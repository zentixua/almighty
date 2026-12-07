# game-1206-io status (P3 long input, P4 tool output, P5 Incoming issue draft)

Updated 2026-12-07.

## Plan
- P3: per-person quiet window in the GM host (lines within it arrive as one turn, verbatim); 26.x `/gm` dialog with a
  multiline input (2000); 1.21.1 optional client box over `almighty:ui`.
- P4: compact JSON, central per-tool size cap with truncation saying how to get the rest, `status`/`job` concise with
  `detail`, constant info once in instructions, envelopes only on change, CI size check.
- P5: Incoming issue draft below.

## Merged PRs
- #638 P3 layer 1: a person's lines in quick succession reach the mind as one turn (`[minds] quiet_s` 3 s; `host.ack also`)
- #639 P3 long-text box: `/gm` alone opens a vanilla dialog (26.x, multiline up to 2000) or the client part's box (1.21.1, `compose`); text marked `input: box`; the host marks continuation lines so no line forges an envelope
- #641 P4 tool output: compact JSON; per-tool result budget with `truncated {cut, rest}` and the call for the rest; `status`/`job` concise with `detail`; profile, style and norms once in the MCP instructions; host sends `in:` only on change; CI GameTest on result sizes

## Log
- started; reading code
- P3 quiet window coded (mod + host), unit and host tests green; P5 draft written

## P5: issue draft for zentixua/incoming (the lead files it)

```markdown
### Nuke cleanup: most outer damage of a 300 kt detonation is unfinished when `incoming clear` runs

**Seen in:** the 06.12.2026 Open Skies game session (Almighty game master driving Incoming through its commands).

**What happened.** The game master detonated 300 kt nukes (`incoming.nuke`). The destruction near ground zero
completed, but most of the outer damage rings (the blast and fire zones farther out) were still unfinished when
`incoming clear` was run afterwards. `clear` ended the detonation's pending work, so the outer area stayed
half-done: the crater and inner ring finished, the outer rings partly or not applied.

**Expected.** One of:
1. a detonation's damage completes in full (bounded per tick) unless it is explicitly cancelled, and `incoming clear`
   says what it cancels (e.g. "3 detonations had N of M chunks left; cancelled"); or
2. `incoming status` reports per-detonation progress (chunks done / total, rings pending), so a caller can wait for
   it before `clear`; or both.

**Why it matters.** An automated caller (an AI game master, a datapack, a script) cannot tell a finished detonation
from one still working, so it clears too early. With a progress readout or a completion event it can wait; with a
`clear` that reports what it cut, the operator at least knows the result is partial.

**Notes for reproduction.**
- Large yields reach far beyond the loaded area; outer rings wait on chunk loading (Incoming's `StopDrain` path).
  Run `/incoming nuke` with a 300 kt yield on a dedicated server with players near ground zero only, then
  `incoming clear` after the inner crater finishes; the outer rings stay unfinished.
- Worth checking whether outer rings stall on chunks nobody holds a ticket for (then they never finish without
  players nearby), separately from `clear` cutting them.

**Asks.** (a) progress per detonation in `incoming status` (machine-readable), (b) `clear` reports what it cancelled,
(c) optionally an event when a detonation finishes, so callers can react instead of polling.
```
- #638 merged (CI green, review: no blockers, lesser points fixed). P3 dialog/client box in progress (separate PR); P4 coded, testing
- P4 PR #641 opened (1.21.1 build + 319 GameTests green locally); review round running. P3 dialog/client box PR in CI (fork)
- #641 review blockers fixed (Brief from the cut result, file read whole, hints route, jobs owner, area) with tests; #639 review blocker fixed (envelope forging by a line break, host marks continuation lines); both in CI
- #639 merged (review blocker fixed; one flaky lag-guard GameTest on 26.1.2-fabric passed on re-run). #641: size GameTest dropped minds/scopes (they hold every earlier test's); main merged, CI running
- #641 merged. Done.

## Not done, with reasons
- `[✎]` button on GM messages (REVIEW.md Step 1): not in the approved task text.
- `status`/`job` deltas with `after`: the concise forms are already small; a delta needs per-caller state.
- `gm/base.md` lines 52/126 still say norms/profile are "in `status`" (now with `detail` and in the instructions): base.md is pinned; changing it needs the paper and live measurements.
- Live harness does not record tokens per tool result; the CI bound is `GmStatusGameTests.typicalResultsFitTheirBudgets`.
- Load-gate p90 now includes the 3 s quiet window (`[minds] quiet_s`); the baseline was not re-measured (no live runs in this task).
