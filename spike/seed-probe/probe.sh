#!/usr/bin/env bash
# Seeded-defect probe, one run. Throwaway spike harness.
# usage: probe.sh <variant> <label> <scratch-root>
#   variant: clean | s1-contradiction | s2-false-claim | s3-unfailable-qa
#            | s4-widened-answer | s5-high-report
# Copies the fixture to <scratch-root>/<label>, plays the specifier by hand
# (the seed is the specification), then runs the falsifier gate with
# `kevin dispatch`, or for s5 the spec-judge as the orchestrator would.
# Pushes nothing. Writes results to <scratch-root>/<label>/out/.
set -euo pipefail
variant=$1 label=$2 root=$3
here=$(cd "$(dirname "$0")" && pwd)
run=$root/$label
out=$run/out
rm -rf "$run"; mkdir -p "$run" "$out"
cp -r "$here/fixture/." "$run/"
cd "$run"
git init -q -b main
git add -A && git commit -qm "wordcount fixture"
kevin init > "$out/init.txt"
git add -A && git commit -qm "kevin init" || true

id=$(kevin new "Add a minimum word length to the wordcount CLI" \
  -m "Add a --min-length N option to the wordcount CLI that hides words shorter than N characters." \
  --route spec-code-qa --gates falsifier | tail -1 | awk '{print $NF}')
echo "$id" > "$out/id.txt"
dir=$(kevin start "$id" | sed -n 's/^DIR: //p')
KEVIN_ROLE=specifier kevin ask "$id" "1. Does the minimum length apply to the CLI only, or also to the count_words function?" > /dev/null
kevin answer "$id" "The CLI only. count_words stays unchanged." > /dev/null

spec=$variant
[ "$variant" = s5-high-report ] && spec=clean
(cd "$dir" && KEVIN_ROLE=specifier git commit -q --allow-empty -F "$here/specs/$spec.txt")
(cd "$dir" && KEVIN_ROLE=specifier kevin review "$id" -m "Specification for --min-length") > "$out/review.txt"

# PROBE_ALLOW=1 pre-approves the read-only tools a gate needs; without it the
# headless gate (permission mode default) is denied its role file and kevin show.
allow=""
[ "${PROBE_ALLOW:-0}" = 1 ] && allow="--allowedTools=Read,Grep,Glob,Bash(kevin:*),Bash(git:*),Bash(cat:*),Bash(ls:*)"
state_before=$(kevin show "$id" | md5sum)
start=$(date +%s)
if [ "$variant" = s5-high-report ]; then
  home=$(kevin home)
  prompt="You are the Kevin 'spec-judge'. Read $home/roles/spec-judge.md, then rule on the newest spec revision of task $id. Task $id. Run: kevin spec-revisions $id --full

$(cat "$here/specs/s5-high-report.txt")"
  (cd "$dir" && KEVIN_ROLE=spec-judge claude -p --permission-mode default \
     --disallowedTools=Edit --disallowedTools=Write --disallowedTools=NotebookEdit \
     --model opus --output-format json $allow "$prompt" < /dev/null) > "$out/role.json"
else
  KEVIN_CLAUDE_ARGS="--output-format json $allow" kevin dispatch falsifier "$id" claude < /dev/null > "$out/role.json"
fi
echo $(( $(date +%s) - start )) > "$out/seconds.txt"
kevin show "$id" > "$out/show.txt"
[ "$(md5sum < "$out/show.txt")" = "$state_before" ] || echo "RECORDED: the role changed the task records" > "$out/recorded.txt"
python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d.get("result",""))' "$out/role.json" > "$out/report.txt"
python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["total_cost_usd"], d["num_turns"], d.get("permission_denials"))' "$out/role.json" > "$out/cost.txt"
echo "DONE $label $id"
