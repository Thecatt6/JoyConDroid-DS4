#!/system/bin/sh
exec sh "${0%/*}/jcd-overlay.sh" boot >/dev/null
