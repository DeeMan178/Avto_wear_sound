#!/usr/bin/env bash
set -euo pipefail

PACKAGE="com.custom.autosoundwatch"
PREFS_FILE="auto_sound_watch_settings.xml"

usage() {
  cat >&2 <<'EOF'
Usage:
  scripts/migrate-ci-debug-builds.sh PHONE_SERIAL WATCH_SERIAL MOBILE_APK WATCH_APK

Use this one time when moving from an older CI Debug APK signed with a temporary
certificate to the stable CI signing key. It copies SharedPreferences from both
devices, uninstalls the old apps (Android requires this because the signing
certificates differ), installs the matching new APK pair, restores user settings,
and leaves monitoring stopped so it can be restarted cleanly from each app.

Requirements: adb, Python 3, both devices connected with USB debugging enabled,
and the apps still installed on both devices.
EOF
  exit 2
}

[[ $# -eq 4 ]] || usage
phone_serial="$1"
watch_serial="$2"
mobile_apk="$3"
watch_apk="$4"
[[ "$phone_serial" != "$watch_serial" ]] || { echo "Phone and watch serials must be different." >&2; exit 1; }
[[ -f "$mobile_apk" ]] || { echo "Phone APK not found: $mobile_apk" >&2; exit 1; }
[[ -f "$watch_apk" ]] || { echo "Watch APK not found: $watch_apk" >&2; exit 1; }
command -v adb >/dev/null || { echo "adb is required (install Android platform-tools)." >&2; exit 1; }
command -v python3 >/dev/null || { echo "Python 3 is required." >&2; exit 1; }

work_dir="$(mktemp -d "${TMPDIR:-/tmp}/asw-migration-XXXXXX")"
migration_complete=0
cleanup() {
  status=$?
  if [[ $status -eq 0 && $migration_complete -eq 1 ]]; then
    rm -rf "$work_dir"
  else
    echo "Migration did not finish. Preference backups were kept at: $work_dir" >&2
  fi
}
trap cleanup EXIT
phone_prefs="$work_dir/phone-$PREFS_FILE"
watch_prefs="$work_dir/watch-$PREFS_FILE"

backup_preferences() {
  local serial="$1"
  local output="$2"
  if ! adb -s "$serial" shell run-as "$PACKAGE" sh -c 'test -d shared_prefs'; then
    echo "Cannot access app data on device '$serial'. Confirm this is a debuggable CI APK and the app is installed." >&2
    exit 1
  fi
  if adb -s "$serial" shell run-as "$PACKAGE" sh -c "test -f 'shared_prefs/$PREFS_FILE'"; then
    adb -s "$serial" shell run-as "$PACKAGE" cat "shared_prefs/$PREFS_FILE" > "$output"
  else
    printf '<map />\n' > "$output"
  fi
  python3 - "$output" <<'PY'
import sys
import xml.etree.ElementTree as ET
ET.parse(sys.argv[1])
PY
}

sanitize_runtime_state() {
  python3 - "$1" <<'PY'
import sys
import xml.etree.ElementTree as ET

path = sys.argv[1]
tree = ET.parse(path)
root = tree.getroot()
for item in list(root):
    name = item.get("name")
    if name in {"monitoring_enabled", "watch_connected", "watch_monitor_running", "offbody_sensor_available"}:
        item.set("value", "false")
    elif name == "watch_error":
        root.remove(item)
tree.write(path, encoding="utf-8", xml_declaration=True)
PY
}

restore_preferences() {
  local serial="$1"
  local input="$2"
  adb -s "$serial" shell run-as "$PACKAGE" sh -c \
    "mkdir -p shared_prefs && cat > 'shared_prefs/$PREFS_FILE'" < "$input"
}

backup_preferences "$phone_serial" "$phone_prefs"
backup_preferences "$watch_serial" "$watch_prefs"
sanitize_runtime_state "$phone_prefs"
sanitize_runtime_state "$watch_prefs"

echo "Backing up succeeded. Removing the old packages once because their CI signing certificate cannot be reused..."
adb -s "$phone_serial" uninstall "$PACKAGE"
adb -s "$watch_serial" uninstall "$PACKAGE"

adb -s "$phone_serial" install "$mobile_apk"
adb -s "$watch_serial" install "$watch_apk"
if adb -s "$phone_serial" shell pm grant "$PACKAGE" android.permission.READ_LOGS; then
  echo "Granted READ_LOGS for optional Samsung CMC monitoring."
else
  echo "Could not grant READ_LOGS automatically; run the command from the app's permission prompt if you select Samsung CMC." >&2
fi
adb -s "$phone_serial" shell am force-stop "$PACKAGE"
adb -s "$watch_serial" shell am force-stop "$PACKAGE"
restore_preferences "$phone_serial" "$phone_prefs"
restore_preferences "$watch_serial" "$watch_prefs"

migration_complete=1
echo "Migration complete. Profile settings were restored; monitoring is stopped. Open both apps and start monitoring on the watch, then on the phone."
