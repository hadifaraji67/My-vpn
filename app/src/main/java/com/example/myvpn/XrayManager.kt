package com.example.myvpn

import android.content.Context
import java.io.File
import java.util.concurrent.TimeUnit

object XrayManager {
    @Volatile
    private var process: Process? = null

    @Volatile
    var isRunning: Boolean = false
        private set

    private fun ensureGeoAssets(context: Context) {
        val geoip = File(context.filesDir, "geoip.dat")
        if (!geoip.exists() || geoip.length() < 1000) {
            try {
                context.assets.open("geoip.dat").use { input ->
                    geoip.outputStream().use { output -> input.copyTo(output) }
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun start(
        context: Context,
        configJson: String,
        onResult: (Boolean, String) -> Unit,
        onLog: (String) -> Unit
    ) {
        try {
            if (isRunning) {
                onResult(true, "هسته از قبل روشن است")
                return
            }
            ensureGeoAssets(context)

            val bin = File(context.applicationInfo.nativeLibraryDir, "libxray.so")
            if (!bin.exists()) {
                onResult(false, "فایل هسته Xray پیدا نشد: ${bin.absolutePath}")
                return
            }

            val cfgFile = File(context.filesDir, "xray_config.json")
            cfgFile.writeText(configJson)

            Thread {
                try {
                    val pb = ProcessBuilder(bin.absolutePath, "run", "-c", cfgFile.absolutePath)
                    pb.redirectErrorStream(true)
                    pb.environment()["XRAY_LOCATION_ASSET"] = context.filesDir.absolutePath
                    val p = pb.start()
                    process = p

                    val logBuffer = StringBuilder()
                    val readerThread = Thread {
                        try {
                            p.inputStream.bufferedReader().use { reader ->
                                var line: String?
                                while (reader.readLine().also { line = it } != null) {
                                    if (logBuffer.length < 8000) {
                                        logBuffer.append(line).append('\n')
                                    }
                                    onLog(line ?: "")
                                }
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    readerThread.start()

                    val exited = p.waitFor(1, TimeUnit.SECONDS)
                    if (exited) {
                        val code = p.exitValue()
                        isRunning = false
                        process = null
                        onResult(false, "هسته بلافاصله بسته شد (کد $code)\n${logBuffer.takeLast(800)}")
                    } else {
                        isRunning = true
                        // Keep the process state synchronized after the initial
                        // one-second startup probe. Previously a later crash left
                        // isRunning=true indefinitely and prevented clean restarts.
                        Thread {
                            try {
                                val exitCode = p.waitFor()
                                if (process === p) {
                                    isRunning = false
                                    process = null
                                    onLog("[Xray] Process exited unexpectedly with code $exitCode")
                                }
                            } catch (t: InterruptedException) {
                                Thread.currentThread().interrupt()
                            } catch (t: Throwable) {
                                onLog("[Xray] Process monitor error: ${t.javaClass.simpleName}: ${t.message}")
                            }
                        }.apply { isDaemon = true; name = "XrayProcessMonitor"; start() }
                        onResult(true, "هسته Xray روی SOCKS5 127.0.0.1:10808 گوش می‌دهد")
                    }
                } catch (e: Throwable) {
                    isRunning = false
                    onResult(false, "خطا در اجرای هسته: ${e.message}")
                }
            }.start()
        } catch (e: Throwable) {
            isRunning = false
            onResult(false, e.message ?: "خطای ناشناخته")
        }
    }

    fun stop() {
        try {
            process?.destroy()
        } catch (_: Throwable) {
        }
        process = null
        isRunning = false
    }
}
