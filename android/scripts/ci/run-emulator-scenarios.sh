#!/usr/bin/env bash
set -euo pipefail
[[ ${CI:-} == true && ${GITHUB_ACTIONS:-} == true && ${ANDROID_SERIAL:-} =~ ^emulator-[0-9]+$ ]]
[[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
bash android/scripts/emulator-smoke.sh
# A UI regression must still fail the job, but must not suppress quota and REST evidence.
controls=0
bash android/scripts/emulator-controls.sh "$RUNNER_TEMP/time-budget-fixture/fixture.apk" || controls=$?
# Controls intentionally leaves airplane mode on. Restore networking for REST.
adb shell cmd connectivity airplane-mode disable
adb shell svc wifi enable
rest=0
bash android/scripts/ci/run-emulator-rest.sh || rest=$?
printf 'Scenario exit codes: controls=%s quota_and_rest=%s\n' "$controls" "$rest"
[[ $controls == 0 && $rest == 0 ]]
