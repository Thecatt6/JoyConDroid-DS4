# KernelSU module install hook. No firmware files are placed in /system.
SKIPUNZIP=0
[ "$(getprop ro.build.fingerprint)" = 'samsung/a53xnaeea/a53x:16/BP2A.250605.031.A3/A536BXXSPGZK2:user/release-keys' ] || abort "Unsupported firmware"
# An update ZIP contains no Samsung binary: reuse the one generated for this phone.
if [ ! -f "$MODPATH/payload.so" ]; then
  cp /data/adb/modules/jcd_ds4_dual_role_a53/payload.so "$MODPATH/payload.so" ||
    abort "Update only: install a locally generated full module first"
  ui_print "Reusing the patched library already on this phone."
fi
[ "$(sha256sum "$MODPATH/payload.so" | awk '{print $1}')" = '80b2fdb68cb8729780780cb39db11588013609fa9144ed66da45d3cc851dd491' ] || abort "Wrong locally generated payload"
for script in jcd-overlay.sh service.sh post-mount.sh action.sh; do
  set_perm "$MODPATH/$script" 0 0 0755
done
set_perm "$MODPATH/payload.so" 0 0 0600
# Recent KernelSU versions apply the module at once; older ones at the next boot.
MODULE_HOT_INSTALL_REQUEST=true
MODULE_HOT_RUN_SCRIPT=action.sh
ui_print "Bluetooth restarts briefly. No phone reboot if KernelSU supports hot install;"
ui_print "otherwise one soft reboot. Action button: repair now."
