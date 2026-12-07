# P1 rights: status (executor game-1206-fixes)

Design: REVIEW.md, Step 3 "P1, rights" (branch claude/game-1206-review). Work branch: `claude/p1-rights` and follow-ups.

## Plan (focused PRs)

1. **Turn principal by code.** Every delivery records its actor (a line: its speaker; a note: its writer; a rule
   note: the rule's creator and the speaker whose words it carries; a click note: the clicker). A mind's calls act as
   the weakest actor of its current work (everyone whose delivery the host handed since the mind was last idle, else
   the mind's owner). The host reports `busy` (turn running or background task live), so a background task keeps
   its turn's principal. `for` only narrows. Results say `as: "Ann (member)"`; `mind.open` returns `own_turns`
   instead of `unasked`. Deleted: `[minds] ticket_minutes`, ticket holds for minds, the `for` default (B1) and its
   several-persons branch, `capPersons`. Tests: confused deputy (newcomer's line to an owner's mind), rule note
   carrying a speaker, helper mind opened by a weaker turn, long task after a background job.
2. **Live re-check of long-lived work.** Jobs, rules, buttons and scripts record their principal and are checked
   against its current rights at each effect. Lost rights pause the work's scope; its person and the owners/admins
   are told once; `scope adopt` lets someone whose rights cover it take it over. Tests: demoted admin, job, rule,
   button, script.
3. **Rights-table rows naming minds.** `ForAgent` widened to mind/scope paths with `until`, visible to the players it
   affects ("players may ask mind chaos-god for X until 23:00"). Test: the row lets a member's line through that one
   mind only, and stops at `until`.

## Progress

- 07.12 08:30 UTC: PR 1 in progress (Gate principal, Minds acting set, host `busy`).
- 07.12 08:54 UTC: PR 1 is #642 (all 319 GameTests and unit tests green locally; merged with P3 #638); review and CI running. Next: PR 2.
- 07.12 09:27 UTC: PR 1 #642 merged (after review: a turn holds only what every person it carries may; notes carry quoted authors and button minters). PR 2 (held work, /gm adopt) on claude/p1-held, GameTest running.
- 09:51 UTC: PR2 #643 (held work, /gm adopt) open; GameTest 324/324 green locally; review and CI running. Next: PR3 (rights-table rows naming minds, with until).
- 10:10 UTC: PR2 #643 merged (held work, /gm adopt; review fixes: adoption on the adopter's own rights, only the moved pieces' scopes). PR3 #644 open (rights-table rows through one mind with until, shown in /gm who); GameTest 325/325 locally; review and CI running.
- 10:23 UTC: P1 done. Merged: #642 (a turn acts as everyone whose words it carries; no ticket TTL, for only narrows), #643 (held work, notices, /gm adopt), #644 (rights-table rows through one mind with until, decided by node and by effect, shown in /gm who). Known limit: a build admitted other than by the build node (by-effect profile, consent) is not re-checked while it runs.
