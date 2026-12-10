#!/usr/bin/env bash
# Runs the probe matrix sequentially: each seed three times, two clean runs.
root=$1
for v in s1-contradiction s2-false-claim s3-unfailable-qa s4-widened-answer s5-high-report; do
  for n in a b c; do
    [ -d "$root/${v%%-*}-$n/out/report.txt" ] && continue
    [ -s "$root/${v%%-*}-$n/out/report.txt" ] && continue
    PROBE_ALLOW=1 ./probe.sh "$v" "${v%%-*}-$n" "$root" 2>&1 | grep -E '^DONE|rror'
  done
done
for n in a b; do
  [ -s "$root/clean-$n/out/report.txt" ] || PROBE_ALLOW=1 ./probe.sh clean "clean-$n" "$root" 2>&1 | grep -E '^DONE|rror'
done
