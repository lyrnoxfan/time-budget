#!/usr/bin/env bash
# Run after emulator-controls.sh on its disposable CI AVD only.
# Seed consent and a quota, never counters or screen/usage events.
set -euo pipefail
[[ ${CI:-} == true && ${GITHUB_ACTIONS:-} == true && ${ANDROID_SERIAL:-} =~ ^emulator-[0-9]+$ ]]
[[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') == 1 ]]
pkg=dev.screentime
fixture=dev.screentime.quotafixture
out=android-emulator-evidence/quota
mkdir -p "$out"
trap 'adb logcat -d -b crash > "$out/crashes.log" || true' EXIT
keyguard_mode=${2:-disabled}
case "$keyguard_mode" in
  disabled)
    # Fresh boot avoids a known unlock carried forward from an earlier test.
    adb shell locksettings set-disabled true | tee "$out/keyguard-setup.log"
    adb reboot
    timeout 180s adb wait-for-device
    for _ in {1..45}; do
      boot=$(adb shell getprop sys.boot_completed | tr -d '\r')
      [[ $boot == 1 ]] && break
      sleep 2
    done
    [[ $boot == 1 ]]
    adb shell dumpsys usagestats > "$out/before-keyguard.txt"
    ;;
  swipe) ;;
  *) exit 2 ;;
esac
check_overlay() {
  adb shell dumpsys window windows | python3 -c 'import re,sys; s=sys.stdin.read(); w=re.split(r"\n\s*Window #\d+ ",s); assert len(w)>1; found=any("dev.screentime" in b and re.search(r"(?:ACCESSIBILITY_OVERLAY|\bty=2032\b)", b) and "mHasSurface=true" in b for b in w[1:]); sys.exit(found != (sys.argv[1]=="present"))' "$1"
}
read_db() {
  local dest="$out/$1"
  mkdir -p "$dest"
  adb exec-out run-as "$pkg" cat databases/time.db > "$dest/time.db"
  # API 29 run-as cannot exec a standalone `test` binary. Use Android sh's
  # builtin and preserve the WAL containing the newly created Room schema.
  if adb shell "run-as $pkg sh -c '[ -f databases/time.db-wal ]'"; then
    adb exec-out run-as "$pkg" cat databases/time.db-wal > "$dest/time.db-wal"
  fi
}
adb install "${1:?quota fixture APK required}"
adb shell pm clear "$pkg" | grep -Fx Success
adb shell am start -W -n "$pkg/.MainActivity" >/dev/null
adb shell cmd appops set --user 0 "$pkg" GET_USAGE_STATS allow
adb shell am force-stop "$pkg"
adb shell run-as "$pkg" mkdir -p shared_prefs
adb shell -T "run-as $pkg sh -c 'cat > shared_prefs/local-controls.xml'" <<XML
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><boolean name="enabled" value="true" /><string name="policy">{"rules":[{"id":"ci-usage-day","pkg":"$fixture","period":"DAY","limitMinutes":1}]}</string></map>
XML
adb shell am start -W -n "$pkg/.MainActivity" >/dev/null
adb shell settings put secure enabled_accessibility_services "$pkg/.LimitService"
adb shell settings put secure accessibility_enabled 1
for _ in {1..20}; do
  dump=$(adb shell dumpsys accessibility)
  grep -m1 -E '^[[:space:]]*Bound services:\{' <<< "$dump" | grep -qF 'Service[label=时光预算限制服务,' && break
  sleep 1
