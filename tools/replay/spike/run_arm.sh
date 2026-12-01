#!/bin/bash
# usage: run_arm.sh <arm: a|b|c> "<reps>"   (Q7/Q12 spike; env from $TMPDIR/words/env.sh)
cd "$(dirname "$0")/.."
. $TMPDIR/words/env.sh
arm=$1
case $arm in
  a) export REPLAY_PROMPT_MODE=append ;;
  b) export REPLAY_PROMPT_MODE=append REPLAY_PREFIX=$PWD/spike/base.md:$PWD/spike/roles/companion.md ;;
  c) export REPLAY_PROMPT_MODE=system REPLAY_PREFIX=$PWD/spike/base.md:$PWD/spike/roles/companion.md ;;
esac
export REPLAY_OUT=$TMPDIR/words/out/$arm
for rep in $2; do for n in N1 N2 N3 N4 N5; do
  echo "=== $(date -u +%H:%M:%S) arm $arm $n r$rep"
  python3 -W ignore char.py sonnet $n $rep --only $(python3 spike/cells.py $n) || echo "FAILED $arm $n r$rep"
done; done
echo "=== arm $arm done"
