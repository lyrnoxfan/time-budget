#!/usr/bin/env bash
# Run only after emulator-smoke.sh, on the fresh CI AVD. ADB configures test
# permissions and seeds local user consent/rules; these are not production flows.
set -euo pipefail
[[ ${CI:-} == true && ${GITHUB_ACTIONS:-} == true && ${ANDROID_SERIAL:-} =~ ^emulator-[0-9]+$ ]]
[[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
pkg=dev.screentime
fixture=dev.screentime.fixture
service="$pkg/.LimitService"
out=${2:-android-emulator-evidence}
mkdir -p "$out"
exec > >(tee "$out/controls.log") 2>&1
trap 'adb logcat -d -b crash > "$out/controls-crash.log" || true' EXIT
retry() { local name=$1; shift; for _ in {1..24}; do if "$@"; then echo "PASS $name"; return 0; fi; sleep 2; done; echo "FAIL $name"; adb shell dumpsys activity activities | grep -E 'ResumedActivity|topResumed' || true; adb shell dumpsys window windows | grep -Ei 'screentime|accessibility_overlay' || true; return 1; }
show_app() { adb shell am start -W -n "$pkg/.MainActivity" >/dev/null; }
show_fixture() { adb shell am start -W -n "$fixture/.FixtureActivity" >/dev/null; }
missing_usage() { adb shell uiautomator dump /sdcard/time-budget-controls.xml >/dev/null 2>&1 && adb shell cat /sdcard/time-budget-controls.xml | grep -F '当前没有使用情况访问权限' >/dev/null; }
ready_usage() { adb shell uiautomator dump /sdcard/time-budget-controls.xml >/dev/null 2>&1 && adb shell cat /sdcard/time-budget-controls.xml | grep -F '时光预算' >/dev/null && ! adb shell cat /sdcard/time-budget-controls.xml | grep -F '当前没有使用情况访问权限' >/dev/null; }
bound() { adb shell dumpsys accessibility | grep -Ei 'bound services:|mBoundServices' | grep -F "$pkg" >/dev/null; }
overlay() { adb shell dumpsys window windows | python3 -c 'import re,sys; s=sys.stdin.read(); sys.exit(not any("dev.screentime" in b and "ACCESSIBILITY_OVERLAY" in b and "mHasSurface=true" in b for b in re.split(r"\n\s*Window #\d+ ",s)))'; }
no_overlay() { ! overlay; }
boot_completed() { [[ $(adb shell getprop sys.boot_completed | tr -d '\r') == 1 ]]; }
assert_offline() { [[ $(adb shell settings get global airplane_mode_on | tr -d '\r') == 1 ]] && ! adb shell dumpsys connectivity | grep -E 'Active default network: [0-9]+' >/dev/null; }
adb install "${1:?fixture APK required}"
adb shell cmd appops set "$pkg" GET_USAGE_STATS allow
show_app
retry usage_grant_visible ready_usage
adb shell am force-stop "$pkg"
adb shell run-as "$pkg" mkdir -p shared_prefs
adb shell -T "run-as $pkg sh -c 'cat > shared_prefs/local-controls.xml'" <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><boolean name="enabled" value="true" /><string name="policy">{"rules":[{"id":"ci-scheduled","pkg":"$fixture","period":"DAY","from":0,"until":1439}]} </string></map>
XML
show_app
adb shell settings put secure enabled_accessibility_services "$service"
adb shell settings put secure accessibility_enabled 1
retry accessibility_service_bound bound
show_fixture
retry restricted_app_overlay overlay
adb exec-out screencap -p > "$out/restricted.png"
adb shell am start -W -a android.settings.SETTINGS >/dev/null
retry system_settings_exempt no_overlay
show_fixture
retry restricted_after_return overlay
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
retry airplane_mode_no_default_network assert_offline
adb shell input keyevent HOME
retry launcher_exempt_offline no_overlay
show_fixture
retry restriction_recovers_offline overlay
boot_before=$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')
adb reboot
adb wait-for-device
retry android_boot_completed boot_completed
boot_after=$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')
[[ -n $boot_after && "$boot_before" != "$boot_after" ]]
echo 'PASS actual_emulator_os_reboot'
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
retry accessibility_rebound_after_reboot bound
retry offline_after_reboot assert_offline
show_fixture
retry persisted_restriction_after_offline_reboot overlay
adb shell cmd appops set "$pkg" GET_USAGE_STATS ignore
retry usage_revocation_removes_overlay no_overlay
show_app
retry usage_revocation_visible missing_usage
adb shell cmd appops set "$pkg" GET_USAGE_STATS allow
show_app
retry usage_restoration_visible ready_usage
show_fixture
retry restriction_restored overlay
adb shell settings delete secure enabled_accessibility_services >/dev/null
adb shell settings put secure accessibility_enabled 0
retry accessibility_revocation_removes_overlay no_overlay
