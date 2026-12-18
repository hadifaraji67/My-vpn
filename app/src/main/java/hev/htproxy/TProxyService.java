package hev.htproxy;

public class TProxyService {
    static {
        System.loadLibrary("hev-socks5-tunnel");
    }

    private static native int native_start_service(String configPath, int tunFd);

    public static int start(String configPath, int tunFd) {
        return native_start_service(configPath, tunFd);
    }
}
