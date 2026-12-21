# A53 dual-role v4 — local module generator

**Experimental, exact firmware only**: Galaxy A53 5G SM-A536B,
`A536BXXSPGZK2`, Android 16, fingerprint and hashes in
`libbluetooth_jni_v4_dynamic.json`. Requires root and JoyConDroid Companion
1.2.1. The underlying v4 RAM patch was tested with an Android tablet;
the new persistent boot helper itself has not yet been tested on-device.

The module is an add-on to Companion, not a replacement. It waits until
after boot for Companion's `/dev/btlib64` overlay, checks firmware, stock
library and patched payload hashes, briefly stops Bluetooth if necessary,
then replaces only that RAM overlay. It restores the prior radio/scan
settings, validates the running Bluetooth namespace when initially ON,
and leaves an incomplete-attempt marker after any failure. No system
partition, pairing database or boot image is modified. If Bluetooth fails,
disable this add-on in KernelSU and reboot. Keep the existing known-good
one-boot patch as a fallback. Do not test this on a different firmware.

## Generate locally (Linux PC, Python 3 and LLVM tools)

Requires `llvm-mc`, `ld.lld`, `llvm-objcopy`, `llvm-nm`, `llvm-objdump`
and a **pristine original** `libbluetooth_jni_orig.so` extracted from your
own matching phone before applying the v4 patch (or after reverting it).
Do not use the already-patched library. Check the original SHA in the
manifest. If you have it saved locally:

```bash
python3 a53-patch/build-module.py /path/to/libbluetooth_jni_orig.so ./local-module.zip
```

The generated ZIP contains your device's firmware library. **Do not upload
or redistribute it.** Install locally via KernelSU Manager's module
installation UI, then reboot when ready to test. No module has been
installed by these instructions alone.

Check the boot log on your own root-enabled device:

```bash
adb shell 'su -c "cat /data/adb/modules/jcd_ds4_dual_role_a53/last-boot.log"'
```

After a failed attempt remove/disable the addon and reboot, rather than
deleting the pending marker and retrying blindly. If a hard kill interrupts
the script, settings rollback is best-effort; check always-on Bluetooth
scanning in Android settings.

For non-persistent patch generation:

```bash
python3 a53-patch/patch_dual_role.py /path/to/libbluetooth_jni_orig.so ./patched.so --receiver dynamic
```

Tests without firmware (instruction model, not the original Bluetooth stack):

```bash
python3 a53-patch/test_patch.py
```

Set `JCD_ORIGINAL_SO=/path/to/original.so` to include firmware/hash fixtures.

## Soft-reboot compatibility (0.1.1-alpha candidate)

Companion 1.2.1's unmodified APEX setup is not idempotent on this A53:
a second bind can copy the shim into the original JNI slot. The exact
firmware-specific fix is documented in [SOFT-REBOOT.md](SOFT-REBOOT.md).
Install the Companion fix as well as the updated DS4 addon to support
soft reboot testing. The addon now verifies the mount and reuses an
already-patched overlay without changing Bluetooth settings.

The test suite models mount identity, SHA checks and failure/reentry paths;
it does not test the Android kernel, SELinux, real soft reboot or other
Bluetooth features. A previously corrupted/duplicated overlay must be
cleared with a **full** reboot before testing.
