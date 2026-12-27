# A53 Companion 1.2.1 soft-reboot fix (experimental)

Only for the SM-A536B on A536BXXSPGZK2, exact fingerprint in the existing
patch manifest. The Companion 1.2.1 upstream script is used as input;
the generator refuses modified/other versions. No Samsung binary or
upstream replacement script is distributed. Other firmware is not
validated and must not install this fix.

## Behavior

- Fresh boot: require zero target mounts in the setup and init namespaces,
  verify the canonical APEX is not the shim, verify exact stock SHA256
  after the usual SONAME edit, and bind once after staging.
- Reentry: require one mount of the actual /dev/btlib64 directory in both
  namespaces and matching shim hashes. Accept the exact stock or v4
  original hash; do not copy, patch, mount, or change radio settings again.
- Unknown original, duplicate mount, different namespace, orphan overlay,
  or modified shim: fail closed with a diagnostic. Do not automatically
  unmount an active Bluetooth library; recover with a full reboot.
- DS4 module 0.2.0-alpha: repairs what the unmodified Companion script leaves
  after a soft reboot, so this Companion fix is optional with it. If v4 is
  already loaded, preserves it without a radio restart. See README.md.
  Disabling the addon after applying v4 requires a full reboot to remove
  the in-RAM patch. Disabling Companion also requires a full reboot.

## Local generation and installation

Before starting: save the original Companion script, make sure root
will be available after a full reboot, keep a recovery method, and do
not attempt live mount repair. If presently in a crash loop, disable the
addon and Companion in KernelSU and fully reboot if needed to restore BT.
Do not test if another module manages the same library overlay.

From this repository root, copy your installed script through ADB.
Examples use one connected device; use `adb -s SERIAL ...` if needed.

```sh
adb shell "su -c 'cp /data/adb/modules/JoyConDroidCompanion/post-fs-data.sh /data/local/tmp/jcd-companion-original.sh && chmod 0644 /data/local/tmp/jcd-companion-original.sh'"
adb pull /data/local/tmp/jcd-companion-original.sh companion-original.sh
python3 a53-patch/fix-companion.py companion-original.sh companion-fixed.sh
adb push companion-fixed.sh /data/local/tmp/jcd-companion-fixed.sh
```

On Windows use `py -3` if `python3` is not available. The generator
requires the exact 1.2.1 script hash (LF, or CRLF normalized to LF).
Do not bypass it if the script differs.

In an interactive `adb shell`, then `su` (root), run this block once:

```sh
M=/data/adb/modules/JoyConDroidCompanion
B="$M/post-fs-data.sh.pre-soft-reboot-fix"
[ ! -e "$B" ] &&
cp -p "$M/post-fs-data.sh" "$B" &&
cp -p "$M/post-fs-data.sh" "$M/post-fs-data.sh.new" &&
cat /data/local/tmp/jcd-companion-fixed.sh > "$M/post-fs-data.sh.new" &&
sh -n "$M/post-fs-data.sh.new" &&
mv -f "$M/post-fs-data.sh.new" "$M/post-fs-data.sh" &&
echo "Companion candidate installed; full reboot required"
```

If a command fails or the backup already exists, stop and inspect.
Never overwrite the backup. Exit the root shell. Generate the DS4 module
again using the existing local original library and `build-module.py`
(see README); install it in KernelSU if desired. Ensure Companion is
enabled before reboot. For isolation, first test Companion alone, then
enable the addon for a second phase. Do not redistribute that ZIP.

## Physical verification

1. **Full reboot**, start Bluetooth, confirm mount count 1 / expected
   stock hash with addon disabled; use a normal Bluetooth controller or
   headphones. Apply the following read-only checks via an interactive
   root shell:

```sh
for pid in 1 $(pidof zygote64 zygote) $(pidof com.android.bluetooth); do
  echo "PID $pid"
  awk '$5=="/apex/com.android.bt/lib64"{n++;print} END{print "count=" n+0}' /proc/$pid/mountinfo
  sha256sum /proc/$pid/root/apex/com.android.bt/lib64/libbluetooth_jni_orig.so
done
sha256sum /dev/btlib64/libbluetooth_jni_orig.so
logcat -d -s JCD-A53-OVERLAY:I JCD-DS4-BOOT:I
```

2. Perform two soft reboots using the same method that reproduced the
   bug. Repeat those checks each time, including ordinary Bluetooth.
   Expect one mount and the same stock hash. Logs should say "Reusing
   verified overlay" if post-fs-data runs again.
3. Enable updated DS4 addon; fully reboot. Expected original hash is
   now v4 (see manifest), with one mount and no crash loop. Check
   `/data/adb/modules/jcd_ds4_dual_role_a53/last-boot.log`.
4. Repeat two soft reboots. Expect unchanged v4 hash, one mount, and
   "Patch active; Bluetooth not restarted" if the service reruns.
   Test simultaneous DS4-to-tablet forwarding and ordinary Bluetooth.
   Test other Bluetooth modules individually before assuming compatibility.

If anything fails: disable the addon and Companion and fully reboot;
never repeatedly soft reboot a corrupt overlay. To restore the original
Companion script, in a root shell (after disabling and before a full reboot):

```sh
M=/data/adb/modules/JoyConDroidCompanion
[ -f "$M/post-fs-data.sh.pre-soft-reboot-fix" ] &&
cp -p "$M/post-fs-data.sh.pre-soft-reboot-fix" "$M/post-fs-data.sh"
```

This candidate has **not** been tested on-device. Simulation:
`python3 a53-patch/test_soft_reboot.py`. It exercises actual shell
branches with mocked mount views, hashes and radio commands.
