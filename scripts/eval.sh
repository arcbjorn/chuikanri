#!/usr/bin/env bash
# Runs the synthetic model evaluation in parallel shards and adds up the results.
# Usage: scripts/eval.sh MODEL [gpu|cpu] [schema|free] [holdout]
# Parallel shards share the GPU, so use a single "eval" process when you want latency numbers.
set -euo pipefail
cd "$(dirname "$0")/.."
model=$1; shift
shards=${SHARDS:-4}
# Always measure the current source, never an older build.
(source scripts/env.sh && ./gradlew -q :eval:installDist)
# The desktop build of LiteRT-LM needs Java 25 or newer at run time.
export JAVA_HOME="${EVAL_JAVA_HOME:-$(/usr/libexec/java_home -v 25+ 2>/dev/null || echo "${JAVA_HOME:-}")}"
out=eval-output; mkdir -p "$out"; rm -f "$out"/shard-*.txt
for i in $(seq 1 "$shards"); do
    eval/build/install/eval/bin/eval "$model" "$@" "$i/$shards" > "$out/shard-$i.txt" 2>&1 &
done
wait
grep -hE -A1 '^(MISS|ok  )|engine|Exception' "$out"/shard-*.txt | grep -vE '^--' | cut -c1-600 || true
awk '/^RESULT/ { while (match($0, /[a-z0-9_]+(\[tp)?=[0-9]+/)) { k=substr($0,RSTART,RLENGTH); $0=substr($0,RSTART+RLENGTH); split(k,a,"="); if (a[1] ~ /\[tp$/) { p=a[1]; sub(/\[tp/,"",p); a[1]=p".tp"; cur=p } else if (a[1]=="fp"||a[1]=="fn") a[1]=cur"."a[1]; if (a[1]!="p50"&&a[1]!="p95"&&a[1]!="n"&&a[1]!="latency_ms") s[a[1]]+=a[2] } } END { for (k in s) print "TOTAL", k, s[k] }' "$out"/shard-*.txt | sort
