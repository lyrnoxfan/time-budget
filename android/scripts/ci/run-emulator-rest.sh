#!/usr/bin/env bash
set -euo pipefail
[[ ${CI:-} == true && ${GITHUB_ACTIONS:-} == true && ${ANDROID_SERIAL:-} =~ ^emulator-[0-9]+$ ]]
quota=0
bash android/scripts/emulator-usage-quota.sh "$RUNNER_TEMP/time-budget-quota-fixture/fixture.apk" || quota=$?
lab="$RUNNER_TEMP/time-budget-rest"
(cd backend && exec node test/isolated-emulator-server.mjs "$lab") > "$lab/server.log" 2>&1 &
server=$!
trap 'kill "$server" 2>/dev/null || true; cat "$lab/server.log"' EXIT
python3 android/scripts/ci/emulator-rest.py "$lab"
test "$quota" = 0
