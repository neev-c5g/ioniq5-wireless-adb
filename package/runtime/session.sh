#!/system/bin/sh
# The Nemesis launcher serializes run/recover and copies this entire kit to private storage.
export PATH=/system/bin:/system/xbin:/data/nemesis/bin
export LD_LIBRARY_PATH=/vendor/lib:/system/lib
umask 077
STATE=/data/nemesis/blackr-wireless-adb-session
LIVE=/dev/blackr-wireless-adb-live-$$
[ "$2" = "$STATE" ] && [ -d "$STATE" ] && [ ! -L "$STATE" ] && cd "$STATE" || exit 2
PROVIDER=/data/nemesis/apps/blackr.wireless.adb/runtime/provider.jar
BINARY=$STATE/neev-adbd
CHILD=0
PID=
BORN=
GUARD_PID=
GUARD_BORN=
BOOT=$(cat /proc/sys/kernel/random/boot_id) || exit 2

detail() { echo "$1" > detail.tmp && mv detail.tmp detail; }
report() {
    echo "$1" > status.tmp && mv status.tmp status || return 1
    case "$1" in WAIT_DONGLE|DONGLE_TIMEOUT) ;; *) detail "$1";; esac
}
notice() {
    [ ! -f quiet ] || return 0
    am broadcast -a com.hkmc.intent.action.TOAST -e com.hkmc.intent.extra.TOAST_MESSAGE "$1" --ez com.hkmc.intent.extra.TOAST_POPUPSHOWING true >/dev/null 2>&1 || :
}
uptime_s() {
    local up rest
    read -r up rest < /proc/uptime || return 1
    echo "${up%%.*}"
}
born() {
    local stat
    IFS= read -r stat < "/proc/$1/stat" || return 1
    # /proc/PID/stat's comm in parentheses may contain spaces. Trim it before indexing.
    stat=${stat##*) }
    set -- $stat
    [ "$#" -ge 20 ] && [ "$1" != Z ] && echo "${20}"
}
# Old toolbox builds differ in readlink availability; ls from this firmware prints " -> target".
points_to() {
    local dest listing
    dest=$(readlink "$1" 2>/dev/null) && { [ "$dest" = "$2" ]; return; }
    listing=$(ls -ld "$1" 2>/dev/null) || return 1
    case "$listing" in *" -> $2") return 0;; *) return 1;; esac
}
same_daemon() {
    [ -n "$PID" ] && [ -n "$BORN" ] && [ "$(born "$PID" 2>/dev/null)" = "$BORN" ] &&
        points_to "/proc/$PID/exe" "$BINARY"
}
# Also recognize our direct child while exec is in flight or procfs hides its exe.
# Recovery in a later process only uses the journaled birth + executable.
our_process() {
    same_daemon && return 0
    [ "$CHILD" = 1 ] && [ -n "$PID" ] || return 1
    local stat
    IFS= read -r stat < "/proc/$PID/stat" || return 1
    stat=${stat##*) }
    set -- $stat
    [ "$#" -ge 20 ] && [ "$1" != Z ] && [ "$2" = "$$" ] &&
        { [ -z "$BORN" ] || [ "${20}" = "$BORN" ]; }
}
stop_owned() {
    if our_process 2>/dev/null; then
        kill "$PID" 2>/dev/null || :
        local n=0
        while our_process 2>/dev/null && [ "$n" -lt 3 ]; do sleep 1; n=$((n+1)); done
        if our_process 2>/dev/null; then kill -9 "$PID" || return 1; sleep 1; fi
        our_process 2>/dev/null && return 1
    fi
    return 0
}
finish() {
    [ -z "$GUARD_PID" ] || stop_guard
    if ! stop_owned; then report STOP_FAILED; exit 1; fi
    if [ "$CHILD" = 1 ] && [ -n "$PID" ]; then wait "$PID" 2>/dev/null || :; fi
    [ ! -L "$LIVE" ] && rm -f "$LIVE/commands" 2>/dev/null
    rmdir "$LIVE" 2>/dev/null || :
    report "$1" && echo 1 > done
}

recover() {
    local saved_boot
    if [ -f daemon.owner ]; then
        read -r saved_boot PID BORN < daemon.owner || return 1
        case "$PID" in ''|*[!0-9]*) return 1;; esac
        [ "$PID" -gt 1 ] || return 1
        [ "$saved_boot" = "$BOOT" ] || PID=
    fi
    finish RECOVERED
}
case "$1" in recover) recover; exit $?;; run) ;; *) exit 2;; esac

