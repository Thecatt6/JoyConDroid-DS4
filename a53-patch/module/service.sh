#!/system/bin/sh
# Late-start service. NO partitions or permanent Bluetooth settings modified.
MODDIR=${0%/*}
APEX=/apex/com.android.bt/lib64
OVERLAY=/dev/btlib64
DEST=$OVERLAY/libbluetooth_jni_orig.so
LOCK=/dev/.jcd-ds4-service.lock
ORIG=ca61f2dc3d3071a34ed2375cf19a1ba53a48dc67594c090f6dec05e354766100
PATCH=80b2fdb68cb8729780780cb39db11588013609fa9144ed66da45d3cc851dd491
FINGERPRINT='samsung/a53xnaeea/a53x:16/BP2A.250605.031.A3/A536BXXSPGZK2:user/release-keys'
PENDING="$MODDIR/pending"
BACKUP=/dev/btlib64/.jcd-ds4-boot-backup.so
STAGE=/dev/btlib64/.jcd-ds4-boot-stage.so
MARKER=/dev/btlib64/.jcd-v3-active.sha256
LOG="$MODDIR/last-boot.log"
umask 077
exec >"$LOG" 2>&1
hash() { sha256sum "$1" 2>/dev/null | awk '{print $1}'; }
mountcount() { [ -r "$1" ] && awk -v t="$APEX" '$5==t {n++} END {print n+0}' "$1"; }
overlay_ok() {
  [ "$(mountcount /proc/self/mountinfo)" = 1 ] &&
  [ "$(mountcount /proc/1/mountinfo)" = 1 ] &&
  id=$(stat -c '%d:%i' "$OVERLAY") && [ -n "$id" ] &&
  [ "$(stat -c '%d:%i' "$APEX")" = "$id" ] &&
  [ "$(stat -c '%d:%i' "/proc/1/root$APEX")" = "$id" ] &&
  shim=$(hash /data/adb/modules/JoyConDroidCompanion/libbluetooth_jni_shim.so) &&
  [ -n "$shim" ] && [ "$(hash "$APEX/libbluetooth_jni.so")" = "$shim" ] &&
  [ "$(hash "/proc/1/root$APEX/libbluetooth_jni.so")" = "$shim" ] &&
  [ "$(hash "$APEX/libbluetooth_jni_orig.so")" = "$(hash "$DEST")" ] &&
  [ "$(hash "/proc/1/root$APEX/libbluetooth_jni_orig.so")" = "$(hash "$DEST")" ]
}
waitstate() { timeout 35 cmd bluetooth_manager "wait-for-state:$1"; }
say() { echo "$*"; log -t JCD-DS4-BOOT "$*"; }
die() { say "$*"; exit 1; }
[ "$(getprop ro.build.fingerprint)" = "$FINGERPRINT" ] || die "Firmware mismatch; skipped"
[ "$(hash "$MODDIR/payload.so")" = "$PATCH" ] || die "Payload mismatch; skipped"
[ ! -e "$PENDING" ] || die "Previous incomplete attempt; skipped. Disable module and reboot."
[ -d /data/adb/modules/JoyConDroidCompanion ] || die "Companion not installed"
[ ! -e /data/adb/modules/JoyConDroidCompanion/disable ] || die "Companion disabled"
grep -qx 'version=1.2.1' /data/adb/modules/JoyConDroidCompanion/module.prop || die "Companion version mismatch"
mkdir "$LOCK" || die "Another DS4 setup is running or interrupted; full reboot required"
trap 'rmdir "$LOCK" 2>/dev/null || true' EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
i=0
while [ "$(getprop sys.boot_completed)" != 1 ] || [ ! -f "$DEST" ]; do
  i=$((i+1)); [ "$i" -lt 120 ] || die "Companion overlay not ready"; sleep 2
done
# Companion's late stages must settle; refuse unknown namespace/hash.
sleep 8
overlay_ok || die "Companion mount or shim invalid; full reboot required"
current=$(hash "$DEST")
case "$current" in
  "$PATCH")
    # Soft reboot: Companion preserved our verified payload. Do not toggle
    # Bluetooth or alter data. Confirm the namespace of any running process.
    pid=$(pidof com.android.bluetooth | awk '{print $1}')
    if [ -n "$pid" ]; then
      [ "$(hash "/proc/$pid/root$APEX/libbluetooth_jni_orig.so")" = "$PATCH" ] ||
        die "Already-patched overlay not visible to Bluetooth; full reboot required"
    fi
    say "Existing verified v4 overlay reused; no Bluetooth restart"
    exit 0
    ;;
  "$ORIG") ;;
  *) die "Unrecognized original library hash; skipped";;
esac
pid=$(pidof com.android.bluetooth | awk '{print $1}')
if [ -n "$pid" ]; then
  [ "$(hash "/proc/$pid/root/apex/com.android.bt/lib64/libbluetooth_jni_orig.so")" = "$ORIG" ] || die "Bluetooth namespace mismatch"
fi
radio=$(settings get global bluetooth_on)
scan=$(settings get global ble_scan_always_enabled)
case "$radio" in 0|1) ;; *) die "Unrecognized radio state";; esac
case "$scan" in 0|1|null) ;; *) die "Unrecognized scan setting";; esac
# Recovery marker: if the process is killed mid-operation do not retry on next boot.
# Never touch pairing records, and keep the original file in RAM for rollback.
touch "$PENDING" || die "Cannot set recovery marker"
replaced=0
scan_changed=0
radio_changed=0
rollback() {
  result=$?
  trap - EXIT INT TERM
  if [ "$result" != 0 ]; then
    say "Failure; attempting restore"
    if [ "$replaced" = 1 ]; then
      svc bluetooth disable
      if waitstate STATE_OFF; then
        am force-stop com.android.bluetooth
        mv -f "$BACKUP" "$DEST" && [ "$(hash "$DEST")" = "$ORIG" ] && rm -f "$MARKER" || say "Restore failed; disable module and reboot"
      else
        say "Cannot confirm OFF; not replacing in-use file. Disable module and reboot."
      fi
    fi
    if [ "$radio" = 1 ] && [ "$radio_changed" = 1 ]; then svc bluetooth enable; waitstate STATE_ON || true; fi
  fi
  if [ "$scan_changed" = 1 ]; then
    if [ "$scan" = null ]; then settings delete global ble_scan_always_enabled; else settings put global ble_scan_always_enabled "$scan"; fi
    [ "$(settings get global ble_scan_always_enabled)" = "$scan" ] || result=1
  fi
  rm -f "$STAGE"
  if [ "$result" = 0 ]; then rm -f "$PENDING" "$BACKUP"; say "Applied verified v4 overlay; physical HID test required"; fi
  rmdir "$LOCK" 2>/dev/null || true
  exit "$result"
}
trap rollback EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
cp -p "$DEST" "$BACKUP" && chcon u:object_r:system_lib_file:s0 "$BACKUP" && [ "$(hash "$BACKUP")" = "$ORIG" ] || die "Backup failed"
cp "$MODDIR/payload.so" "$STAGE" && chown 0:0 "$STAGE" && chmod 0644 "$STAGE" && chcon u:object_r:system_lib_file:s0 "$STAGE" && [ "$(hash "$STAGE")" = "$PATCH" ] || die "Stage failed"
if [ "$scan" != 0 ]; then
  scan_changed=1
  settings put global ble_scan_always_enabled 0 || die "Scan setting failed"
  [ "$(settings get global ble_scan_always_enabled)" = 0 ] || die "Scan setting not applied"
fi
radio_changed=1
svc bluetooth disable || die "Disable request failed"
waitstate STATE_OFF || die "Bluetooth failed to reach OFF"
am force-stop com.android.bluetooth || die "Unable to stop Bluetooth"
# Check again after OFF: Companion must still be the original overlay.
overlay_ok && [ "$(hash "$DEST")" = "$ORIG" ] || die "Overlay changed during stop"
mv -f "$STAGE" "$DEST" || die "Overlay replacement failed"
replaced=1
[ "$(hash "$DEST")" = "$PATCH" ] || die "Overlay checksum failed"
printf %s "$PATCH" >"$MARKER" || die "Marker failed"
if [ "$radio" = 1 ]; then
  svc bluetooth enable || die "Enable request failed"
  waitstate STATE_ON || die "Bluetooth did not reach ON"
  i=0
  while :; do
    pid=$(pidof com.android.bluetooth | awk '{print $1}')
    if [ -n "$pid" ] && [ "$(hash "/proc/$pid/root/apex/com.android.bt/lib64/libbluetooth_jni_orig.so")" = "$PATCH" ]; then break; fi
    i=$((i+1)); [ "$i" -lt 30 ] || die "Loaded namespace not verified"; sleep 1
  done
fi
exit 0
