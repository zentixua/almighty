# game-1206-fixes status

Updated 2026-12-07T00:54:41Z.

## Merged
- #625 B3 measured TPS (status tps/tps_60s, lag guard)
- #626 B8 one reply is one message
- #627 B11 + B12 confirmation note "asked again"; forgery guard refuses the prompt shape (two security review rounds)
- #630 B1 + B9 default `for` for a mind serving one person; a mind's own rules/jobs/changes

## Open PRs
- #631 B2 script file IO refused + over_budget/script_overrun: review done; CI re-run (flaky testClockHoldEndsByItself on 26.1.2-fabric). Not changed: the 10 s owner script cap (needs Artem)
- #632 B15 skill example front matter: review done, CI was green; merged origin/main, CI again
- #633 B14 voice up to 2000 characters: review done (nothing blocks), notes fixed; CI again after a GameTest fix
- #634 B10 refused/expired clicks traced (player stream, audit, note to the sending mind), buttons live 60 min: review done (nothing blocks), notes fixed; CI
- #635 B4 (a) mind.open returns `unasked` (role, lacking nodes, dropped, who can allow), (c) batch refusal names the refused commands and the mod command that lowers the batch: review done (nothing blocks), notes fixed; CI
- #636 B6 host compacts a mind past compact_at_tokens (120000) after that turn: review running

## Queue
All OURS items are coded and in PRs. Left for Artem: B4(b) lending a bounded grant to a mind by the person's click (a new
consent-grant shape, not a repair); B2 lowering the owner's 10 s script cap; B14 typed-input features (new features).

## Skipped / out of scope
- B5 MODEL (tools adequate; the time went into worker model steps).
- B7 MODEL for the stale boss bar; a task status line is an optional feature, not a repair.
- B13 Incoming side (zentixua/incoming) out of scope; memory "lesson" is MODEL.
- B15: unprefixed tool names UNCLEAR (skipped); sticky scope.open MODEL; failover: no fault; host plugins already fixed by #619.

## Log
- 2026-12-06T22:08:53Z waiting for bug list
- 2026-12-06T22:08:53Z ping received
- Build cost: JDK 25 had to be fetched (container has 21); one node build + unit tests ~4.5 min.
- 2026-12-07T00:07:56Z container restarted (~23:10-00:07 lost); resumed: B3 review fixes pushed, fixing #627 blockers, then merges, then B1+B9
- 2026-12-07T00:14:54Z merged #625, #626; opened #630 (B1+B9)
- 2026-12-07T00:21:08Z #627 and #630 review fixes pushed; next B2 (script time cap)
- 2026-12-07T00:29:40Z merged #627, #630; opened #631 #632 #633
- 2026-12-07T00:38:36Z #633 review fixes pushed; B10 and B4(c) coded
- 2026-12-07T00:54:41Z opened #634 (B10), #635 (B4), #636 (B6); review fixes pushed for #633 #634 #635; #631 CI re-run
