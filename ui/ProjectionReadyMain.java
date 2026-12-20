package neev.adb;

/** Root-only readiness probe. Never prints the network name or password. */
public final class ProjectionReadyMain {
    public static void main(String[] args) {
        if (args.length != 1 || !("wlan0".equals(args[0]) || args[0].matches("rtwlan[0-9]{1,3}")) || android.os.Process.myUid() != 0) System.exit(1);
        if (!WifiInfo.readyForListener(args[0])) System.exit(1);
    }
}
