#!/system/bin/sh
# KernelSU "Action" button: repair now, without rebooting.
sh "${0%/*}/jcd-overlay.sh" repair
result=$?
sh "${0%/*}/jcd-overlay.sh" status
exit $result
