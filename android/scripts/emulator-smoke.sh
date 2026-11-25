#!/usr/bin/env bash
# First-run test on a disposable emulator only. Does not grant Accessibility or usage access.
set -euo pipefail
[[ ${ANDROID_SERIAL:-} =~ ^emulator-[0-9]+$ ]] || { echo 'Select a disposable emulator with ANDROID_SERIAL'; exit 2; }
[[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]] || exit 2
apk=${1:-android/app/build/outputs/apk/debug/app-debug.apk}
out=${2:-android-emulator-evidence}
mkdir -p "$out"
exec > >(tee "$out/run.log") 2>&1
trap 'adb logcat -d -b crash > "$out/crash.log" || true' EXIT
package=dev.screentime
if [[ -n $(adb shell pm path "$package") ]]; then
    echo 'The package is already installed; use a fresh CI emulator rather than erasing data.'; exit 2
fi
adb shell getprop ro.build.version.sdk
adb install "$apk"
check_start() {
    local stage=$1
    adb shell am start -W -n "$package/.MainActivity"
    for _ in {1..12}; do
        if adb shell uiautomator dump /sdcard/time-budget-ci.xml >/dev/null 2>&1; then
            adb pull /sdcard/time-budget-ci.xml "$out/$stage.xml" >/dev/null
            if grep -q '时光预算' "$out/$stage.xml" && grep -q '当前没有使用情况访问权限' "$out/$stage.xml"; then
                adb exec-out screencap -p > "$out/$stage.png"
                echo "$stage: startup and real permission-missing UI passed"
                return
            fi
        fi
        sleep 1
    done
    echo "$stage: timed out waiting for permission guidance"; return 1
}
check_start first_start
adb shell am force-stop "$package"
check_start process_restart
