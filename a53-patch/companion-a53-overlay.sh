# A53-only overlay implementation injected into Companion 1.2.1.
# Do not install on another build: both permitted original-library SHA256s
# are tied to the exact firmware/SONAME convention.
jcd_hash() {
    [ -f "$1" ] && sha256sum "$1" | awk '{print $1}'
}
jcd_mount_count() {
    [ -r "$1" ] || return 1
    awk -v target="$2" '$5 == target { n++ } END { print n+0 }' "$1"
}
jcd_identity() {
    stat -c '%d:%i' "$1"
}
jcd_overlay_log() {
    echo "JCD A53 overlay: $*" >&2
    log -t JCD-A53-OVERLAY "$*" 2>/dev/null || :
}
jcd_a53_overlay() (
    lib="$1"
    name="$2"
    original="${name%.so}_orig.so"
    shim="$MODDIR/${name%.so}_shim.so"
    overlay=/dev/btlib64
    stock=ca61f2dc3d3071a34ed2375cf19a1ba53a48dc67594c090f6dec05e354766100
    patched=80b2fdb68cb8729780780cb39db11588013609fa9144ed66da45d3cc851dd491
    lock=/dev/.jcd-a53-overlay.lock
    stage=""
    fail() { jcd_overlay_log "$*"; exit 1; }
    cleanup() {
        [ -z "$stage" ] || rm -rf "$stage"
        rmdir "$lock" 2>/dev/null || :
    }
    mkdir "$lock" || fail "Overlay setup busy or interrupted; full reboot required"
    trap cleanup EXIT
    trap 'exit 130' INT
    trap 'exit 143' TERM
    [ -f "$shim" ] || fail "Missing Companion shim"
    shim_hash=$(jcd_hash "$shim") || fail "Cannot hash shim"
    [ -n "$shim_hash" ] || fail "Empty shim hash"
    current=$(jcd_mount_count /proc/self/mountinfo "$lib") || fail "Cannot read own mountinfo"
    init=$(jcd_mount_count /proc/1/mountinfo "$lib") || fail "Cannot read init mountinfo"
    [ "$current" = "$init" ] || fail "Mount namespaces disagree; full reboot required"
    case "$current" in
      1)
        # The canonical path is already overlaid. Never copy from it.
        id=$(jcd_identity "$overlay") || fail "Missing overlay directory"
        [ -n "$id" ] || fail "Empty overlay identity"
        [ "$(jcd_identity "$lib")" = "$id" ] &&
        [ "$(jcd_identity "/proc/1/root$lib")" = "$id" ] ||
            fail "Unexpected mount source; full reboot required"
        [ "$(jcd_hash "$overlay/$name")" = "$shim_hash" ] &&
        [ "$(jcd_hash "$lib/$name")" = "$shim_hash" ] &&
        [ "$(jcd_hash "/proc/1/root$lib/$name")" = "$shim_hash" ] ||
            fail "Unexpected shim; full reboot required"
        h=$(jcd_hash "$overlay/$original")
        case "$h" in
          "$stock"|"$patched") ;;
          *) fail "Invalid original hash (possibly copied shim); full reboot required";;
        esac
        [ "$(jcd_hash "$lib/$original")" = "$h" ] &&
        [ "$(jcd_hash "/proc/1/root$lib/$original")" = "$h" ] ||
            fail "Original differs across namespaces; full reboot required"
        jcd_overlay_log "Reusing verified overlay ($h); no copy or bind mount"
        exit 0
        ;;
      0) ;;
      *) fail "Duplicate overlay mounts ($current); full reboot required";;
    esac
    # Fresh boot: do not touch an orphan directory that another namespace
    # might still be using. No versioned APEX path is guessed or hardcoded.
    [ ! -e "$overlay" ] && [ ! -L "$overlay" ] ||
        fail "Orphan overlay directory; full reboot required"
    [ -f "$lib/$name" ] || fail "Missing original JNI"
    [ "$(stat -c %s "$lib/$name")" = 14229840 ] ||
        fail "Unexpected original JNI size"
    [ "$(jcd_hash "$lib/$name")" != "$shim_hash" ] ||
        fail "Source is the shim; refusing copy"
    src_id=$(jcd_identity "$lib") && [ -n "$src_id" ] &&
    [ "$src_id" = "$(jcd_identity "/proc/1/root$lib")" ] ||
        fail "Unmodified APEX differs across namespaces"
    stage=$(mktemp -d /dev/.jcd-a53-overlay.XXXXXX) || fail "Cannot stage overlay"
    chmod 0755 "$stage" || fail "Cannot set directory permissions"
    # Match the existing Companion APEX file-copy behavior, with error checks.
    for f in "$lib"/*; do
        [ -f "$f" ] || continue
        bn=$(basename "$f")
        cp "$f" "$stage/$bn" && chcon u:object_r:system_lib_file:s0 "$stage/$bn" ||
            fail "Copy or label failed: $bn"
    done
    cp "$lib/$name" "$stage/$original" ||
        fail "Original copy failed"
    "$MODDIR/patch_sym" "$stage/$original" "$name" "${name%.so}.sx" ||
        fail "SONAME patch failed"
    [ "$(jcd_hash "$stage/$original")" = "$stock" ] ||
        fail "Pristine original SHA256 mismatch"
    chcon u:object_r:system_lib_file:s0 "$stage/$original" ||
        fail "Original label failed"
    cp "$shim" "$stage/$name" &&
    chcon u:object_r:system_lib_file:s0 "$stage/$name" &&
    [ "$(jcd_hash "$stage/$name")" = "$shim_hash" ] ||
        fail "Shim preparation failed"
    # Recheck just before committing; never mount over a changed target.
    [ "$(jcd_mount_count /proc/self/mountinfo "$lib")" = 0 ] &&
    [ "$(jcd_mount_count /proc/1/mountinfo "$lib")" = 0 ] &&
    [ ! -e "$overlay" ] && [ ! -L "$overlay" ] ||
        fail "Overlay changed during preparation"
    mv "$stage" "$overlay" || fail "Cannot publish overlay"
    stage=""
    mount --bind "$overlay" "$lib" || fail "Bind failed; full reboot required"
    [ "$(jcd_mount_count /proc/self/mountinfo "$lib")" = 1 ] &&
    [ "$(jcd_mount_count /proc/1/mountinfo "$lib")" = 1 ] &&
    [ "$(jcd_identity "/proc/1/root$lib")" = "$(jcd_identity "$overlay")" ] &&
    [ "$(jcd_identity "$lib")" = "$(jcd_identity "$overlay")" ] &&
    [ "$(jcd_hash "$lib/$original")" = "$stock" ] &&
    [ "$(jcd_hash "$lib/$name")" = "$shim_hash" ] ||
        fail "Mounted overlay verification failed; full reboot required"
    jcd_overlay_log "Created verified overlay; one bind mount"
)
