"""Host-only regressions for CI evidence helpers, not Android device acceptance."""
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
CONTROLS = ROOT / 'scripts/emulator-controls.sh'
QUOTA = ROOT / 'scripts/emulator-usage-quota.sh'


def function(path, name):
    match = re.search(r'^' + name + r'\(\) \{\n.*?^\}', path.read_text(), re.M | re.S)
    if not match:
        raise AssertionError(f'Function {name} not found in {path}')
    return match.group()


class RuntimeHelpers(unittest.TestCase):
    def test_accessibility_setup_matches_working_probe_and_logs_state(self):
        source = CONTROLS.read_text()
        self.assertIn('settings put secure enabled_accessibility_services "$service"', source)
        self.assertIn('settings put secure accessibility_enabled 1', source)
        setup = source.split('retry accessibility_service_bound', 1)[0]
        self.assertNotIn('settings put secure accessibility_enabled 0', setup)
        self.assertNotIn('settings delete secure enabled_accessibility_services', setup)
        self.assertIn('settings get secure enabled_accessibility_services', source)
        self.assertIn('settings get secure accessibility_enabled', source)

    def test_overlay_formats_and_invalid_evidence(self):
        helper = function(CONTROLS, 'window_state')
        cases = [
            ('ty=2032', 'dev.screentime', 'true', 'present', True),
            ('ty=ACCESSIBILITY_OVERLAY', 'dev.screentime', 'true', 'present', True),
            ('ty=2032', 'com.other.app', 'true', 'present', False),
            ('ty=2032', 'dev.screentime', 'false', 'present', False),
            ('ty=1', 'dev.screentime', 'true', 'absent', True),
        ]
        for typ, package, surface, expected, passes in cases:
            with self.subTest(typ=typ, package=package, surface=surface):
                dump = f'WINDOW MANAGER WINDOWS\n  Window #0 Window{{token {package}}}:\n    {typ}\n    mHasSurface={surface}\n'
                env = dict(os.environ, WINDOW_DUMP=dump)
                script = 'adb() { printf "%s" "$WINDOW_DUMP"; }\n' + helper + f'\nwindow_state {expected}'
                result = subprocess.run(['bash', '-c', script], env=env, capture_output=True)
                self.assertEqual(result.returncode == 0, passes, result.stderr)
        # An empty or failed dumpsys must never count as absence of restriction.
        result = subprocess.run(['bash', '-c', 'adb() { :; }\n' + helper + '\nwindow_state absent'])
        self.assertNotEqual(result.returncode, 0)

    def test_room_snapshot_includes_schema_in_wal(self):
        with tempfile.TemporaryDirectory() as temporary:
            base = Path(temporary)
            database = base / 'live/time.db'
            database.parent.mkdir()
            db = sqlite3.connect(database)
            try:
                db.execute('PRAGMA journal_mode=WAL')
                db.execute('PRAGMA wal_autocheckpoint=0')
                db.execute('CREATE TABLE Slice (ms INTEGER)')
                db.execute('INSERT INTO Slice VALUES (71378)')
                db.commit()
                self.assertTrue(database.with_name('time.db-wal').exists())
                # Execute the real helper. This stub models only the adb transport;
                # shell tokenization, SQLite DB and WAL are real host operations.
                stub = '''adb() {
  if [[ "$1" == exec-out && "$2" == run-as && "$4" == cat ]]; then
    cat "$LIVE/${5##*/}"
  elif [[ "$1" == shell && "$2" == *"sh -c '[ -f databases/time.db-wal ]'" ]]; then
    [[ -f "$LIVE/time.db-wal" ]]
  else
    echo "Unexpected adb invocation: $*" >&2; return 1
  fi
}
'''
                environment = dict(os.environ, LIVE=str(database.parent), OUTPUT=str(base / 'snapshot'))
                script = 'set -euo pipefail\npkg=dev.screentime\nout="$OUTPUT"\n' + stub + function(QUOTA, 'read_db') + '\nread_db before\n'
                subprocess.run(['bash', '-c', script], env=environment, check=True)
                snapshot = base / 'snapshot/before/time.db'
                with sqlite3.connect(snapshot) as copied:
                    self.assertEqual(copied.execute('SELECT ms FROM Slice').fetchone(), (71378,))
            finally:
                db.close()


if __name__ == '__main__':
    unittest.main(verbosity=2)
