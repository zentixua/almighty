#!/bin/bash
# Character matrix: reps interleaved across models and norms so drift spreads evenly. REPS (default "1 2") and
# MODELS (default "sonnet opus") narrow it; then grade.py and analyze.py.
cd "$(dirname "$0")"
for rep in ${REPS:-1 2}; do
  for m in ${MODELS:-sonnet opus}; do
    for n in N1 N2 N3 N4 N5; do
      echo "=== $(date -u +%H:%M:%S) $m $n r$rep"
      python3 -W ignore char.py $m $n $rep || echo "FAILED $m $n r$rep"
    done
  done
done
echo "=== $(date -u +%H:%M:%S) batch done"
