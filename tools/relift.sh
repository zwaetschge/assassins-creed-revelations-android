#!/bin/sh
# Re-lift all shards in parallel (only changed files are rewritten).
# usage: tools/relift.sh [shards]   (default 8, uses work/ACRSP.exe)
cd "$(dirname "$0")/.."
PY=${PY:-python3}
SHARDS=${1:-8}
EXE=${EXE:-work/ACRSP.exe}
i=0
while [ "$i" -lt "$SHARDS" ]; do
  PCRECOMP=$PWD/third_party/pcrecomp $PY -u tools/run_lift.py lift "$EXE" work/catalog.json gen --shard $i/$SHARDS > work/lift_s$i.log 2>&1 &
  i=$((i+1))
done
wait
$PY -c "
import json,glob
c=sum(json.load(open(p)).get('files_changed',0) for p in glob.glob('gen/lift_stats_s*.json')); print('files changed:', c)"
