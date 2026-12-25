#!/system/bin/sh
# KernelSU runs this after every post-fs-data.sh and before zygote, on soft reboots too.
exec sh "${0%/*}/jcd-overlay.sh" early >/dev/null
