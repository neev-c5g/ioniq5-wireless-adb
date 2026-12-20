#!/bin/sh
# Mac-side checks of the 1.0.17 scripts in a sandbox (paths rewritten, car commands stubbed)
# and of the screen's status parser. The daemon itself only runs on the car.
set -u
here=$(cd "$(dirname "$0")/.." && pwd)
SB=$(cd "$(mktemp -d)" && pwd -P); trap 'rm -rf "$SB"' EXIT
fails=0
ok() { echo "PASS $1"; }
bad() { echo "FAIL $1"; fails=$((fails+1)); }
want() { case "$2" in *"$3"*) ok "$1";; *) bad "$1 (wanted $3, got: $(echo "$2" | tr '\n' ' ' | cut -c1-200))";; esac; }
R=$SB/data/nemesis/apps/blackr.wireless.adb
mkdir -p "$R/bin" "$R/runtime" "$R/svc" "$SB/stub" "$SB/proc"
echo boot-one > "$SB/proc/boot_id"; echo 3.18.24-tcc > "$SB/proc/osrelease"; echo test-install > "$R/installation.id"
for f in bin/control.sh runtime/session.sh svc/boot.sh; do
  sed -e "s#/data/nemesis#$SB/data/nemesis#g" -e "s#/proc/sys/kernel/random/boot_id#$SB/proc/boot_id#g" \
      -e "s#/proc/sys/kernel/osrelease#$SB/proc/osrelease#g" -e "s#/dev/blackr-wireless-adb-lock#$SB/lock#g" \
      -e "s#^export PATH=.*#export PATH=$SB/stub:/usr/bin:/bin#" -e "s#/system/bin/sh#/bin/sh#g" "$here/package/$f" > "$R/$f"
done
printf '#!/bin/sh\necho MONITOR\n' > "$R/runtime/monitor.sh"
printf '#!/bin/sh\necho "uid=0(root) gid=0(root)"\n' > "$SB/stub/id"
cat > "$SB/stub/getprop" <<'S'
#!/bin/sh
case "$1" in ro.build.product) echo NEEV.KOR.0000.V039.001.260902;; ro.board.platform) echo tcc803x;; sys.boot_completed) echo 1;; esac
S
printf '#!/bin/sh\necho "deadbeef $1"\n' > "$SB/stub/md5"
chmod +x "$SB/stub/"*
C="/bin/sh $R/bin/control.sh"
O=$SB/data/nemesis/blackr-wireless-adb-options; ST=$SB/data/nemesis/blackr-wireless-adb-session

out=$($C status); want "status without options: root off" "$out" "OPT_ROOT=0"; want "status without options: boot off" "$out" "OPT_BOOT=0"; want "no root shell while stopped" "$out" "ROOT_SHELL=0"
out=$($C option root on); want "root option on" "$out" "OPT_ROOT=1"; [ "$(cat "$O/root")" = 1 ] && ok "root option stored" || bad "root option stored"
out=$($C option boot on); want "boot option on" "$out" "OPT_BOOT=1"
out=$($C option root off); want "root option off" "$out" "OPT_ROOT=0"; want "boot option kept" "$out" "OPT_BOOT=1"
out=$($C option root maybe); [ $? = 2 ] && ok "bad option value refused" || bad "bad option value refused"
out=$($C option wifi on); [ $? = 2 ] && ok "unknown option refused" || bad "unknown option refused"
out=$($C option root); [ $? = 2 ] && ok "option without value refused" || bad "option without value refused"
[ ! -e "$SB/lock" ] && ok "lock released" || bad "lock released"

# A stop by hand holds the boot service back for this boot; turning the option on again lifts it.
$C stop >/dev/null; [ "$(cat "$O/stopped")" = boot-one ] && ok "stop marks this boot" || bad "stop marks this boot"
out=$($C autostart); want "autostart respects the stop" "$out" "AUTOSTART_OFF"; [ ! -d "$ST" ] && ok "autostart started nothing" || bad "autostart started nothing"
$C option boot on >/dev/null; [ ! -e "$O/stopped" ] && ok "boot option on lifts the stop" || bad "boot option on lifts the stop"
$C option boot off >/dev/null; out=$($C autostart); want "autostart with the option off" "$out" "AUTOSTART_OFF"

