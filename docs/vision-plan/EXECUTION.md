# EXECUTION: order of the Vision issues as parallel lanes for 2 accounts

Source: `issues.json` (same folder). 11 epic trackers + 84 work issues + 1 deferred (D.1, not scheduled) + FINAL.
Keys are the issue keys; "→" means "after". Each issue is one PR (0.5–2 days); every PR keeps `main` releasable and
Open Skies working.

## Lanes (who may run at once without touching the same files)

| Lane | Area (files it owns) | Issues |
|---|---|---|
| **R — rights** | `J/policy/**` (Gate, Confirmations, ContentLimits, Quotas, Decide, rights/), `J/GmServer.java` decision code, `J/act/ChatActions`, `J/bot/Bots` zone check, profiles and effect data | E0.6, E0.7, E1.1–E1.6, E2.1–E2.16, E3.9, E8.6, E10.1–E10.2 |
| **J — journal and documents** | `J/audit/**` (Journal, Pause, StrikeShots), `J/mixin/**`, `J/work/**`, `J/building/**`, `J/world/GlobalLane|Consistency`, `J/rules/**`, `J/command/AlmightyCommand` (stop/undo/cancel), `J/policy/ConfigFiles|PolicyFile`, `J/knowledge/Norms`, new `DocumentStore` | E0.8–E0.12, E3.1–E3.8, E3.10, E3.11, E4.1–E4.5, E5.1–E5.4, E6.1–E6.6 |
| **W — words, requests, runner, proof** | `J/feed/**` (Requests, Inbox, Limits, Status), `J/policy/Tickets`, `J/bridge/**`, `J/memory/**`, `J/knowledge/Notes`, `J/mcp/**`, notes and `gm/` text, `mcp/gm/**`, `tools/**`, `docs/**`, CI workflow | E0.1–E0.5, E0.13, E0.14, E5.5, E5.6, E7.1–E7.7, E8.1–E8.5, E8.7, E9.1–E9.4, FINAL |

Shared hot spots (expect rebases, keep PRs small, merge quickly): `J/GmServer.java`, `J/Api.java`, `AGENTS.md`,
`en_us.json`/`ru_ru.json`, `R/data/minecraft/almighty/effects/vanilla.json`. Two executors never edit the same issue's
files; when two lanes must both touch `GmServer.java` in the same wave, the later PR rebases on the earlier one.

## Assignment to 2 accounts

- **Account 1** runs lane **R** (the long critical chain) and, when R is blocked waiting for Open Skies, picks up
  lane J's E6 items whose dependencies are met.
- **Account 2** runs lanes **J** and **W**. They share almost no files, so Account 2 may run one J executor and one W
  executor at the same time; if it runs only one executor, alternate J and W per wave as listed.

## Waves

Each wave lists what each lane does, in order. An item may start as soon as its `depends_on` are merged; the waves are
a guide, not a barrier.

### Wave 1 — fixes now (E0) and starters, no dependencies
- **R (Acc. 1):** E0.6 quota by effect → E0.7 click teleport → E1.1 GameTests on a profile → E2.1 RightsTable unwired.
- **J (Acc. 2):** E0.8 pause-all and owner jobs → E0.9 `/almighty stop` → E0.10 undo since → E0.11 truncated changes →
  E0.12 weather → E3.1 delete job undo → E3.11 persist request groups.
- **W (Acc. 2):** E0.1 vision merge → E0.2 ticket = request → E0.3 away → E0.4 told drops → E0.5 answered up to k →
  E0.14 runner `max_live` → E0.13 hardened unit + docs → E9.1 replay relabel → E7.5 mod notes.
- **Gate:** cut a release with E0 (needs Artem for the public release step) so Open Skies gets the quota fix (E0.6)
  before E1.4.