done
grep -m1 -E '^[[:space:]]*Bound services:\{' <<< "$dump" | grep -qF 'Service[label=时光预算限制服务,'
# The CI image may ship with its swipe lock screen disabled. Opt this disposable
# emulator into normal keyguard transitions; do not inject UsageEvents or seed Room.
if [[ $keyguard_mode == swipe ]]; then
  adb shell locksettings set-disabled false | tee "$out/keyguard-setup.log"
  adb shell settings --user 0 put secure lock_screen_lock_after_timeout 0
  adb shell dumpsys usagestats > "$out/before-keyguard.txt"
  adb shell input keyevent KEYCODE_SLEEP
  sleep 3
  adb shell input keyevent KEYCODE_WAKEUP
  sleep 2
  adb shell wm dismiss-keyguard
  hidden_before=$(grep -c 'type=KEYGUARD_HIDDEN ' "$out/before-keyguard.txt" || true)
  for _ in {1..10}; do
    adb shell dumpsys usagestats > "$out/after-keyguard.txt"
    hidden_after=$(grep -c 'type=KEYGUARD_HIDDEN ' "$out/after-keyguard.txt" || true)
    (( hidden_after > hidden_before )) && break
    sleep 1
  done
  for signal in KEYGUARD_SHOWN KEYGUARD_HIDDEN; do
    before=$(grep -c "type=$signal " "$out/before-keyguard.txt" || true)
    after=$(grep -c "type=$signal " "$out/after-keyguard.txt" || true)
    if (( after <= before )); then
      echo "Fixture precondition failed: no new $signal event (before=$before, after=$after)"
      adb shell dumpsys window policy | grep -Ei 'keyguard|showing|occluded' | tail -35 || true
      exit 1
    fi
    echo "PASS fresh $signal event (before=$before, after=$after)"
  done
else
  adb shell input keyevent KEYCODE_WAKEUP
  # MainActivity earlier sampled the unlocked state; leave time for the
  # normal lag watermark before the fixture's foreground entry.
  sleep 5
fi
adb shell am start -W -n "$fixture/.FixtureActivity" | tee "$out/fixture-start.txt"
grep -q '^Status: ok' "$out/fixture-start.txt"
sleep 40
check_overlay absent
echo 'PASS no overlay below one minute of real foreground activity'
for _ in {1..34}; do
  if check_overlay present; then blocked=true; break; fi
  sleep 3
done
if [[ ${blocked:-false} != true ]]; then
  adb shell dumpsys window windows
  adb logcat -d -b crash
  adb shell dumpsys usagestats | grep -E 'SCREEN_INTERACTIVE|KEYGUARD_HIDDEN|dev.screentime.quotafixture' | tail -35 || true
fi
if [[ $keyguard_mode == disabled ]]; then
  adb shell dumpsys usagestats > "$out/after-keyguard.txt"
  for signal in KEYGUARD_SHOWN KEYGUARD_HIDDEN; do
    before=$(grep -c "type=$signal " "$out/before-keyguard.txt" || true)
    after=$(grep -c "type=$signal " "$out/after-keyguard.txt" || true)
    [[ $after == "$before" ]] || { echo "Unexpected $signal event in disabled-keyguard scenario"; exit 1; }
  done
  echo 'PASS no keyguard events occurred during the fresh-boot quota scenario'
fi
# Freeze DB/WAL for a consistent read-only snapshot.
adb shell am force-stop "$pkg"
read_db before
python3 - "$out" <<'PY'
import sqlite3, sys
from pathlib import Path
p = Path(sys.argv[1]) / 'before' / 'time.db'
with sqlite3.connect(p) as db:
    print('Room slice and entries:', db.execute("SELECT coalesce(sum(ms),0),coalesce(sum(entries),0) FROM Slice WHERE pkg='dev.screentime.quotafixture'").fetchone())
    print('Room cursor:', db.execute('SELECT at,boot,screen,unlocked FROM Cursor').fetchone())
PY
[[ ${blocked:-false} == true ]]
echo 'PASS actual UsageEvents drove the one-minute foreground cap'
adb shell am start -W -n "$pkg/.MainActivity" >/dev/null
sleep 7
adb shell am force-stop "$pkg"
read_db reopened
python3 - "$out" <<'PY'
import sqlite3, sys
from pathlib import Path
base = Path(sys.argv[1])
def rows(tag):
    with sqlite3.connect(base / tag / 'time.db') as db:
        return {(day, h): (ms, n) for day,h,ms,n in db.execute("SELECT day,hour,ms,entries FROM Slice WHERE pkg='dev.screentime.quotafixture'")}
a,b=rows('before'),rows('reopened')
ms=sum(t[0] for t in a.values())
assert 60_000 <= ms <= 130_000, (ms, a)
assert sum(v[1] for v in a.values()) >= 1, a
assert all(k in b and b[k][0] >= v[0] and b[k][1] >= v[1] for k,v in a.items()), (a,b)
print(f'PASS Room history survives process stop/reopen: {ms} ms before, {sum(v[0] for v in b.values())} ms after')
PY
