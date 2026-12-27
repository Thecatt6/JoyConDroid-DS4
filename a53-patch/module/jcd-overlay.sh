#!/system/bin/sh
# Keeps the verified v4 library in Companion's RAM overlay without a full reboot.
# No partition, boot image or pairing record is modified.
#   early   before zygote (KernelSU post-mount): no Bluetooth process exists yet
#   boot    after boot: verify, restart Bluetooth only if it needs the patch
#   repair  same on request (KernelSU Action button, JoyConDroid app)
#   status  read-only report
SELF=$0
MODE=${1:-status}
MODDIR=$(cd "${0%/*}" && pwd)
INIT=1
APEX=/apex/com.android.bt/lib64
OVERLAY=/dev/btlib64
RAM=/dev/.jcd-ds4
COMPANION=/data/adb/modules/JoyConDroidCompanion
ORIG=ca61f2dc3d3071a34ed2375cf19a1ba53a48dc67594c090f6dec05e354766100
PATCH=80b2fdb68cb8729780780cb39db11588013609fa9144ed66da45d3cc851dd491
FINGERPRINT='samsung/a53xnaeea/a53x:16/BP2A.250605.031.A3/A536BXXSPGZK2:user/release-keys'
MAX_TRIES=3
LIB=$OVERLAY/libbluetooth_jni.so
DEST=$OVERLAY/libbluetooth_jni_orig.so
STOCK=$RAM-stock.so
LOCK=$RAM-lock
PENDING=$MODDIR/pending
LOG=$MODDIR/last-boot.log
locked=0 stale=0 restarting=0 replaced=0 radio= scan=

# Bluetooth is forked from zygote, which copies init's mounts. An app's root
# shell has its own mount namespace, where a repair would be invisible.
if [ "$(readlink "/proc/$INIT/ns/mnt")" != "$(readlink /proc/self/ns/mnt)" ]; then
  [ -z "$JCD_IN_INIT" ] || { echo "Cannot enter init mount namespace"; exit 1; }
  export JCD_IN_INIT=1
  exec nsenter -t "$INIT" -m -- sh "$MODDIR/${SELF##*/}" "$MODE"
fi

say() {
  echo "$*"
  [ "$MODE" = status ] || echo "$(date '+%m-%d %H:%M:%S') $MODE[$$] $*" >>"$LOG"
  log -t JCD-DS4-BOOT "$MODE: $*"
}
die() { say "$*"; exit 1; }
# Not "hash": that is a predefined alias in Android's mksh.
sha() { sha256sum "$1" 2>/dev/null | awk '{print $1}'; }
identity() { stat -c '%d:%i' "$1" 2>/dev/null; }
mounts() { awk -v t="$APEX" '$5==t {n++} END {print n+0}' "/proc/$1/mountinfo" 2>/dev/null; }
zygotes() { pidof zygote64 zygote; }
bluetooth() { pidof com.android.bluetooth | awk '{print $1}'; }
waitstate() { timeout 35 cmd bluetooth_manager "wait-for-state:$1" >&2; }

# Stacked binds of the same directory are harmless; what a process sees matters.
sees_overlay() {
  id=$(identity "$OVERLAY")
  [ -n "$id" ] && [ "$(identity "/proc/$1/root$APEX")" = "$id" ]
}
healthy() {
  [ "$(sha "$LIB")" = "$SHIM_HASH" ] && [ "$(sha "$DEST")" = "$PATCH" ] || return 1
  for p in $INIT $(zygotes); do
    # A zygote child that exits or is renamed meanwhile is not a failure.
    sees_overlay "$p" || [ ! -d "/proc/$p" ] || return 1
  done
}
# The path can look right while the process still maps the file it replaced.
loaded() {
  p=$(bluetooth)
  [ -n "$p" ] && awk -v inode="$(stat -c %i "$DEST")" '
    $6 ~ /\/libbluetooth_jni_orig\.so$/ { if ($5==inode && $7=="") ok=1; else old=1 }
    END { exit !(ok && !old) }' "/proc/$p/maps"
}
wait_loaded() {
  i=0
  until loaded; do i=$((i+1)); [ "$i" -lt "$1" ] || return 1; sleep 1; done
}

started() { sed 's/.*) //' "/proc/$1/stat" 2>/dev/null | awk '{print $20}'; }
lock() {
  i=0
  until mkdir "$LOCK" 2>/dev/null; do
    i=$((i+1)); [ "$i" -le "$1" ] || return 1
    owner=$(cat "$LOCK/owner" 2>/dev/null)
    if [ -n "$owner" ]; then
      [ "$(started "${owner%% *}")" = "${owner#* }" ] || stale=1
    elif [ "$i" -gt 5 ]; then stale=1; fi
    if [ "$stale" = 1 ]; then
      # The owner was killed. Only discard the lock that was just examined.
      stale=0
      if mv "$LOCK" "$LOCK.$$" 2>/dev/null; then
        [ "$(cat "$LOCK.$$/owner" 2>/dev/null)" = "$owner" ] || mv "$LOCK.$$" "$LOCK"
        rm -rf "$LOCK.$$"
      fi
    else sleep 1; fi
  done
  locked=1
  echo "$$ $(started $$)" >"$LOCK/owner"
}

