package com.example.myvpn

object XrayManager {
    @Volatile
    var isRunning: Boolean = false
        private set

    fun start(configJson: String, onResult: (Boolean, String) -> Unit) {
        try {
            if (isRunning) {
                onResult(true, "هسته از قبل روشن است")
                return
            }
            Thread {
                try {
                    CoreWrapper.startCore(configJson)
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
        runCatching { CoreWrapper.stopCore() }
        isRunning = false
    }
}
