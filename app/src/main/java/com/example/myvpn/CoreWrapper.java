package com.example.myvpn;

import libv2ray.CoreCallbackHandler;
import libv2ray.CoreController;
import libv2ray.Libv2ray;
import libv2ray.V2RayPoint;

public class CoreWrapper {
    private static V2RayPoint point;

    public static void startCore(String configJson) {
        CoreController controller = Libv2ray.newCoreController(new CoreCallbackHandler() {
            @Override
            public long startup() { return 0; }

            @Override
            public long shutdown() { return 0; }

            @Override
            public long onEmitStatus(long code, String msg) { return 0; }

            @Override
            public long prepareDomain(String domain) { return 0; }

            @Override
            public long protectSocket(int socket) { return 0; }
        });

        point = Libv2ray.newV2RayPoint(controller, configJson);
        point.domainName = "localhost";
        Libv2ray.runLoop(point, true);
    }

    public static void stopCore() {
        try {
            if (point != null) {
                Libv2ray.stopLoop(point);
                point = null;
            }
        } catch (Exception ignored) {}
    }
}
