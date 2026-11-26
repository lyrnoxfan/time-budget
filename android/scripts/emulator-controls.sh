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
trap 'rc=$?; adb logcat -d -b crash > "$out/controls-crash.log" || true; if (( rc != 0 )); then cat "$out/controls-crash.log"; adb shell dumpsys accessibility; fi' EXIT
retry() {
  local name=$1; shift
  for _ in {1..24}; do if "$@"; then echo "PASS $name"; return 0; fi; sleep 2; done
  echo "FAIL $name"
  adb shell cmd appops get --user 0 "$pkg" GET_USAGE_STATS || true
  adb shell dumpsys activity activities | grep -E 'ResumedActivity|topResumed' || true
  adb shell dumpsys window windows | grep -Ei 'screentime|accessibility_overlay' || true
  adb shell dumpsys accessibility | grep -Ei 'bound services:|enabled services:|binding services:|crashed services:|mBoundServices' || true
  echo "enabled_accessibility_services=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')"
  echo "accessibility_enabled=$(adb shell settings get secure accessibility_enabled | tr -d '\r')"
  adb logcat -d -b system -s AccessibilityManagerService:V AccessibilityServiceConnection:V | tail -80 || true
  adb shell dumpsys connectivity | grep -F 'Active default network:' || true
  if adb shell uiautomator dump /sdcard/time-budget-failure.xml >/dev/null 2>&1; then
    adb pull /sdcard/time-budget-failure.xml "$out/$name.xml" >/dev/null || true
    python3 -c 'import sys, xml.etree.ElementTree as E; nodes=list(E.parse(sys.argv[1]).iter("node")); print("UI packages:", sorted({n.get("package", "") for n in nodes})); print("App UI texts:", [n.get("text") for n in nodes if n.get("package") == "dev.screentime" and n.get("text")][:30])' "$out/$name.xml" || true
  fi
  return 1
}
show_app() { adb shell am start -W -n "$pkg/.MainActivity" >/dev/null; }
show_settings() { adb shell am start -W -a android.settings.SETTINGS >/dev/null; }
usage_mode() { adb shell cmd appops get --user 0 "$pkg" GET_USAGE_STATS | tr -d '\r' | grep -E "^[[:space:]]*GET_USAGE_STATS: $1([;[:space:]]|$)" >/dev/null; }
show_fixture() { adb shell am start -W -n "$fixture/.FixtureActivity" >/dev/null; }
app_focused() { adb shell dumpsys window | grep -E 'mCurrentFocus=.*dev[.]screentime/dev[.]screentime[.]MainActivity' >/dev/null; }
missing_usage() {
  local xml
  xml=$(adb shell uiautomator dump /sdcard/time-budget-controls.xml 2>/dev/null && adb shell cat /sdcard/time-budget-controls.xml) || return 1
  [[ "$xml" == *时光预算* && "$xml" == *当前没有使用情况访问权限* ]]
}
ready_usage() {
  local xml
  xml=$(adb shell uiautomator dump /sdcard/time-budget-controls.xml 2>/dev/null && adb shell cat /sdcard/time-budget-controls.xml) || return 1
  # The redesigned dashboard places statistics below device controls. Check
  # the permission-dependent header, not an offscreen lazy-list item.
  [[ "$xml" == *时光预算* && "$xml" == *刷新用量* && "$xml" != *当前没有使用情况访问权限* ]]
}
accessibility_state() {
  local dump services enabled target_enabled=false
  dump=$(adb shell dumpsys accessibility) || return 1
  # Android 15's Bound services section has the display label, not a component.
  # Read the enabled component separately, accepting either flattening form.
  services=$(grep -m1 -E '^[[:space:]]*Bound services:\{' <<< "$dump") || return 1
  enabled=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r') || return 1
  case ":$enabled:" in
    *":$service:"*|*":$pkg/$pkg.LimitService:"*) target_enabled=true ;;
  esac
  if [[ $1 == bound ]]; then
    [[ $target_enabled == true && "$services" == *'Service[label=时光预算限制服务,'* ]]
  else
    [[ $target_enabled == false && "$services" != *'Service[label=时光预算限制服务,'* ]]
  fi
}
bound() { accessibility_state bound; }
window_state() {
  local dump
  dump=$(adb shell dumpsys window windows) || return 1
  python3 -c 'import re,sys; s=sys.stdin.read(); expected=sys.argv[1]=="present"; valid="WINDOW MANAGER WINDOWS" in s and bool(re.search(r"\n\s*Window #\d+ ",s)); present=any("dev.screentime" in b and re.search(r"(?:ACCESSIBILITY_OVERLAY|\bty=2032\b)", b) and "mHasSurface=true" in b for b in re.split(r"\n\s*Window #\d+ ",s)[1:]); sys.exit(not (valid and present==expected))' "$1" <<< "$dump"
}
foreground() { adb shell dumpsys activity activities | grep -E 'ResumedActivity|topResumed' | grep -F "$1/" >/dev/null; }
overlay() { foreground "$fixture" && window_state present; }
no_overlay() { window_state absent; }
exempt_foreground() { foreground "$1" && no_overlay; }
accessibility_revoked() { accessibility_state unbound && exempt_foreground "$fixture"; }
boot_completed() { [[ $(adb shell getprop sys.boot_completed | tr -d '\r') == 1 ]]; }
assert_offline() {
  [[ $(adb shell settings get global airplane_mode_on | tr -d '\r') == 1 ]] &&
    adb shell dumpsys connectivity | tr -d '\r' | grep -E '^[[:space:]]*Active default network: none[[:space:]]*$' >/dev/null
}

