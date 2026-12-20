#!/system/bin/sh
# Wireless ADB boot service (Nemesis starts it at every boot and keeps it running).
# Does nothing unless the owner turned on "start at boot" in the app. With it on, ADB is started
# whenever the projection Wi-Fi is up and ADB is not running: after a boot, and again after the
# Wi-Fi came back (the session ends when the Wi-Fi goes away, for example while parked).
# A stop by hand in the app holds until the next boot (control.sh keeps that mark).
export PATH=/system/bin:/system/xbin:/data/nemesis/bin
ROOT=/data/nemesis/apps/blackr.wireless.adb
OPT=/data/nemesis/blackr-wireless-adb-options
STATE=/data/nemesis/blackr-wireless-adb-session
BOOT=$(cat /proc/sys/kernel/random/boot_id) || exit 1
ap_up() {
    local d
    for d in /sys/class/net/wlan0 /sys/class/net/rtwlan*; do
        [ -d "$d" ] || continue
        case "$(ip -4 addr show dev "${d##*/}" 2>/dev/null)" in
            *'inet 192.168.0.1/24 '*|*'inet 192.168.43.1/24 '*) return 0;;
        esac
    done
    return 1
}
running() {
    local pid rest
    [ "$(cat "$STATE/launcher.boot" 2>/dev/null)" = "$BOOT" ] || return 1
    read -r pid rest < "$STATE/launcher.pid" 2>/dev/null || return 1
    case "$pid" in ''|*[!0-9]*) return 1;; esac
    [ -d "/proc/$pid" ]
}
# Seconds to wait before the next try: 10, then doubling up to 10 minutes while starts keep failing.
wait_s=10
while :; do
    sleep "$wait_s"
    if [ "$(cat "$OPT/boot" 2>/dev/null)" != 1 ] || [ "$(cat "$OPT/stopped" 2>/dev/null)" = "$BOOT" ]; then wait_s=10; continue; fi
    [ "$(getprop sys.boot_completed)" = 1 ] || { wait_s=10; continue; }
    if running; then
        [ "$(cat "$STATE/status" 2>/dev/null)" != LISTENING ] || wait_s=10
        continue
    fi
    ap_up || { wait_s=10; continue; }
    /system/bin/sh "$ROOT/bin/control.sh" autostart >/dev/null 2>&1
    if [ "$(cat "$STATE/status" 2>/dev/null)" = LISTENING ]; then wait_s=10
    else wait_s=$((wait_s * 2)); [ "$wait_s" -le 600 ] || wait_s=600; fi
done
