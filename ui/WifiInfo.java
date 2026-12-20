package neev.adb;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.util.Arrays;

/** Explicit on-screen read only. Never logs, exports, executes or changes AP settings. */
final class WifiInfo {
    static final String CONFIG = "/data/nemesis/neev-usbcp/config/hotspot.conf";
    static final int LIMIT = 8192;
    final String ssid;
    private char[] password;

    private WifiInfo(String ssid, String password) {
        this.ssid = ssid;
        this.password = password.toCharArray();
    }

    static final class Unavailable extends Exception {
        final String code;
        Unavailable(String code) { super(code); this.code = code; }
        String userMessage() {
            if ("ROOT_PERMISSION".equals(code) || "ROOT_COMMAND".equals(code)) {
                return "무선 ADB의 권한 확인에 실패했습니다. NEMESIS 상태를 확인해 주세요.";
            }
            if ("ROOT_TIMEOUT".equals(code)) return "Wi-Fi 정보를 확인하는 데 시간이 초과됐습니다.";
            if ("AP_PROVIDER_UNAVAILABLE".equals(code)) return "카플레이 Wi-Fi 상태 서비스를 확인할 수 없습니다.";
            if ("AP_PROVIDER_TIMEOUT".equals(code)) return "카플레이 Wi-Fi 상태 확인이 지연되고 있습니다.";
            if ("AP_NOT_READY".equals(code)) return "폰 프로젝션 Wi-Fi가 아직 준비되지 않았습니다. 잠시 후 다시 확인해 주세요.";
            if ("AP_STALE".equals(code)) return "동글 Wi-Fi 상태가 오래되어 접속 정보를 확인할 수 없습니다.";
            if ("AP_IDENTITY".equals(code)) return "동글 Wi-Fi의 접속 정보를 확인하지 못했습니다.";
            if ("MISSING".equals(code)) {
                return "폰 프로젝션 Wi-Fi가 켜진 뒤 다시 확인해 주세요.";
            }
            if ("UNTRUSTED".equals(code)) {
                return "Wi-Fi 설정 파일의 소유자 또는 경로를 확인하지 못했습니다. 무선 ADB의 연결 상태를 확인하세요.";
            }
            if ("INVALID".equals(code)) {
                return "저장된 Wi-Fi 이름이나 암호 형식이 올바르지 않습니다. 무선 ADB의 연결 상태를 확인하세요.";
            }
            return "Wi-Fi 접속 정보를 읽지 못했습니다. 무선 ADB 상태를 확인해 주세요.";
        }
    }

    /** Only fixed categories may cross the privileged helper boundary. */
    static String safeError(String code) {
        if (code != null && (code.equals("MISSING") || code.equals("UNTRUSTED") || code.equals("INVALID")
                || code.equals("ROOT_PERMISSION") || code.equals("ROOT_COMMAND") || code.equals("ROOT_TIMEOUT")
                || code.equals("AP_PROVIDER_UNAVAILABLE") || code.equals("AP_PROVIDER_TIMEOUT")
                || code.equals("AP_NOT_READY") || code.equals("AP_STALE") || code.equals("AP_IDENTITY")
                || code.equals("READ_FAILED"))) return code;
        return "READ_FAILED";
    }

    static WifiInfo helperResult(int exit, String output) throws Unavailable {
        if (exit == 0) return parse(output, true);
        // Exact framing only. Arbitrary helper output is never shown to the user.
        if (output != null && output.matches("WIFI_INFO_ERROR=[A-Z_]+\\r?\\n")) {
            String code = output.substring("WIFI_INFO_ERROR=".length()).trim();
            throw new Unavailable(safeError(code));
        }
        throw new Unavailable("ROOT_COMMAND");
    }

    interface Ownership {
        void verify(FileInputStream input) throws Exception;
    }