# A guard is our direct child, never an AP service. Verify birth and parent before
# sending a signal, then reap it before its output files can be reused.
guard_child_live() {
    [ -n "$GUARD_PID" ] || return 1
    local stat
    IFS= read -r stat < "/proc/$GUARD_PID/stat" || return 1
    stat=${stat##*) }
    set -- $stat
    [ "$#" -ge 20 ] && [ "$1" != Z ] && [ "$2" = "$$" ] &&
        { [ -z "$GUARD_BORN" ] || [ "${20}" = "$GUARD_BORN" ]; }
}
stop_guard() {
    [ -n "$GUARD_PID" ] || return 0
    if guard_child_live 2>/dev/null; then
        kill "$GUARD_PID" 2>/dev/null || :
        sleep 1
        if guard_child_live 2>/dev/null; then kill -9 "$GUARD_PID" 2>/dev/null || :; fi
    fi
    wait "$GUARD_PID" 2>/dev/null || :
    GUARD_PID=; GUARD_BORN=
}
guard() {
    local started now result
    started=$(uptime_s) || return 1
    CLASSPATH="$PROVIDER" /system/bin/app_process /system/bin kr.ioniq5.usbcp.SafeInterface "$@" > guard.out 2> guard.error &
    GUARD_PID=$!
    GUARD_BORN=$(born "$GUARD_PID" 2>/dev/null) || GUARD_BORN=
    while guard_child_live 2>/dev/null; do
        [ ! -f stop ] || { stop_guard; return 125; }
        now=$(uptime_s) || { stop_guard; return 1; }
        if [ $((now-started)) -ge 5 ]; then
            stop_guard
            return 124
        fi
        sleep 1
    done
    wait "$GUARD_PID" 2>/dev/null
    result=$?
    GUARD_PID=; GUARD_BORN=
    return "$result"
}
# the AP gateway: Korea Projection's 192.168.43.1, or the USB Wi-Fi dongle package's 192.168.0.1
ap_addr() {
    local shown
    shown=$(ip -4 addr show dev "$1" 2>/dev/null) || return 1
    case "$shown" in *'inet 192.168.0.1/24 '*) AP_IP=192.168.0.1; AP_HEX=0100A8C0;; *'inet 192.168.43.1/24 '*) AP_IP=192.168.43.1; AP_HEX=012BA8C0;; *) return 1;; esac
}
projection_ready() {
    CLASSPATH=/data/nemesis/apps/blackr.wireless.adb/runtime/wifi-reader.jar \
        /system/bin/app_process /system/bin neev.adb.ProjectionReadyMain "$1" >/dev/null 2>&1
}
select_ap() {
    local candidate name count=0 selected index token extra result
    for candidate in /sys/class/net/wlan0 /sys/class/net/rtwlan*; do
        [ -d "$candidate" ] || continue
        name=${candidate##*/}
        ap_addr "$name" || continue
        # An IP address alone could be stale or belong to a client network.
        # Only bind to the matching live projection AP.
        projection_ready "$name" || continue
        count=$((count+1))
        IFACE=$name
    done
    [ "$count" -gt 0 ] || { detail PROJECTION_AP_NOT_READY; return 1; }
    [ "$count" = 1 ] || { detail AMBIGUOUS_AP; return 1; }
    if [ "$IFACE" != wlan0 ]; then
        guard select "$IFACE"; result=$?
        [ "$result" != 124 ] || { detail GUARD_TIMEOUT; return 1; }
        [ "$result" = 0 ] || { detail GUARD_FAILED; return 1; }
        read -r selected index token extra < guard.out || return 1
        [ "$selected" = "$IFACE" ] && [ -z "$extra" ] || { detail INVALID_SELECTION; return 1; }
        case "$token" in ''|*[!0-9a-f]*) detail INVALID_SELECTION; return 1;; esac
        [ "${#token}" = 64 ] && guard check "$IFACE" "$token" || { detail IDENTITY_CHANGED; return 1; }
    fi
    read -r INDEX < "/sys/class/net/$IFACE/ifindex" || return 1
    case "$INDEX" in ''|0*|*[!0-9]*) detail INVALID_SELECTION; return 1;; esac
    [ "$IFACE" = wlan0 ] || [ "$index" = "$INDEX" ] || { detail IDENTITY_CHANGED; return 1; }
    ap_addr "$IFACE"
}
startup_failure() {
    # Return a fixed diagnosis on the next STATUS visit without exporting raw vehicle logs.
    local line
    while IFS= read -r line; do
        case "$line" in
            *"CANNOT LINK EXECUTABLE"*|*"cannot locate symbol"*) echo DAEMON_LINKER_FAILED; return;;
            "Bind to WLAN:"*|"Bind to AP address:"*) echo DAEMON_BIND_FAILED; return;;
            "Invalid ADB public key"*) echo DAEMON_KEY_FAILED; return;;
            "Unable to listen as shell"*) echo DAEMON_SHELL_LISTEN_FAILED; return;;
            "Watch ADB worker:"*|"ADB worker unavailable"*) echo DAEMON_PARENT_FAILED; return;;
            "Dongle address unavailable"*) echo DAEMON_ADDRESS_UNAVAILABLE; return;;
            *"Permission denied"*|*"not executable"*|*"Exec format error"*) echo DAEMON_EXEC_FAILED; return;;
        esac
    done < daemon.log
    echo LISTENER_FAILED
}
listener_owned() {
    local sl addr peer st queue timer retr uid timeout inode rest fd
    # the AP address:5555, TCP_LISTEN. There may also be an unrelated socket.
    while read -r sl addr peer st queue timer retr uid timeout inode rest; do
        [ "$addr" = "$AP_HEX:15B3" ] && [ "$st" = 0A ] && [ -n "$inode" ] || continue
        for fd in /proc/"$PID"/fd/*; do
            points_to "$fd" "socket:[$inode]" && return 0
        done
    done < /proc/net/tcp
    return 1
}
# HUP can accompany the physical USB-to-dongle swap.
trap '' HUP
trap 'finish STOPPED; exit 0' TERM INT
if [ ! -r "$PROVIDER" ] || [ ! -s mac.pub ] || [ ! -x "$BINARY" ] || ! . ./daemon.sh; then
    finish MISSING_COMPONENT; exit 1
fi
detail NO_DONGLE && report WAIT_DONGLE && echo 1 > READY || exit 1
start=$(uptime_s) || exit 1
until select_ap; do
    [ ! -f stop ] || { finish STOPPED; exit 0; }
    now=$(uptime_s) || { finish CLOCK_FAILED; exit 1; }
    [ $((now-start)) -lt 240 ] || { finish DONGLE_TIMEOUT; notice '무선 ADB 종료: 폰 프로젝션 Wi-Fi를 확인해 주세요'; exit 1; }
    sleep 2
done
[ ! -f stop ] || { finish STOPPED; exit 0; }
export NEEV_ADB_WORKER_PID=$$
# The owner's root shell option, copied in by control.sh at start. The daemon then stays root.
[ "$(cat root.mode 2>/dev/null)" != 1 ] || export NEEV_ADB_ROOT=1
CMD_FILE=/dev/null
if mkdir "$LIVE" 2>/dev/null && [ ! -L "$LIVE" ]; then
    CMD_FILE="$LIVE/commands"
    echo "$CMD_FILE" > commands.path
fi
exec_daemon "$BINARY" "$IFACE" "$STATE/mac.pub" 6> "$CMD_FILE" 7> events.log 8> traffic.state 9> client.state > daemon.log 2>&1 &
PID=$!
CHILD=1
# An init-independent worker owns the child; on restart verify boot, PID birth, and executable.
BORN=$(born "$PID" 2>/dev/null) || { finish DAEMON_START_FAILED; exit 1; }
echo "$BOOT $PID $BORN" > owner.tmp && mv owner.tmp daemon.owner || { finish JOURNAL_FAILED; exit 1; }
n=0
until same_daemon && listener_owned; do
    [ ! -f stop ] || { finish STOPPED; exit 0; }
    if [ "$n" -ge 8 ] || ! kill -0 "$PID" 2>/dev/null; then
        finish "$(startup_failure)"; notice '무선 ADB 시작 실패: 상태 기록을 확인하세요'; exit 1
    fi
    sleep 1; n=$((n+1))
done
echo "$AP_IP" > endpoint
report LISTENING
notice '무선 ADB 준비됨: Mac에서 연결하세요'
checked=$(uptime_s) || { finish CLOCK_FAILED; exit 1; }
while :; do
    [ ! -f stop ] || { finish STOPPED; break; }
    same_daemon || { finish DAEMON_EXITED; break; }
    if ! read -r live < "/sys/class/net/$IFACE/ifindex" || [ "$live" != "$INDEX" ] || ! ap_addr "$IFACE"; then
        finish DONGLE_REMOVED; break
    fi
    # A WLAN may leave AP mode while retaining the address. End only our own
    # listener, even if it is still responding to an authorized client.
    now=$(uptime_s) || { finish CLOCK_FAILED; break; }
    if [ $((now-checked)) -ge 10 ]; then
        projection_ready "$IFACE" || { finish AP_ENDED; break; }
        checked=$now
    fi
    sleep 2
done