# Atomic replacement: a running process keeps the file it already mapped.
put() {
  t=${2%/*}/.jcd-ds4-new
  cp "$1" "$t" && chown 0:0 "$t" && chmod 0644 "$t" &&
    chcon u:object_r:system_lib_file:s0 "$t" &&
    [ "$(sha "$t")" = "$3" ] && mv -f "$t" "$2" && return 0
  rm -f "$t"
  return 1
}
install_files() {
  if [ "$(sha "$DEST")" = "$ORIG" ]; then put "$DEST" "$STOCK" "$ORIG" || return 1; fi
  if [ "$(sha "$LIB")" != "$SHIM_HASH" ]; then
    put "$COMPANION/libbluetooth_jni_shim.so" "$LIB" "$SHIM_HASH" || return 1
  fi
  [ "$(sha "$DEST")" = "$PATCH" ] || put "$MODDIR/payload.so" "$DEST" "$PATCH"
}
restore_stock() { [ "$(sha "$STOCK")" = "$ORIG" ] && put "$STOCK" "$DEST" "$ORIG"; }

# Companion creates the overlay at post-fs-data. That stage is skipped when root
# is loaded after boot, so run its own script if nothing is mounted yet.
ensure_overlay() {
  sees_overlay "$INIT" && return 0
  [ "$(mounts "$INIT")" = 0 ] || die "Another module covers the Bluetooth library; not touched"
  [ ! -e "$OVERLAY" ] || mv "$OVERLAY" "$RAM-orphan.$$" || die "Cannot move orphan overlay"
  say "Companion overlay missing; creating it"
  sh "$COMPANION/post-fs-data.sh" >&2
  sees_overlay "$INIT" || die "Companion could not create its overlay"
  [ "$(sha "$DEST")" = "$ORIG" ] || die "Unexpected Bluetooth library; not patched"
}
ensure_zygote() {
  for p in $(zygotes); do
    sees_overlay "$p" && continue
    [ -d "/proc/$p" ] || continue
    [ "$(mounts "$p")" = 0 ] || return 1
    # Android's nsenter would parse the options of mount without "--".
    nsenter -t "$p" -m -- mount -o bind "$OVERLAY" "$APEX" >&2
    sees_overlay "$p" || [ ! -d "/proc/$p" ] || return 1
  done
}

field() { sed -n "s/^$1=//p" "$PENDING" 2>/dev/null; }
restore_scan() {
  case "$1" in
    1) settings put global ble_scan_always_enabled 1 ;;
    null) settings delete global ble_scan_always_enabled ;;
    *) return 0 ;;
  esac >&2
}
finish() {
  result=$?
  trap - EXIT INT TERM
  if [ "$result" != 0 ] && [ "$restarting" = 1 ]; then
    if [ "$replaced" = 1 ]; then
      say "Failed; restoring the original library"
      svc bluetooth disable >&2; waitstate STATE_OFF
      am force-stop com.android.bluetooth >&2
      restore_stock || say "Original library not available; patched one left in RAM"
    fi
    if [ "$radio" = 1 ]; then svc bluetooth enable >&2; waitstate STATE_ON; fi
  fi
  [ "$restarting" != 1 ] || restore_scan "$scan"
  [ "$locked" != 1 ] || rm -rf "$LOCK"
  exit "$result"
}

report() {
  for p in $INIT $(zygotes) $(bluetooth); do
    echo "$(tr '\0' ' ' <"/proc/$p/cmdline" | awk '{print $1}') pid=$p mounts=$(mounts "$p")" \
      "overlay=$(sees_overlay "$p" && echo yes || echo NO)"
  done
  case "$(sha "$DEST")" in
    "$PATCH") echo "library=v4 patch" ;;
    "$ORIG") echo "library=original" ;;
    '') echo "library=missing" ;;
    "$SHIM_HASH") echo "library=OVERWRITTEN by the Companion shim" ;;
    *) echo "library=unknown $(sha "$DEST")" ;;
  esac
  echo "shim=$([ "$(sha "$LIB")" = "$SHIM_HASH" ] && echo ok || echo BAD)"
  echo "loaded by Bluetooth=$(loaded && echo yes || echo NO)"
  [ ! -e "$PENDING" ] || echo "failed attempts=$tries"
}

SHIM_HASH=$(sha "$COMPANION/libbluetooth_jni_shim.so")
tries=0
if [ -e "$PENDING" ]; then tries=$(field tries); tries=${tries:-1}; fi
[ "$MODE" != status ] || { report; exit 0; }
case "$MODE" in early|boot|repair) ;; *) die "Unknown mode";; esac

[ ! -f "$LOG" ] || [ "$(wc -c <"$LOG")" -lt 32768 ] || mv -f "$LOG" "$LOG.old"
exec 2>>"$LOG"
[ "$(getprop ro.build.fingerprint)" = "$FINGERPRINT" ] || die "Firmware mismatch; skipped"
[ "$(sha "$MODDIR/payload.so")" = "$PATCH" ] || die "Payload mismatch; skipped"
[ -n "$SHIM_HASH" ] || die "Companion not installed"
[ ! -e "$COMPANION/disable" ] || die "Companion disabled"
grep -qx 'version=1.2.1' "$COMPANION/module.prop" || die "Companion version mismatch"
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

if [ "$MODE" = early ]; then
  # On a soft reboot zygote may still be exiting. If it stays, root was loaded
  # into a running system and the boot stage has to restart Bluetooth itself.
  i=0
  while [ -n "$(zygotes)" ]; do
    i=$((i+1)); [ "$i" -lt 4 ] || { say "System already running; left to the boot stage"; exit 0; }
    sleep 1
  done
  lock 10 || die "Busy; left to the boot stage"
  if [ "$tries" -ge "$MAX_TRIES" ]; then
    [ "$(sha "$DEST")" = "$ORIG" ] || restore_stock
    die "$tries failed attempts; patch not applied until repaired by hand"
  fi
  ensure_overlay
  install_files && healthy || die "Patch could not be prepared"
  say "Patch ready before Bluetooth starts"
  exit 0
fi

if [ "$MODE" = boot ]; then
  i=0
  while [ "$(getprop sys.boot_completed)" != 1 ]; do
    i=$((i+1)); [ "$i" -lt 150 ] || die "Boot not completed"
    sleep 2
  done
  sleep 5
fi
# A second instance (soft reboot, Action button, app) waits for its turn.
lock 150 || die "Another repair is still running"
if [ -e "$PENDING" ]; then
  tries=$(field tries); tries=${tries:-1}
  # An attempt killed half way may have left Bluetooth scanning off.
  [ "$(settings get global ble_scan_always_enabled)" != 0 ] || restore_scan "$(field scan)"
fi
if [ "$MODE" = repair ]; then tries=0
elif [ "$tries" -ge "$MAX_TRIES" ]; then
  die "$tries failed attempts; automatic retry stopped. Use the module Action button"
fi
ensure_overlay
radio=$(settings get global bluetooth_on)
case "$radio" in 0|1) ;; *) die "Unrecognized Bluetooth state: $radio (airplane mode?)";; esac
if healthy; then
  if [ "$radio" = 0 ] && [ -z "$(bluetooth)" ]; then
    say "Patch active; Bluetooth is off"; exit 0
  fi
  if wait_loaded 20; then
    rm -f "$PENDING"
    say "Patch active; Bluetooth not restarted"; exit 0
  fi
fi

say "Patch not active; restarting Bluetooth only"
scan=$(settings get global ble_scan_always_enabled)
case "$scan" in 0|1|null) ;; *) die "Unrecognized scan setting";; esac
printf 'tries=%s\nscan=%s\n' "$((tries+1))" "$scan" >"$PENDING" || die "Cannot write recovery marker"
usable=0
case "$(sha "$DEST")" in "$ORIG"|"$PATCH") usable=1;; esac
restarting=1
# Always-on scanning keeps the Bluetooth process alive while the radio is off.
[ "$scan" = 0 ] || settings put global ble_scan_always_enabled 0 >&2 || die "Scan setting failed"
svc bluetooth disable >&2 || die "Disable request failed"
# With an overwritten library Bluetooth cannot run, so it may never report OFF.
waitstate STATE_OFF || [ "$usable" = 0 ] || die "Bluetooth failed to reach OFF"
am force-stop com.android.bluetooth >&2 || die "Unable to stop Bluetooth"
replaced=1
install_files || die "Library replacement failed"
ensure_zygote || die "Overlay not visible to new processes"
healthy || die "Overlay verification failed"
if [ "$radio" = 1 ]; then
  svc bluetooth enable >&2 || die "Enable request failed"
  waitstate STATE_ON || die "Bluetooth did not reach ON"
  wait_loaded 30 || die "Bluetooth did not load the patch"
fi
rm -f "$PENDING"
say "Patch active; Bluetooth restarted"
exit 0
