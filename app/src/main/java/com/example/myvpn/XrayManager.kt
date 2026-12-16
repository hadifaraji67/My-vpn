package com.example.myvpn

import libv2ray.CoreController
import libv2ray.Libv2ray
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
                onResult(true, "Already running")
                return
            }
            coreController = Libv2ray.newCoreController(object : CoreController.StdIQ {
                override fun getIsRunning(): Boolean = v2rayPoint?.isRunning ?: false
                override fun getV2rayPoints(): Array<V2RayPoint> =
                    v2rayPoint?.let { arrayOf(it) } ?: emptyArray()
            })
            v2rayPoint = Libv2ray.newV2RayPoint(coreController!!, configJson).apply {
                domainName = "localhost"
            }
            Thread {
                try {
                    Libv2ray.runLoop(v2rayPoint!!, true)
                } catch (e: Exception) {
                    isRunning = false
                }
            }.start()
            isRunning = true
            onResult(true, "Started on SOCKS5 127.0.0.1:10808")
        } catch (e: Exception) {
            isRunning = false
            onResult(false, e.message ?: "Unknown error")
        }
    }

    fun stop() {
        try {
            v2rayPoint?.let { Libv2ray.stopLoop(it) }
        } catch (_: Exception) {
        }
        runCatching { coreController?.shutdown() }
        v2rayPoint = null
        coreController = null
        isRunning = false
    }

    val sampleConfig = """
        {
          "log": { "loglevel": "warning" },
          "inbounds": [
            {
              "port": 10808,
              "listen": "127.0.0.1",
              "protocol": "socks",
              "settings": { "udp": true }
            }
          ],
          "outbounds": [
            { "protocol": "freedom", "settings": {} }
          ]
        }
    """.trimIndent()
}
