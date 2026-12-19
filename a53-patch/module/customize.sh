# KernelSU module install hook. No firmware files are placed in /system.
SKIPUNZIP=0
[ "$(getprop ro.build.fingerprint)" = 'samsung/a53xnaeea/a53x:16/BP2A.250605.031.A3/A536BXXSPGZK2:user/release-keys' ] || abort "Unsupported firmware"
[ "$(sha256sum "$MODPATH/payload.so" | awk '{print $1}')" = '80b2fdb68cb8729780780cb39db11588013609fa9144ed66da45d3cc851dd491' ] || abort "Wrong locally generated payload"
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/payload.so" 0 0 0600
ui_print "Experimental: applies only to Companion RAM overlay after boot."
ui_print "Disable module and reboot for rollback."