### Wave 2 — leave legacy; journal record types; documents; base text
- **R:** E1.2 rule commands by effect → E1.3 v1 → `legacy` template → **E1.4 Open Skies PR** (lead/Artem open it in
  open-skies-friends; then one week of audit) → E1.5 delete requester questions → E1.6 delete askAdmin/shadow.
  While E1.4's week runs: nothing else in R can switch decisions (ADR-4); Account 1 takes E6.5 (resource-pack spike,
  no shared files) and E2.1 polish/benchmarks.
- **J:** E3.2 globals → E3.3 block entities → E3.4 kills → E3.5 script-rule fires → E3.6 bot minutes → E3.7 age/bytes →
  E4.1 document store → E4.2 all writers → E4.3 change pointers.
  (E3.5 touches `J/rules/Rules.java`; R's E1.2 touches the rule guard in `GmServer`: merge E1.2 first if both are open.)
- **W:** E7.1 base (after E9.1) → E7.6 `keep_private` contract → E9.2 load test in release → E8.4 per-worker limits →
  E8.5 config ceilings (after E0.4) → E8.2 warm pool option (after E0.14).

### Wave 3 — the rights table switch and what hangs on it
- **R:** E2.2 switch at zero diffs (after E1.6) → E2.3 node defaults as data → E2.4 zones by kind → E2.5 one
  `how_much` → E2.6 content kinds → E2.7 `ask` column + no-decider outcome → E2.9 deny-list split → E2.10 Forgery and
  CommandVolume on parsers → E2.11 agent column → E2.8 named defaults → E2.13 rights view → E2.12 bots at world events.
- **J:** E3.8 `undoable` per kind (after E3.2–E3.4) → E3.10 area snapshots → E4.4 export/import → E5.1 one rule lever
  (after E3.5, E1.2) → E5.2 rule undo (after E4.3) → E5.3 wake (after E0.2) → E5.4 wake budget.
- **W:** E7.2 roles (after E7.1, E4.1) → E5.5 runner system requests (after E5.3) → E9.3 radar → E8.1 recall gate +
  `/clear` probe (after E9.2) → E7.7 agreement gate, word lists out.

### Wave 4 — levers on the table, words on the table, scale
- **R:** E3.9 P5 default row (after E3.8, E2.7) → E2.14 words propose rows (after E4.2) → E2.15 generic buttons →
  E2.16 retire `give` → E8.6 conflicts from kinds → E10.1 player view → E10.2 disguise row and join lines.
- **J (or Account 1 when free):** E6.1 stop wrapper (after E2.9) → E6.2 reload wrapper → E6.3 GM datapacks → E6.4 pack
  classification (after E2.6) → E6.6 resource packs (after E6.5) → E4.5 file kinds (after E2.3).
- **W:** E7.3 per-GM names and routing (after E7.2, E2.11) → E7.4 base-only system prompt → E5.6 slim almighty-chat,
  delete crash_guard (after E2.9) → E8.7 workshop → E8.3 pool default (after E8.1, E8.2) → E9.4 judge κ (needs
  people to label ~50 runs: ask Artem early, in wave 2, so labels are ready).

### Wave 5 — close
- **FINAL** re-audit against `docs/VISION.md` by a fresh session that wrote none of the code (after every epic
  tracker is closed). D.1 (owned zones) stays deferred unless live games show a need.

## Critical path and sync points

E0.6 → E1.1 → E1.3 → E1.4 (Open Skies, +1 week) → E1.5 → E1.6 → E2.2 → E2.3 → E2.7 → E3.9 → FINAL.
Everything in lanes J and W runs beside it. Sync points that need the lead or Artem:
1. Release with E0 (public step: Artem's instruction).
2. E1.4: PR in open-skies-friends and the one-week audit watch.
3. E9.4: human labelling.
4. E8.3: switching the runner default only after E8.1's recall gate.
5. Every later release: E9.2's load test and E9.3's compare gate must be green.

## Rules for executors
- Read AGENTS.md and the issue's evidence files; the evidence folder is `/mnt/project-files/vision-plan/`.
- Do not take an issue whose `depends_on` is not merged.
- One review round by a model that did not write the code; merge after green CI.
