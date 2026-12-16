package com.example.myvpn

import android.content.Context
import java.io.File

object XrayManager {
    @Volatile
    private var process: Process? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    private fun copyAssetIfExists(context: Context, name: String, dest: File) {
        try {
            if (dest.exists() && dest.length() > 0) return
            context.assets.open(name).use { input ->
                dest.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        } catch (_: Exception) {
        }
    }

    fun start(context: Context, configJson: String, onResult: (Boolean, String) -> Unit) {
        try {
            if (isRunning) {
                onResult(true, "هسته از قبل روشن است")
                return
            }
            val bin = File(context.applicationInfo.nativeLibraryDir, "libxray.so")
            if (!bin.exists()) {
                onResult(false, "فایل هسته Xray پیدا نشد: ${bin.absolutePath}")
                return
            }

            val cfgFile = File(context.filesDir, "xray_config.json")
            cfgFile.writeText(configJson)

            copyAssetIfExists(context, "geoip.dat", File(context.filesDir, "geoip.dat"))
            copyAssetIfExists(context, "geosite.dat", File(context.filesDir, "geosite.dat"))

            Thread {
                try {
                    val pb = ProcessBuilder(bin.absolutePath, "run", "-c", cfgFile.absolutePath)
                    pb.redirectErrorStream(true)
                    pb.environment()["XRAY_LOCATION_ASSET"] = context.filesDir.absolutePath
                    val p = pb.start()
                    process = p
                    isRunning = true
                    onResult(true, "هسته Xray روشن شد روی SOCKS5 127.0.0.1:10808")

                    p.inputStream.bufferedReader().use { reader ->
                        var line: String?
                        while (reader.readLine().also { line = it } != null) {
                            // لاگ‌ها برای جلوگیری از پر شدن بافر خوانده می‌شوند
                        }
                    }
                    isRunning = false
                } catch (e: Exception) {
                    isRunning = false
                    onResult(false, e.message ?: "خطا در اجرای هسته Xray")
                }
            }.start()
        } catch (e: Exception) {
            isRunning = false
            onResult(false, e.message ?: "خطای ناشناخته")
        }
    }

    fun stop() {
        try {
            process?.destroy()
        } catch (_: Exception) {
        }
        process = null
        isRunning = false
    }
}
