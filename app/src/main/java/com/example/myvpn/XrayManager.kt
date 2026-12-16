package com.example.myvpn

import libv2ray.CoreController
import libv2ray.V2RayPoint

object XrayManager {
    private var v2rayPoint: V2RayPoint? = null
    private var coreController: CoreController? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    fun start(configJson: String, onResult: (Boolean, String) -> Unit) {
        try {
            if (isRunning) {
                onResult(true, "هسته از قبل روشن است")
                return
            }
            val holder = arrayOfNulls<V2RayPoint>(1)
            coreController = CoreWrapper.createController(holder as Array<V2RayPoint?>).let { it }
            val point = CoreWrapper.createPoint(coreController!!, configJson)
            holder[0] = point
            v2rayPoint = point

            Thread {
                try {
                    CoreWrapper.runPoint(point)
                } catch (e: Exception) {
                    isRunning = false
                }
            }.start()

            isRunning = true
            onResult(true, "هسته روشن شد روی SOCKS5 127.0.0.1:10808")
        } catch (e: Exception) {
            isRunning = false
            onResult(false, e.message ?: "خطای ناشناخته")
        }
    }

    fun stop() {
        runCatching { v2rayPoint?.let { CoreWrapper.stopPoint(it) } }
        runCatching { coreController?.shutdown() }
        v2rayPoint = null
        coreController = null
        isRunning = false
    }
}