# A start copies the mode into the session; the worker exports it to the daemon. (The worker itself cannot run here.)
for n in session.sh daemon.sh neev-adbd mac.pub provider.jar; do [ -f "$R/runtime/$n" ] || : > "$R/runtime/$n"; done
$C option root on >/dev/null; $C option boot on >/dev/null
$C autostart >/dev/null 2>&1; [ "$(cat "$ST/root.mode" 2>/dev/null)" = 1 ] && ok "start hands root mode to the session" || bad "start hands root mode to the session"
[ -f "$ST/quiet" ] && ok "boot start is quiet" || bad "boot start is quiet"
sleep 1; rm -rf "$SB/lock"
$C option root off >/dev/null; rm -f "$ST/launcher.started"; $C start >/dev/null 2>&1
[ ! -f "$ST/root.mode" ] && ok "start without the option: no root mode" || bad "start without the option: no root mode"
[ ! -f "$ST/quiet" ] && ok "start by hand is not quiet" || bad "start by hand is not quiet"
sleep 1; rm -rf "$SB/lock"
grep -q 'cat root.mode' "$R/runtime/session.sh" && grep -q 'export NEEV_ADB_ROOT=1' "$R/runtime/session.sh" && ok "worker exports NEEV_ADB_ROOT" || bad "worker exports NEEV_ADB_ROOT"
( cd "$SB" && echo 1 > root.mode && export NEEV_ADB_WORKER_PID=1 && eval "$(grep 'cat root.mode' "$R/runtime/session.sh")" && [ "${NEEV_ADB_ROOT:-}" = 1 ] ) && ok "root.mode=1 sets the variable" || bad "root.mode=1 sets the variable"
( cd "$SB" && rm -f root.mode && unset NEEV_ADB_ROOT; eval "$(grep 'cat root.mode' "$R/runtime/session.sh")"; [ -z "${NEEV_ADB_ROOT:-}" ] ) && ok "no root.mode leaves it unset" || bad "no root.mode leaves it unset"

# Boot service: control.sh replaced by a recorder, sleep by a counter that ends the loop.
cp "$R/bin/control.sh" "$SB/control.real"
printf '#!/bin/sh\necho "$1" >> %s/calls\n' "$SB" > "$R/bin/control.sh"
cat > "$SB/stub/sleep" <<S
#!/bin/sh
n=\$(cat $SB/ticks 2>/dev/null || echo 0); n=\$((n+1)); echo \$n > $SB/ticks; echo "\$1" >> $SB/sleeps
[ \$n -le 4 ] || kill \$PPID
S
printf '#!/bin/sh\n[ -f %s/ap ] && echo "    inet 192.168.0.1/24 brd 192.168.0.255 scope global wlan0"\n' "$SB" > "$SB/stub/ip"
chmod +x "$SB/stub/sleep" "$SB/stub/ip"
sed -i '' -e "s#/sys/class/net/wlan0 /sys/class/net/rtwlan\*#$SB/net/wlan0#" "$R/svc/boot.sh"; mkdir -p "$SB/net/wlan0"
boot() { rm -f "$SB/calls" "$SB/ticks" "$SB/sleeps"; /bin/sh "$R/svc/boot.sh" >/dev/null 2>&1; cat "$SB/calls" 2>/dev/null | tr '\n' ' '; }
rm -rf "$ST" "$O"; : > "$SB/ap"
[ -z "$(boot)" ] && ok "service idle with the option off" || bad "service idle with the option off"
mkdir -p "$O"; echo 1 > "$O/boot"
want "service starts ADB when the Wi-Fi is up" "$(boot)" "autostart"
want "retries wait longer after a failed start" "$(tr '\n' ' ' < "$SB/sleeps")" "10 20 40"
rm -f "$SB/ap"; [ -z "$(boot)" ] && ok "service waits while the Wi-Fi is down" || bad "service waits while the Wi-Fi is down"
: > "$SB/ap"; echo boot-one > "$O/stopped"; [ -z "$(boot)" ] && ok "service respects a stop by hand" || bad "service respects a stop by hand"
echo boot-old > "$O/stopped"; want "a stop from an earlier boot no longer holds" "$(boot)" "autostart"
mkdir -p "$ST"; echo boot-one > "$ST/launcher.boot"; echo "$$ 1" > "$ST/launcher.pid"; mkdir -p "$SB/procfs"
sed -i '' -e "s#\"/proc/\$pid\"#\"$SB/procfs/\$pid\"#" "$R/svc/boot.sh"; mkdir -p "$SB/procfs/$$"
[ -z "$(boot)" ] && ok "service leaves a running ADB alone" || bad "service leaves a running ADB alone"