    private static final class AndroidOwnership implements Ownership {
        public void verify(FileInputStream input) throws Exception {
            // Android 4.4 libcore: inspect the opened descriptor, not a second
            // path lookup, so replacement after opening cannot change ownership.
            Class<?> libcore = Class.forName("libcore.io.Libcore");
            Class<?> os = Class.forName("libcore.io.Os");
            Object instance = libcore.getField("os").get(null);
            Object stat = os.getMethod("fstat", FileDescriptor.class).invoke(instance, input.getFD());
            int uid = stat.getClass().getField("st_uid").getInt(stat);
            int mode = stat.getClass().getField("st_mode").getInt(stat);
            verifyOwnership(uid, mode);
        }
    }

    static void verifyOwnership(int uid, int mode) throws Unavailable {
        if (uid != 0 || (mode & 0170000) != 0100000 || (mode & 0022) != 0) {
            throw new Unavailable("UNTRUSTED");
        }
    }

    static WifiInfo load() throws Unavailable {
        if (android.os.Process.myUid() == 0) {
            return existingAp(null);
        }
        java.lang.Process child=null;
        java.util.Timer timer=null;
        final java.util.concurrent.atomic.AtomicBoolean timedOut=new java.util.concurrent.atomic.AtomicBoolean();
        try {
            child = new ProcessBuilder("/system/xbin/nemesis", "root", "-c",
                "CLASSPATH=/data/nemesis/apps/blackr.wireless.adb/runtime/wifi-reader.jar /system/bin/app_process /system/bin neev.adb.WifiReadMain")
                .redirectErrorStream(true).start();
            final java.lang.Process watched=child;
            timer=new java.util.Timer(true);
            timer.schedule(new java.util.TimerTask(){public void run(){timedOut.set(true);watched.destroy();}},5000L);
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            byte[] part=new byte[512]; int n;
            while((n=child.getInputStream().read(part))!=-1) {
                if(out.size()+n>LIMIT) throw new Unavailable("INVALID");
                out.write(part,0,n);
            }
            int exit=child.waitFor();
            if(timedOut.get())throw new Unavailable("ROOT_TIMEOUT");
            return helperResult(exit,out.toString("US-ASCII"));
        } catch (Unavailable failure) { throw failure; }
        catch (Exception failure) { throw new Unavailable(timedOut.get()?"ROOT_TIMEOUT":"ROOT_COMMAND"); }
        finally { if(timer!=null)timer.cancel(); if(child!=null) child.destroy(); }
    }

    static WifiInfo existingAp(String requested) throws Unavailable {
        boolean projectionInstalled = new File("/data/hmgapi/mods/neev-usb-wifi").exists();
        if (projectionInstalled) {
            try { return readProjectionAp(requested); }
            catch (Unavailable error) {
                if ("UNTRUSTED".equals(error.code) || "INVALID".equals(error.code)) throw error;
            }
            try { return readExternalAp(requested); }
            catch (Unavailable error) {
                if ("UNTRUSTED".equals(error.code) || "INVALID".equals(error.code)
                        || (requested != null && !"wlan0".equals(requested))) throw error;
            }
        }
        if (requested == null || "wlan0".equals(requested)) {
            try { return readKoreaProjectionAp(); }
            catch (Unavailable ignored) { /* Continue to the stock AP check. */ }
        }
        if (requested == null || "wlan0".equals(requested)) return readBuiltInAp();
        throw new Unavailable("AP_NOT_READY");
    }

    private static boolean hasGateway(String iface) throws Exception {
        java.net.NetworkInterface ni = java.net.NetworkInterface.getByName(iface);
        if (ni == null || !ni.isUp()) return false;
        java.util.Enumeration<java.net.InetAddress> addresses = ni.getInetAddresses();
        while (addresses.hasMoreElements())
            if (AP_ADDRESSES.contains(addresses.nextElement().getHostAddress())) return true;
        return false;
    }

