package neev.adb;
/** Root-only one-shot; writes credentials only to the caller's private process pipe. */
public final class WifiReadMain {
    public static void main(String[] args) {
        if(args.length!=0 || android.os.Process.myUid()!=0) {
            System.out.println("WIFI_INFO_ERROR=ROOT_PERMISSION"); System.exit(1);
        }
        WifiInfo value=null;
        try {
            value=WifiInfo.load();
            System.out.print("AP_SSID="+value.ssid+"\nAP_PASS="+value.passwordLabel(true)+"\n");
        } catch(WifiInfo.Unavailable failure) {
            System.out.println("WIFI_INFO_ERROR=" + WifiInfo.safeError(failure.code)); System.exit(1);
        } catch(Throwable failure) {
            System.out.println("WIFI_INFO_ERROR=READ_FAILED"); System.exit(1);
        }
        finally { if(value!=null)value.clear(); }
    }
}
