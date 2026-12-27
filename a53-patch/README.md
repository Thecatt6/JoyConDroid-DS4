# A53 dual-role v4 — local module generator

**Experimental, exact firmware only**: Galaxy A53 5G SM-A536B,
`A536BXXSPGZK2`, Android 16, fingerprint and hashes in
`libbluetooth_jni_v4_dynamic.json`. Requires root and JoyConDroid Companion
1.2.1. The underlying v4 RAM patch was tested with an Android tablet;
the boot and repair scripts have not yet been tested on-device.

The module is an add-on to Companion, not a replacement. It only changes the RAM
overlay `/dev/btlib64`, after checking firmware, library and payload hashes. No
system partition, pairing database or boot image is modified.

## What it does by itself (0.2.0)

`module/jcd-overlay.sh` is the whole logic:

| Mode | When | Effect |
|------|------|--------|
| `early` | KernelSU `post-mount`, before zygote, also on soft reboots | Puts the patch in place before Bluetooth starts; nothing to restart |
| `boot` | after boot (`service.sh`) | Checks the library Bluetooth really mapped; restarts **only Bluetooth** if needed |
| `repair` | Action button, JoyConDroid app | Same, now |
| `status` | by hand | Read-only report |

It recovers without a full reboot from: Companion 1.2.1 running twice (stacked
binds, original overwritten by the shim), a missing overlay when root is loaded
after boot, two instances at once, and an interrupted attempt. A failed attempt
restores the original library and is retried at the next boot; after three
failures it stops until the Action button is pressed. It still refuses another
firmware, another Companion version or an overlay made by a different module.
If Bluetooth fails, disable this add-on in KernelSU and fully reboot.

## Generate locally (Linux PC, Python 3 and LLVM tools)

Requires `llvm-mc`, `ld.lld`, `llvm-objcopy`, `llvm-nm`, `llvm-objdump`
and a **pristine original** `libbluetooth_jni_orig.so` extracted from your
own matching phone before applying the v4 patch (or after reverting it).
Do not use the already-patched library. Check the original SHA in the
manifest. If you have it saved locally:

```bash
python3 a53-patch/build-module.py /path/to/libbluetooth_jni_orig.so ./local-module.zip
```

To update an installed module only the scripts are needed. This ZIP contains no
firmware, needs no LLVM tools or PC-side library, and reuses the installed one:

```bash
python3 a53-patch/build-module.py --update ./module-update.zip
```

Recent KernelSU versions apply it at once; older ones after one soft reboot.

The full generated ZIP contains your device's firmware library. **Do not upload
or redistribute it.** Install locally via KernelSU Manager's module
installation UI, then reboot when ready to test. No module has been
installed by these instructions alone.

Check the boot log on your own root-enabled device:

```bash
adb shell 'su -c "cat /data/adb/modules/jcd_ds4_dual_role_a53/last-boot.log"'
```

If a hard kill interrupts the script, the next run restores the always-on
Bluetooth scanning setting it had saved.

For non-persistent patch generation:

```bash
python3 a53-patch/patch_dual_role.py /path/to/libbluetooth_jni_orig.so ./patched.so --receiver dynamic
```

Tests without firmware (instruction model, not the original Bluetooth stack):

```bash
python3 a53-patch/test_patch.py
```

Boot and repair scripts against real bind mounts and mount namespaces, with fake
Android commands (needs unprivileged user namespaces, no root):

```bash
python3 a53-patch/test_overlay.py
```

Set `JCD_ORIGINAL_SO=/path/to/original.so` to include firmware/hash fixtures.

## Soft-reboot compatibility

Companion 1.2.1's unmodified APEX setup is not idempotent on this A53: a second
run copies the shim into the original JNI slot. Since 0.2.0 this module undoes
that before Bluetooth starts, so the Companion script fix in
[SOFT-REBOOT.md](SOFT-REBOOT.md) is optional; both combinations are tested.
The tests do not cover Samsung's kernel, SELinux policy or Bluetooth stack:
0.2.0 has **not** been tested on-device yet.