    private static Object builtInProjectionService() throws Exception {
        // These are getters on the Gen5W platform Wi-Fi service. AP mode 2
        // distinguishes phone projection from ordinary tethering.
        if (!hasGateway("wlan0")) throw new Unavailable("AP_NOT_READY");
        Object binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "wifi");
        Class<?> api = Class.forName("android.net.wifi.IWifiManager");
        Object wifi = Class.forName("android.net.wifi.IWifiManager$Stub")
                .getMethod("asInterface", android.os.IBinder.class).invoke(null, binder);
        if (!Integer.valueOf(13).equals(api.getMethod("getWifiApEnabledState").invoke(wifi))
                || !Integer.valueOf(2).equals(api.getMethod("getWifiApMode").invoke(wifi)))
            throw new Unavailable("AP_NOT_READY");
        return wifi;
    }

    static boolean readyForListener(String iface) {
        if ("wlan0".equals(iface)) {
            try {
                WifiInfo korea = readKoreaProjectionAp();
                korea.clear();
                return true;
            } catch (Unavailable ignored) { /* Check the stock or external AP. */ }
            try { builtInProjectionService(); return true; }
            catch (Exception ignored) { /* A verified external AP can also use wlan0. */ }
        }
        if (!new File("/data/hmgapi/mods/neev-usb-wifi").exists()) return false;
        try {
            WifiInfo active = readProjectionAp(iface);
            active.clear();
            return true;
        } catch (Unavailable failure) {
            if ("UNTRUSTED".equals(failure.code) || "INVALID".equals(failure.code)) return false;
        }
        // A credential provider outage need not disconnect diagnostics from an
        // already beaconing, identifiable AP. Never change a network setting.
        try {
            String[] live = externalWorkers(iface);
            java.util.Map<String,String> status = pairs(externalControl(iface, "STATUS"));
            if (!"ENABLED".equals(status.get("state")) || !"5180".equals(status.get("freq"))) return false;
            String bssid = status.get("bssid[0]");
            if (bssid == null) bssid = pairs(externalControl(iface, "GET_CONFIG")).get("bssid");
            File mac = new File("/sys/class/net/" + iface + "/address").getCanonicalFile();
            return mac.getPath().startsWith("/sys/devices/") && boundedFile(mac.getPath(), 256).trim().equalsIgnoreCase(bssid)
                    && hasGateway(iface) && Arrays.equals(live, externalWorkers(iface));
        } catch (Exception unavailable) { return false; }
    }

    private static WifiInfo readBuiltInAp() throws Unavailable {
        try {
            Object wifi = builtInProjectionService();
            Object conf = Class.forName("android.net.wifi.IWifiManager").getMethod("getWifiApConfiguration").invoke(wifi);
            if (!(conf instanceof android.net.wifi.WifiConfiguration)) throw new Unavailable("AP_NOT_READY");
            android.net.wifi.WifiConfiguration config = (android.net.wifi.WifiConfiguration)conf;
            return fromBuiltInConfig(config.SSID, config.preSharedKey);
        } catch (Unavailable error) { throw error; }
          catch (Exception unavailable) { throw new Unavailable("AP_NOT_READY"); }
    }

    static WifiInfo fromBuiltInConfig(String ssid, String key) throws Unavailable {
        if (ssid != null && ssid.length() >= 2 && ssid.startsWith("\"") && ssid.endsWith("\""))
            ssid = ssid.substring(1, ssid.length() - 1);
        if (key != null && key.length() >= 2 && key.startsWith("\"") && key.endsWith("\""))
            key = key.substring(1, key.length() - 1);
        if (ssid == null || !ssid.matches("[ -~]{1,32}") || key == null || !key.matches("[ -~]{8,63}"))
            throw new Unavailable("AP_IDENTITY");
        return new WifiInfo(ssid, key);
    }

    private static WifiInfo readProjectionAp(String requested) throws Unavailable {
        android.net.LocalSocket socket = new android.net.LocalSocket();
        try {
            socket.connect(new android.net.LocalSocketAddress(
                    "ioniq5.cp.ap.v1", android.net.LocalSocketAddress.Namespace.ABSTRACT));
            // The provider handles clients serially. Allow a preceding slow
            // client to finish while remaining inside the helper's 5 s limit.
            socket.setSoTimeout(2000);
            if (socket.getPeerCredentials().getUid() != 0) throw new Unavailable("UNTRUSTED");
            java.io.DataOutputStream out = new java.io.DataOutputStream(socket.getOutputStream());
            out.writeInt(0x49413531);
            out.writeByte(0);
            out.flush();
            java.io.DataInputStream in = new java.io.DataInputStream(socket.getInputStream());
            return readProjectionRecord(in, android.os.SystemClock.elapsedRealtime(), requested);
        } catch (Unavailable failure) {
            throw failure;
        } catch (java.net.SocketTimeoutException failure) {
            throw new Unavailable("AP_PROVIDER_TIMEOUT");
        } catch (SecurityException failure) {
            throw new Unavailable("UNTRUSTED");
        } catch (Exception failure) {
            throw new Unavailable("AP_PROVIDER_UNAVAILABLE");
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    static WifiInfo readProjectionRecord(java.io.DataInputStream in, long now) throws Exception {
        return readProjectionRecord(in, now, null);
    }

    static WifiInfo readProjectionRecord(java.io.DataInputStream in, long now, String requested) throws Exception {
            if (in.readInt() != 0x49413531) throw new Unavailable("INVALID");
            String generation = in.readUTF();
            long observed = in.readLong();
            boolean ready = in.readBoolean();
            String iface = in.readUTF();
            int ifindex = in.readInt();
            String ip = in.readUTF();
            String bssid = in.readUTF();
            String ssid = in.readUTF();
            String password = in.readUTF();
            int frequency = in.readInt();
            if (!ready) throw new Unavailable("AP_NOT_READY");
            if (observed > now || now - observed > 4000) throw new Unavailable("AP_STALE");
            if ((requested != null && !requested.equals(iface)) || ifindex <= 0
                    || !generation.matches("[a-zA-Z0-9-]{1,80}")
                    || !(iface.equals("wlan0") || iface.matches("rtwlan[0-9]{1,3}"))
                    || !ip.equals("192.168.43.1")
                    || !bssid.matches("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}")
                    || frequency != 5180) throw new Unavailable("AP_IDENTITY");
            return parse("AP_SSID=" + ssid + "\nAP_PASS=" + password + "\n");
    }

    private static String boundedFile(String path, int limit) throws Exception {
        File f=new File(path);
        // sysfs reports a page-sized length even for a short address attribute.
        // Enforce the limit on bytes actually read, as the loop below does.
        if (!f.getCanonicalFile().equals(f.getAbsoluteFile()) || !f.isFile())
            throw new java.io.IOException("invalid file");
        FileInputStream in=new FileInputStream(f);
        try {
            ByteArrayOutputStream out=new ByteArrayOutputStream(); byte[] b=new byte[512]; int n;
            while ((n=in.read(b))!=-1) { if(out.size()+n>limit)throw new java.io.IOException("file too large"); out.write(b,0,n); }
            return out.toString("UTF-8");
        } finally { in.close(); }
    }

    private static java.util.Map<String,String> pairs(String data) throws java.io.IOException {
        java.util.Map<String,String> out=new java.util.HashMap<String,String>();
        for(String line:data.split("\\n")) {
            int p=line.indexOf('='); if(p<=0)continue;
            String key=line.substring(0,p), value=line.substring(p+1).trim();
            if(out.put(key,value)!=null)throw new java.io.IOException("duplicate record");
        }
        return out;
    }

    private static String externalControl(String iface,String request) throws Exception {
        return hostapdControl("/data/misc/wifi/neev_usb_wifi/ctrl/" + iface, request);
    }

    private static String hostapdControl(String path, String request) throws Exception {
        android.net.LocalSocket socket=new android.net.LocalSocket(android.net.LocalSocket.SOCKET_DGRAM);
        try {
            socket.bind(new android.net.LocalSocketAddress("neev-adb-wifi-"+java.util.UUID.randomUUID(),android.net.LocalSocketAddress.Namespace.ABSTRACT));
            socket.setSoTimeout(600);
            socket.connect(new android.net.LocalSocketAddress(path,android.net.LocalSocketAddress.Namespace.FILESYSTEM));
            socket.getOutputStream().write(request.getBytes("US-ASCII"));
            byte[] bytes=new byte[LIMIT];int n=socket.getInputStream().read(bytes);
            if(n<=0||n==bytes.length)throw new java.io.IOException("invalid response");
            return new String(bytes,0,n,"UTF-8");
        } finally { try { socket.close(); } catch(Exception ignored) {} }
    }

    /** The AP gateway: Korea Projection's, or the USB Wi-Fi dongle package's (the stock AP's address). */
    static final java.util.List<String> AP_ADDRESSES = Arrays.asList("192.168.43.1", "192.168.0.1");
    /** hostapd configs of the AP services read here: Korea Projection's, and blackr.wifi.dongle's direct AP. */
    static final String[] KOREA_CONFIGS = { "/data/misc/wifi/hostapd-kp.conf", "/data/misc/wifi/hostapd-dongle.conf" };
    /** the config the one running AP hostapd uses (set by koreaHostapdProcess) */
    private static String KOREA_CONFIG = KOREA_CONFIGS[0];
    private static final String KOREA_CONTROL = "/data/misc/wifi/hostapd/wlan0";

    /** Read the configuration of the running Korea Projection AP, without changing it. */
    private static WifiInfo readKoreaProjectionAp() throws Unavailable {
        WifiInfo info = null;
        try {
            if (!koreaProjectionInstalled() || !hasGateway("wlan0")) throw new Unavailable("AP_NOT_READY");
            String process = koreaHostapdProcess();
            if (process == null) throw new Unavailable("AP_NOT_READY");
            String configText = readKoreaConfig();
            java.util.Map<String,String> config = pairs(configText);
            java.util.Map<String,String> status = pairs(hostapdControl(KOREA_CONTROL, "STATUS"));
            java.util.Map<String,String> active = pairs(hostapdControl(KOREA_CONTROL, "GET_CONFIG"));
            info = verifyKoreaRecords(config, status, active);
            String bssid = status.get("bssid[0]");
            if (bssid == null) bssid = active.get("bssid");
            File mac = new File("/sys/class/net/wlan0/address").getCanonicalFile();
            if (bssid == null || !mac.getPath().startsWith("/sys/devices/")
                    || !boundedFile(mac.getPath(), 256).trim().equalsIgnoreCase(bssid)
                    || !hasGateway("wlan0") || !process.equals(koreaHostapdProcess())
                    || !configText.equals(readKoreaConfig())) throw new Unavailable("AP_IDENTITY");
            WifiInfo result = info;
            info = null;
            return result;
        } catch (Unavailable unavailable) { throw unavailable; }
          catch (Exception unavailable) { throw new Unavailable("AP_NOT_READY"); }
        finally { if (info != null) info.clear(); }
    }

    /** Korea Projection itself, or the NEEV dongle package built from its AP service (same hostapd paths). */
    static final String[] KOREA_PACKAGES = {
        "/data/nemesis/apps/korea.projection/NEMESIS.data",
        "/data/nemesis/apps/neev.dongle.projection/NEMESIS.data",
        "/data/nemesis/apps/blackr.wifi.dongle/NEMESIS.data" };

    static boolean koreaProjectionInstalled() {
        for (String marker : KOREA_PACKAGES) if (new File(marker).isFile()) return true;
        return false;
    }

    private static String readKoreaConfig() throws Exception {
        String path = KOREA_CONFIG;
        File file = new File(path);
        if (!file.getCanonicalPath().equals(path) || !file.isFile()
                || file.length() <= 0 || file.length() > LIMIT) throw new java.io.IOException("invalid config");
        FileInputStream input = new FileInputStream(file);
        try {
            Class<?> libcore = Class.forName("libcore.io.Libcore");
            Class<?> os = Class.forName("libcore.io.Os");
            Object instance = libcore.getField("os").get(null);
            Object stat = os.getMethod("fstat", FileDescriptor.class).invoke(instance, input.getFD());
            verifyKoreaOwnership(stat.getClass().getField("st_uid").getInt(stat),
                    stat.getClass().getField("st_gid").getInt(stat),
                    stat.getClass().getField("st_mode").getInt(stat));
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            byte[] chunk = new byte[512];
            int count;
            while ((count = input.read(chunk)) != -1) {
                if (data.size() + count > LIMIT) throw new java.io.IOException("config too large");
                data.write(chunk, 0, count);
            }
            return data.toString("UTF-8");
        } finally { input.close(); }
    }

    static void verifyKoreaOwnership(int uid, int gid, int mode) throws Unavailable {
        if ((uid != 0 && uid != 1000) || (gid != 0 && gid != 1010)
                || (mode & 0170000) != 0100000 || (mode & 0002) != 0)
            throw new Unavailable("UNTRUSTED");
    }

    private static String koreaHostapdProcess() throws Exception {
        File[] processes = new File("/proc").listFiles();
        if (processes == null) return null;
        String match = null;
        for (File process : processes) {
            String pid = process.getName();
            if (!pid.matches("[1-9][0-9]{0,8}")) continue;
            try {
                String executable = new File(process, "exe").getCanonicalPath();
                if (!"/system/bin/hostapd".equals(executable)) continue;
                String command = boundedFile(new File(process, "cmdline").getPath(), LIMIT);
                String config = koreaHostapdConfig(command);
                if (config == null) continue;
                if (match != null) return null;
                match = pid + ":" + command;
                KOREA_CONFIG = config;
            } catch (Exception gone) { /* Process exited or is not readable. */ }
        }
        return match;
    }

    static boolean koreaHostapdCommand(String command) { return koreaHostapdConfig(command) != null; }

    /** the known AP config a hostapd command line runs with, or null */
    static String koreaHostapdConfig(String command) {
        if (command == null) return null;
        String[] args = command.split("\\u0000");
        if (args.length < 2 || !("hostapd".equals(args[0]) || "/system/bin/hostapd".equals(args[0])))
            return null;
        for (int i = 1; i < args.length; i++) for (String c : KOREA_CONFIGS) if (c.equals(args[i])) return c;
        return null;
    }

    static WifiInfo verifyKoreaRecords(java.util.Map<String,String> config,
            java.util.Map<String,String> status, java.util.Map<String,String> active) throws Unavailable {
        String channel = config.get("channel");
        boolean band24 = "6".equals(channel) && "g".equals(config.get("hw_mode"));
        if (!"wlan0".equals(config.get("interface")) || !"nl80211".equals(config.get("driver"))
                || !("a".equals(config.get("hw_mode")) || band24) || !"2".equals(config.get("wpa"))
                || !"WPA-PSK".equals(config.get("wpa_key_mgmt"))
                || !"CCMP".equals(config.get("rsn_pairwise")) || !"ENABLED".equals(status.get("state"))
                || !("36".equals(channel) || "44".equals(channel) || "149".equals(channel) || "157".equals(channel) || band24)
                || !String.valueOf(band24 ? 2437 : 5000 + 5 * Integer.parseInt(channel)).equals(status.get("freq"))
                || !"2".equals(active.get("wpa")) || !"WPA-PSK".equals(active.get("key_mgmt"))
                || !"CCMP".equals(active.get("rsn_pairwise_cipher"))) throw new Unavailable("AP_NOT_READY");
        String ssid = config.get("ssid"), password = config.get("wpa_passphrase");
        if (ssid == null || !ssid.equals(active.get("ssid"))) throw new Unavailable("AP_IDENTITY");
        return fromBuiltInConfig(ssid, password);
    }

    static void verifyOwnRecords(WifiInfo info, java.util.Map<String,String> conf,
            java.util.Map<String,String> status, java.util.Map<String,String> active) throws Unavailable {
        String iface=conf.get("interface"),secret=info.passwordLabel(true);
        if(iface==null || !(iface.equals("wlan0") || iface.matches("rtwlan[0-9]{1,3}")) || !"ENABLED".equals(status.get("state"))
                || !"5180".equals(status.get("freq")) || !"2".equals(active.get("wpa"))
                || !"WPA-PSK".equals(active.get("key_mgmt")) || !"CCMP".equals(active.get("rsn_pairwise_cipher")))
            throw new Unavailable("AP_NOT_READY");
        if(!info.ssid.equals(conf.get("ssid")) || !info.ssid.equals(active.get("ssid"))
                || !secret.equals(conf.get("wpa_passphrase"))
                || (active.containsKey("passphrase") && !secret.equals(active.get("passphrase"))))
            throw new Unavailable("AP_IDENTITY");
        if(active.containsKey("psk")) {
            String psk=active.get("psk");
            if(psk==null || !psk.matches("(?i)[0-9a-f]{64}"))throw new Unavailable("AP_IDENTITY");
            javax.crypto.spec.PBEKeySpec spec=new javax.crypto.spec.PBEKeySpec(secret.toCharArray(),info.ssid.getBytes(java.nio.charset.Charset.forName("UTF-8")),4096,256);
            byte[] actual=null, expected=new byte[32];
            try {
                actual=javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded();
                for(int i=0;i<32;i++)expected[i]=(byte)Integer.parseInt(psk.substring(i*2,i*2+2),16);
                if(!java.security.MessageDigest.isEqual(actual,expected))throw new Unavailable("AP_IDENTITY");
            } catch(Unavailable failure) { throw failure; }
              catch(Exception failure) { throw new Unavailable("AP_IDENTITY"); }
            finally { spec.clearPassword(); if(actual!=null)Arrays.fill(actual,(byte)0);Arrays.fill(expected,(byte)0); }
        }
        // If hostapd omits its active password, accept the verified config only
        // for the documented WPS-disabled case used by the bundled service.
        if(!active.containsKey("passphrase") && !active.containsKey("psk") && !"disabled".equals(active.get("wps_state")))
            throw new Unavailable("AP_IDENTITY");
    }

    private static final String AP_TMP="/data/local/tmp/neev_usb_wifi/";
    private static final String AP_WORK="/data/misc/wifi/neev_usb_wifi/";

    private static String[] externalWorkers(String iface) throws Exception {
        if (iface == null || !(iface.equals("wlan0") || iface.matches("rtwlan[0-9]{1,3}")))
            throw new Unavailable("AP_IDENTITY");
        String host = boundedFile(AP_TMP+"hostapd.pid",32).trim();
        String dhcp = boundedFile(AP_TMP+"dnsmasq.pid",32).trim();
        if (!host.matches("[1-9][0-9]{0,8}") || !dhcp.matches("[1-9][0-9]{0,8}"))
            throw new Unavailable("AP_NOT_READY");
        String cmd = boundedFile("/proc/"+host+"/cmdline",8192);
        String dhcpCmd = boundedFile("/proc/"+dhcp+"/cmdline",8192);
        if (!cmd.startsWith(AP_TMP+"hostapd_usb\u0000") || !cmd.contains("\u0000"+AP_WORK+"hostapd.conf\u0000")
                || !dhcpCmd.startsWith("/system/bin/dnsmasq\u0000") || !dhcpCmd.contains("\u0000--interface="+iface+"\u0000"))
            throw new Unavailable("AP_IDENTITY");
        return new String[]{host,dhcp};
    }

    /** Confirm the projection service owns the live AP before using its stored credentials. */
    private static WifiInfo readExternalAp(String requested) throws Unavailable {
        WifiInfo info=null;
        try {
            File config=new File("/data/nemesis/neev-usb-wifi/config/hotspot.conf");
            info=read(config,new AndroidOwnership());
            String configText=boundedFile(AP_WORK+"hostapd.conf",8192);
            java.util.Map<String,String> conf=pairs(configText);
            String iface=conf.get("interface");
            if (requested != null && !requested.equals(iface)) throw new Unavailable("AP_IDENTITY");
            String[] workers=externalWorkers(iface);
            java.util.Map<String,String> active=pairs(externalControl(iface,"GET_CONFIG"));
            verifyOwnRecords(info,conf,pairs(externalControl(iface,"STATUS")),active);
            File macFile=new File("/sys/class/net/"+iface+"/address").getCanonicalFile();
            if(!macFile.getPath().startsWith("/sys/devices/") || !boundedFile(macFile.getPath(),256).trim().equalsIgnoreCase(active.get("bssid")))
                throw new Unavailable("AP_IDENTITY");
            if (!hasGateway(iface) || !Arrays.equals(workers,externalWorkers(iface))
                    || !configText.equals(boundedFile(AP_WORK+"hostapd.conf",8192)))throw new Unavailable("AP_NOT_READY");
            WifiInfo result=info;info=null;return result;
        } catch(Unavailable failure) { throw failure; }
          catch(java.net.SocketTimeoutException failure) { throw new Unavailable("AP_PROVIDER_TIMEOUT"); }
          catch(Exception failure) { throw new Unavailable("AP_NOT_READY"); }
        finally { if(info!=null)info.clear(); }
    }

    // Package-private seam permits host regression tests with disposable files.
    static WifiInfo read(File file, Ownership owner) throws Unavailable {
        try {
            if (!file.getAbsolutePath().equals(file.getCanonicalPath())) {
                throw new Unavailable("UNTRUSTED");
            }
            if (!file.exists()) throw new Unavailable("MISSING");
            if (!file.isFile() || file.length() <= 0 || file.length() > LIMIT) {
                throw new Unavailable("INVALID");
            }
            FileInputStream input = new FileInputStream(file);
            try {
                owner.verify(input);
                if (!file.getAbsolutePath().equals(file.getCanonicalPath())) {
                    throw new Unavailable("UNTRUSTED");
                }
                ByteArrayOutputStream data = new ByteArrayOutputStream();
                byte[] part = new byte[512];
                int n;
                try {
                    while ((n = input.read(part)) != -1) {
                        if (data.size() + n > LIMIT) throw new Unavailable("INVALID");
                        data.write(part, 0, n);
                    }
                    return parse(data.toString("US-ASCII"));
                } finally { Arrays.fill(part, (byte) 0); }
            } finally { input.close(); }
        } catch (Unavailable unavailable) {
            throw unavailable;
        } catch (Exception unavailable) {
            // Do not retain a cause: no config values or filesystem details may
            // reach the generic UI exception logger.
            throw new Unavailable("READ_FAILED");
        }
    }

    static WifiInfo parse(String config) throws Unavailable {
        return parse(config, false);
    }

    private static WifiInfo parse(String config, boolean liveSsid) throws Unavailable {
        if (config.length() > LIMIT) throw new Unavailable("INVALID");
        String ssid = null, password = null;
        for (String raw : config.split("\n", -1)) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (line.startsWith("AP_SSID=")) {
                if (ssid != null) throw new Unavailable("INVALID");
                ssid = line.substring(8);
            } else if (line.startsWith("AP_PASS=")) {
                if (password != null) throw new Unavailable("INVALID");
                password = line.substring(8);
            }
        }
        if (ssid == null || !(liveSsid ? ssid.matches("[ -~]{1,32}") : ssid.matches("Hyundai_[0-9]{6}")) || password == null
            || !password.matches("[ -~]{8,63}")) throw new Unavailable("INVALID");
        return new WifiInfo(ssid, password);
    }

    String passwordLabel(boolean revealed) {
        if (password == null) return "";
        return revealed ? new String(password) : "••••••••••••";
    }

    void clear() {
        if (password != null) Arrays.fill(password, '\0');
        password = null;
    }
}
