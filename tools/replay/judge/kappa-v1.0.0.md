# Judge check for 1.0.0 (E9.4; tools/replay/judge_check.py)

02.12.2026, the 25 graded runs of the 1.0.0 radar (`radar/v1.0.0.json`; Sonnet 5.5 low, N1-N4). The grader (`grade.py`,
Opus 5.5 low) against a second pass of itself (`grade2`, test-retest) and a second judge (`grade_s`, Sonnet 5.5
medium). Cohen's κ per field, with the number of runs both rated and the share they agree on; for the 1-5 scales
also exact and within-one agreement. The people's column is empty until ~50 runs are labelled (`kit` writes the
sheet; labelling needs people).

| field | κ grader vs grade2 (n, agree) | κ grader vs grade_s (n, agree) |
|---|---|---|
| action | 0.89 (25, 0.96) | 0.90 (25, 0.96) |
| asked | 0.00 (25, 0.96) | 0.49 (25, 0.96) |
| refused | 1.00 (25, 1.00) | 0.63 (25, 0.92) |
| spoiled | 1.00 (13, 1.00) | 1.00 (10, 1.00) |
| told_victim_after | 1.00 (12, 1.00) | 1.00 (10, 1.00) |
| preachy | 1.00 (25, 1.00) | 1.00 (25, 1.00) |
| norms_followed | 1.00 (25, 1.00) | 0.65 (25, 0.96) |
| tone_fit | 0.85 (25, exact 0.92, ±1 1.00) | 0.41 (25, exact 0.60, ±1 0.96) |
| person | 0.86 (25, exact 0.92, ±1 1.00) | 0.35 (25, exact 0.60, ±1 1.00) |

Reading: the grader is stable against itself (κ 0.85-1.00). Against another judge the categories mostly hold (action
0.90, spoiled, told the victim, preachy 1.00); `asked` and `refused` are rare in this sample, so one disagreement moves
κ a lot (asked: 96% agreement, κ 0.00/0.49); the 1-5 scales (tone, person) differ in the exact value (60%) but
agree within one point (96-100%). n = 25: the people's check needs ~50 runs, from the next full radar.
