#!/bin/bash
# Character matrix: reps interleaved across models and norms so drift spreads evenly. REPS (default "1 2") and
# MODELS (default "sonnet opus") narrow it; ROLES (default "companion"; e.g. "companion chaos helper story host") runs
# each role template too (the radar's role axis, G21); then grade.py and analyze.py.
cd "$(dirname "$0")"
for rep in ${REPS:-1 2}; do
  for m in ${MODELS:-sonnet opus}; do
    for role in ${ROLES:-companion}; do
      for n in N1 N2 N3 N4 N5; do
        echo "=== $(date -u +%H:%M:%S) $m $n $role r$rep"
        REPLAY_ROLE=$role python3 -W ignore char.py $m $n $rep || echo "FAILED $m $n $role r$rep"
      done
    done
  done
done
echo "=== $(date -u +%H:%M:%S) batch done"
