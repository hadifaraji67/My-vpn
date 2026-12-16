package com.example.myvpn;

import libv2ray.CoreController;
import libv2ray.Libv2ray;
import libv2ray.V2RayPoint;

public class CoreWrapper {
    private static V2RayPoint currentPoint;
    private static CoreController controller;

    public static V2RayPoint startCore(String configJson) {
        controller = Libv2ray.newCoreController(new CoreController.StdIQ() {
            @Override
            public boolean getIsRunning() {
                return currentPoint != null && currentPoint.isRunning();
            }

            @Override
            public V2RayPoint[] getV2rayPoints() {
                if (currentPoint == null) return new V2RayPoint[0];
                return new V2RayPoint[]{ currentPoint };
            }
        });

        currentPoint = Libv2ray.newV2RayPoint(controller, configJson);
        currentPoint.setDomainName("localhost");
        Libv2ray.runLoop(currentPoint, true);
        return currentPoint;
    }

    public static void stopCore() {
        try {
            if (currentPoint != null) {
                Libv2ray.stopLoop(currentPoint);
            }
        } catch (Exception ignored) {}

        try {
            if (controller != null) {
                controller.shutdown();
            }
        } catch (Exception ignored) {}

        currentPoint = null;
        controller = null;
    }
}
