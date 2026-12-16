package com.example.myvpn;

import libv2ray.CoreCallbackHandler;
import libv2ray.CoreController;
import libv2ray.Libv2ray;
import libv2ray.V2RayPoint;
import libv2ray.V2RayVPNServiceSupportsSet;

public class CoreWrapper {
    private static V2RayPoint point;
    private static CoreController controller;

    // 1) CoreController 必须用 CoreCallbackHandler 创建，不能传 StdIQ 或 V2RayPoint
    private static CoreCallbackHandler createCoreCallback() {
        return new CoreCallbackHandler() {
            @Override public long startup() { return 0; }
            @Override public long shutdown() { return 0; }
            @Override public long onEmitStatus(long code, String msg) { return 0; }
            @Override public long prepareDomain(String domain) { return 0; }
            @Override public long protectSocket(int socket) { return 0; }
        };
    }

    // 2) newV2RayPoint 的签名是 (V2RayVPNServiceSupportsSet, boolean)，不是 (CoreController, String)
    private static V2RayVPNServiceSupportsSet createV2RayCallback() {
        return new V2RayVPNServiceSupportsSet() {
            @Override public long shutdown() { return 0; }
            @Override public long prepareDomain(String domain) { return 0; }
            @Override public long protectSocket(int socket) { return 0; }
            @Override public long startNative() { return 0; }
            @Override public long onEmitStatus(long code, String msg) { return 0; }
        };
    }

    public static void startCore(String configJson) {
        controller = Libv2ray.newCoreController(createCoreCallback());
        // 关键修正：使用 V2RayVPNServiceSupportsSet + boolean 创建 V2RayPoint
        point = Libv2ray.newV2RayPoint(createV2RayCallback(), true);
        // Java 侧通过方法设置配置与运行参数，而不是通过构造函数传 configJson
        point.setConfigureFileContent(configJson);
        point.setDomainName("localhost");
        Libv2ray.runLoop(point, true);
    }

    public static boolean isRunning() {
        // Java 侧 isRunning 是方法，不是字段
        return point != null && point.isRunning();
    }

    public static void stopCore() {
        try {
            if (point != null) {
                Libv2ray.stopLoop(point);
                point = null;
            }
            if (controller != null) {
                controller.shutdown();
                controller = null;
            }
        } catch (Exception ignored) {}
    }
}
