package com.example.myvpn;

import libv2ray.CoreController;
import libv2ray.Libv2ray;
import libv2ray.V2RayPoint;

public class CoreWrapper {
    public static CoreController createController(final V2RayPoint[] holder) {
        return Libv2ray.newCoreController(new CoreController.StdIQ() {
            @Override
            public boolean getIsRunning() {
                return holder[0] != null && holder[0].isRunning;
            }

            @Override
            public V2RayPoint[] getV2rayPoints() {
                if (holder[0] == null) return new V2RayPoint[0];
                return new V2RayPoint[]{ holder[0] };
            }
        });
    }

    public static V2RayPoint createPoint(CoreController controller, String configJson) {
        V2RayPoint point = Libv2ray.newV2RayPoint(controller, configJson);
        point.domainName = "localhost";
        return point;
    }

    public static void runPoint(V2RayPoint point) {
        Libv2ray.runLoop(point, true);
    }

    public static void stopPoint(V2RayPoint point) {
        if (point != null) {
            Libv2ray.stopLoop(point);
        }
    }
}
