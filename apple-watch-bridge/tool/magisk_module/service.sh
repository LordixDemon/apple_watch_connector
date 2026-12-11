#!/system/bin/sh

repair_magisk_su_mount() {
    xbin=/system/xbin
    # Some ROMs leave the Magisk su mount unsearchable by app UIDs.
    [ -d "$xbin" ] && [ ! -L "$xbin" ] || return 0
    [ "$(readlink "$xbin/su")" = ./magisk ] && [ -x "$xbin/su" ] || return 0
    [ "$(stat -c %a "$xbin")" = 750 ] || return 0

    mount_has_flags() {
        awk -v path="$xbin" -v flags="$1" '
            $5 == path {
                count++
                for (i = 7; i <= NF && $i != "-"; i++) {}
                if ($4 == path && $6 == flags && $(i+1) == "tmpfs" &&
                    $(i+2) == "magisk" && $(i+3) ~ /^rw(,|$)/) safe++
            }
            END { exit !(count == 1 && safe == 1) }
        ' /proc/self/mountinfo
    }

    # Only remount the xbin bind, never the shared tmpfs superblock.
    mount_has_flags ro,relatime || return 0

    restore_read_only() {
        mount_has_flags ro,relatime && return 0
        mount_has_flags rw,relatime || return 1
        /data/adb/magisk/busybox mount -o remount,bind,ro,relatime "$xbin" &&
            mount_has_flags ro,relatime
    }

    trap 'restore_read_only || printf "%s\n" "Bridge: xbin mount restoration failed" >&2' EXIT
    trap 'exit 129' HUP
    trap 'exit 130' INT
    trap 'exit 143' TERM
    /data/adb/magisk/busybox mount -o remount,bind,rw,relatime "$xbin" || exit 1
    mount_has_flags rw,relatime || exit 1
    chmod o+x "$xbin" || exit 1
    restore_read_only || exit 1
    trap - EXIT
}

repair_magisk_su_mount

# Register Bridge as a non-UI wearable call companion. The phone keeps its dialer,
# and BridgeInCallService stays opt-in off until enabled in Companion.
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 120 ]; do
    sleep 1
    i=$((i + 1))
done
cmd appops set --user 0 dev.applewatchandroid.bridge MANAGE_ONGOING_CALLS allow || true
