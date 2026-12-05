#!/bin/zsh
# Replays the exact inputs of selected official KUMA Cases through the local preflight
# (same Java session per Case, real model, no KUMA credits). Run from the kuma/ folder.
# Usage: ./retest.sh            (uses the Cases listed below)
# Needs LLM_API_KEY, LLM_MODEL and LLM_BASE_URL exported in this terminal.
set -u
CASES=("02:run_92c7ce6f9bda48ac889abc199b78aaff" "06:run_4f0f06bda80a4e15ae371454f5226b29" "08:run_fa461ecaf0294375b1db72102447d378" "09:run_7bdf8163ae6547658d4c925f4bc7dbff" "10:run_59e68dd04b1b426ab00d3cb2ed122e7e")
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
