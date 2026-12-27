#!/system/bin/sh
# Collects DS4/Bluetooth logs on the phone itself: no PC needed.
#
# Run it from a root shell on the phone (Termux with tsu, or a KernelSU shell):
#
#   sh collect-ds4-logs.sh          collect the log buffers as they are
#   sh collect-ds4-logs.sh watch    clear logcat, wait 60 s while the fault is
#                                   reproduced, then collect
#
# Best moment to run it (either form): right after the controller failed to
# connect or disconnected, while the log buffers still hold those minutes.
# The result is one text file, ds4-logs-<date>.txt, in the Termux home
# directory (or $DS4_LOG_DIR when set).

set -u

if [ "$(id -u 2>/dev/null || echo "?")" != "0" ]; then
    echo "Serve il root: in Termux esegui prima 'tsu', poi rilancia questo script." >&2
    exit 1
fi

OUTDIR="${DS4_LOG_DIR:-/data/data/com.termux/files/home}"
[ -d "$OUTDIR" ] || OUTDIR="/tmp"
OUT="$OUTDIR/ds4-logs-$(date +%Y%m%d-%H%M%S).txt"

if [ "${1:-}" = "watch" ]; then
    logcat -c 2>/dev/null || true
    echo "Logcat azzerato. Ora riproduci il problema"
    echo "(collega il DS4, premi Resume, scollega/ricollega se serve):"
    echo "attendo 60 secondi, poi raccolgo i log..."
    sleep 60
fi

: > "$OUT" || { echo "Non riesco a scrivere in $OUTDIR" >&2; exit 1; }

section() {
    printf '\n===== %s =====\n' "$1" >> "$OUT"
}

section "Device, versions, user"
run() { "$@" >> "$OUT" 2>&1 || true; }
run date
run id
run getprop ro.product.model
run getprop ro.build.id
run getprop ro.build.version.release
run getprop ro.build.version.sdk
run getprop ro.build.fingerprint
run ksud --version
run su -v
head -n 1 /proc/version >> "$OUT" 2>&1 || true

section "Dual-role patch module"
MODULE="/data/adb/modules/jcd_ds4_dual_role_a53"
if [ -d "$MODULE" ]; then
    run sh "$MODULE/jcd-overlay.sh" status
    echo "--- last-boot.log (tail)" >> "$OUT"
    tail -n 100 "$MODULE/last-boot.log" >> "$OUT" 2>&1 || true
else
    echo "module directory $MODULE not found" >> "$OUT"
fi

section "Companion status files"
for f in /dev/btlinkmode /dev/btaddr; do
    echo "--- $f" >> "$OUT"
    ls -l "$f" >> "$OUT" 2>&1 || true
    cat "$f" >> "$OUT" 2>&1 || true
    echo >> "$OUT"
done

section "Input devices (dumpsys input, getevent)"
dumpsys input 2>/dev/null | grep -i -A12 -B2 -E "wireless controller|sony" >> "$OUT" || true
getevent -lp 2>/dev/null | grep -i -A3 -B2 -E "wireless controller|sony" >> "$OUT" || true

section "App logs (logcat, JCD tags)"
logcat -d -v threadtime -s \
    JCD-NativeDs4:V JCD-DS4-IO:V JCD-DS4-BOOT:V JCD-A53-OVERLAY:V \
    BluetoothControllerService:V >> "$OUT" 2>&1 || true

section "Android Bluetooth/HID logs (keyword scan, last 30000 lines)"
logcat -d -t 30000 -v threadtime 2>/dev/null \
    | grep -i -E "hidhost|hid_host|BluetoothHid|btif_hd|dualshock|wireless controller|BTA_HH|bta_hh" \
    | tail -n 400 >> "$OUT" || true

section "Kernel messages (input/hid/bluetooth)"
dmesg 2>/dev/null | grep -i -E "input:|hid|bluetooth|l2cap|sony|dualshock" | tail -n 100 >> "$OUT" || true

section "Bluetooth state (dumpsys bluetooth_manager, filtered)"
dumpsys bluetooth_manager 2>/dev/null \
    | grep -i -E "hid|dualshock|wireless controller|bonded|nintendo" \
    | head -n 300 >> "$OUT" || true

echo
echo "Fatto: $OUT"
echo "Per mandarlo:  cat \"$OUT\"  e incolla qui il testo,"
echo "oppure solo la sezione dei tag JCD:  grep -A10000 'App logs' \"$OUT\" | head -300"
echo "Aggiungi anche: ora esatta del problema, modalita background attiva"
echo "si/no, Switch collegata si/no."