adb install "${1:?fixture APK required}"
# Smoke ends with MainActivity already resumed. Move away first so returning
# after the AppOps change exercises the same refresh as returning from Settings.
show_settings
retry settings_foreground_before_usage_grant foreground com.android.settings
adb shell cmd appops set --user 0 "$pkg" GET_USAGE_STATS allow
retry usage_appop_allowed usage_mode allow
show_app
retry usage_grant_visible ready_usage
adb shell am force-stop "$pkg"
adb shell run-as "$pkg" mkdir -p shared_prefs
adb shell -T "run-as $pkg sh -c 'cat > shared_prefs/local-controls.xml'" <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><boolean name="enabled" value="true" /><string name="policy">{"rules":[{"id":"ci-scheduled","pkg":"$fixture","period":"DAY","from":0,"until":1439},{"id":"ci-midnight","pkg":"$fixture","period":"DAY","from":1439,"until":1}]} </string></map>
XML
show_app
# Keep the setup identical to the REST probe's known-good path. The prior
# off/delete/re-enable sequence may race Android's accessibility settings
# observer; the failed run showed the enabled component list ended up empty.
adb shell settings put secure enabled_accessibility_services "$service"
adb shell settings put secure accessibility_enabled 1
retry accessibility_service_bound bound
show_fixture
retry restricted_app_overlay overlay
adb exec-out screencap -p > "$out/restricted.png"
show_settings
retry system_settings_exempt exempt_foreground com.android.settings
show_fixture
retry restricted_after_return overlay
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
retry airplane_mode_no_default_network assert_offline
home=$(adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tr -d '\r' | tail -1)
[[ "$home" == */* ]]
adb shell input keyevent HOME
retry launcher_exempt_offline exempt_foreground "${home%%/*}"
show_fixture
retry restriction_recovers_offline overlay
boot_before=$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')
adb reboot
timeout 180s adb wait-for-device
retry android_boot_completed boot_completed
boot_after=$(adb shell cat /proc/sys/kernel/random/boot_id | tr -d '\r')
[[ -n $boot_before && -n $boot_after && "$boot_before" != "$boot_after" ]]
echo 'PASS actual_emulator_os_reboot'
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
retry accessibility_rebound_after_reboot bound
retry offline_after_reboot assert_offline
# Ensure a real foreground transition after boot. Android may restore the prior
# activity, so am start on that same resumed fixture need not emit a new event.
adb shell input keyevent HOME
retry launcher_exempt_after_reboot exempt_foreground "${home%%/*}"
show_fixture
retry persisted_restriction_after_offline_reboot overlay
adb shell cmd appops set --user 0 "$pkg" GET_USAGE_STATS ignore
retry usage_appop_revoked usage_mode ignore
retry usage_revocation_removes_overlay exempt_foreground "$fixture"
# AppOps and overlay disappearance do not guarantee the app window has focused.
# Bring the test device to an interactive, unlocked state and assert current focus.
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
show_app
retry app_focused_after_usage_revocation app_focused
retry usage_revocation_visible missing_usage
show_settings
retry settings_foreground_before_usage_restore foreground com.android.settings
adb shell cmd appops set --user 0 "$pkg" GET_USAGE_STATS allow
retry usage_appop_restored usage_mode allow
show_app
retry usage_restoration_visible ready_usage
show_fixture
retry restriction_restored overlay
adb shell settings delete secure enabled_accessibility_services >/dev/null
adb shell settings put secure accessibility_enabled 0
retry accessibility_revocation_removes_overlay accessibility_revoked