# Screen: status parser and the words it may send.
# The screen test needs a JDK, android.jar and the compiled screen classes:
#   JAVA_HOME=<jdk> ANDROID_JAR=<android.jar> UI_CLASSES=<javac output of ui/> sh tests/run.sh
J=${JAVA_HOME:-}; AJ=${ANDROID_JAR:-}; UC=${UI_CLASSES:-}
if [ -z "$J" ] || [ -z "$AJ" ] || [ -z "$UC" ]; then
  echo "SKIP screen parser (set JAVA_HOME, ANDROID_JAR, UI_CLASSES)"
  [ "$fails" = 0 ] && echo "ALL PASS" || echo "FAILED: $fails"; exit "$fails"
fi
mkdir -p "$SB/j"
cat > "$SB/j/ParseTest.java" <<'J'
package neev.adb;
public class ParseTest {
    static int bad;
    static void check(String name, boolean ok) { System.out.println((ok ? "PASS " : "FAIL ") + name); if (!ok) bad++; }
    public static void main(String[] a) {
        AdbControl.Snapshot s = AdbControl.Snapshot.parse("STATE=LISTENING\nOPT_ROOT=1\nOPT_BOOT=0\nROOT_SHELL=1\nCLIENT=CONNECTED\n");
        check("parser reads the options", s.optionsKnown && s.optRoot && !s.optBoot && s.rootShell);
        check("note: running as root", s.modeNote().equals("루트 셸로 실행 중"));
        s = AdbControl.Snapshot.parse("STATE=LISTENING\nOPT_ROOT=1\nOPT_BOOT=1\nROOT_SHELL=0\n");
        check("note: root waits for a restart", s.modeNote().contains("다시 시작하면 루트 셸"));
        s = AdbControl.Snapshot.parse("STATE=LISTENING\nOPT_ROOT=0\nOPT_BOOT=1\nROOT_SHELL=1\n");
        check("note: plain shell waits for a restart", s.modeNote().contains("다시 시작하면 일반 셸"));
        s = AdbControl.Snapshot.parse("STATE=STOPPED\nOPT_ROOT=1\nOPT_BOOT=1\nROOT_SHELL=0\n");
        check("no note while stopped", s.modeNote().length() == 0 && s.optBoot);
        s = AdbControl.Snapshot.parse("STATE=LISTENING\nOPT_ROOT=yes\nROOT_SHELL=2\n");
        check("odd values ignored", !s.optionsKnown && !s.rootShell);
        s = AdbControl.Snapshot.parse("STATE=LISTENING\nCLIENT=WAITING\n");
        check("old status (1.0.15) still parses", !s.optionsKnown && s.modeNote().length() == 0 && "LISTENING".equals(s.state));
        check("allowed words", AdbControl.allowedAction("option root on") && AdbControl.allowedAction("option boot off") && AdbControl.allowedAction("start"));
        check("other words refused", !AdbControl.allowedAction("option root on; reboot") && !AdbControl.allowedAction("remove") && !AdbControl.allowedAction("autostart"));
        System.exit(bad == 0 ? 0 : 1);
    }
}
J
"$J/bin/javac" -nowarn -encoding UTF-8 -cp "$UC:$AJ" -d "$SB/j" "$SB/j/ParseTest.java" 2>&1 | grep -v '^Note' 
"$J/bin/java" -cp "$SB/j:$UC:$AJ" neev.adb.ParseTest || fails=$((fails+1))
[ "$fails" = 0 ] && echo "ALL PASS" || echo "FAILED: $fails"
exit "$fails"
