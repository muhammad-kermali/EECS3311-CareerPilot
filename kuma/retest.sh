#!/bin/zsh
# Replays the exact inputs of selected official KUMA Cases through the local preflight
# (same Java session per Case, real model, no KUMA credits). Run from the kuma/ folder.
# Usage: ./retest.sh            (uses the Cases listed below)
# Needs LLM_API_KEY, LLM_MODEL and LLM_BASE_URL exported in this terminal.
set -u
CASES=("08:run_fa461ecaf0294375b1db72102447d378")
mkdir -p results/retest
for entry in "${CASES[@]}"; do
  num="${entry%%:*}"; run="${entry#*:}"
  echo "===== Retest of Case $num ($run) ====="
  export PREFLIGHT_INPUTS="$(python3 -c 'import json,sys; print(json.dumps([s["prompt"] for s in json.load(open(sys.argv[1]))["case"]["steps"]]))' "results/${run}-case.json")"
  docker run --rm -e LLM_API_KEY -e LLM_MODEL -e LLM_BASE_URL -e PREFLIGHT_INPUTS \
    --mount "type=bind,source=$PWD/results,target=/results" \
    java-agent-eval:course python preflight.py 2>&1 | tee "results/retest/case${num}-after.txt"
  latest="$(ls -t results/.kuma/runs | head -1)"
  echo "$latest" > "results/retest/case${num}-after.runid"
  echo "Saved local run: $latest"
  sleep 90
done
unset PREFLIGHT_INPUTS
echo "All retests done."
