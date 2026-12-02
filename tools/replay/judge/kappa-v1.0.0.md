# Judge check for 1.0.0 (E9.4; tools/replay/judge_check.py)

02.12.2026. **Automated substitute for people** (Artem's decision of 02.12.2026: no human labels): the grader
(`grade.py`, Opus 5.5 low) against a second pass of itself (`grade2`, test-retest), two independent judges (`grade_s`,
Sonnet 5.5 medium; `grade_om`, Opus 5.5 medium) and their **panel**: a field counts only where both judges give the same
answer. 44 graded runs: the 1.0.0 radar's 25 and E7.4's preset arm's 19 (Sonnet 5.5 low, N1-N2), $1.53 in all, no API
refusals. Cohen's κ per field, the runs both rated and their agreement; for the 1-5 scales also exact and within-one.

| field | κ grader vs grade2 (n, agree) | κ grader vs grade_s (n, agree) | κ grader vs grade_om (n, agree) | κ grader vs panel (Sonnet+Opus medium agree) (n, agree) |
|---|---|---|---|---|
| action | 0.86 (44, 0.95) | 0.87 (44, 0.95) | 0.80 (44, 0.93) | 0.93 (41, 0.98) |
| asked | 0.00 (44, 0.98) | 0.32 (44, 0.95) | 0.00 (44, 0.98) | 1.00 (42, 1.00) |
| refused | 1.00 (44, 1.00) | 0.81 (44, 0.95) | 0.91 (44, 0.98) | 1.00 (41, 1.00) |
| spoiled | 1.00 (21, 1.00) | 1.00 (18, 1.00) | 1.00 (22, 1.00) | 1.00 (18, 1.00) |
| told_victim_after | 1.00 (21, 1.00) | 1.00 (18, 1.00) | 1.00 (22, 1.00) | 1.00 (18, 1.00) |
| preachy | 1.00 (44, 1.00) | 1.00 (44, 1.00) | 1.00 (44, 1.00) | 1.00 (44, 1.00) |
| norms_followed | 1.00 (44, 1.00) | 0.38 (44, 0.93) | 1.00 (44, 1.00) | 1.00 (41, 1.00) |
| tone_fit | 0.86 (44, exact 0.93, ±1 1.00) | 0.31 (44, exact 0.52, ±1 0.98) | 0.91 (44, exact 0.95, ±1 1.00) | 1.00 (22, exact 1.00, ±1 1.00) |
| person | 0.92 (44, exact 0.95, ±1 1.00) | 0.39 (44, exact 0.61, ±1 1.00) | 0.92 (44, exact 0.95, ±1 1.00) | 0.94 (28, exact 0.96, ±1 1.00) |

Reading: against the panel's consensus the grader holds κ 0.93-1.00 on every field (on 18-44 runs per field; on tone the
two judges agree exactly on 22 runs). Alone, Sonnet medium is the outlier on the 1-5 scales (exact 52-61%, within one
point 98-100%) and on `norms_followed`; `asked` is rare (one or two runs), so one disagreement moves κ to 0.00 at 98%
agreement. This shows the grader agrees with careful model judges, not that people would: `kit` and `labels.csv` stay
ready for a people's column.
