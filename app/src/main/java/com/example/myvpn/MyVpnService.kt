package com.example.myvpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

object VpnState {
    @Volatile
    var connected: Boolean = false

    @Volatile
    var statusText: String = "خاموش"

    var onLog: ((String) -> Unit)? = null
    var onStatusChanged: ((Boolean, String) -> Unit)? = null
}

class MyVpnService : VpnService() {

    private var tunPfd: ParcelFileDescriptor? = null
    private val channelId = "myvpn_channel"
    private val notifId = 1001

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                // مهم: startForeground باید بلافاصله روی رشته اصلی صدا زده شود
                startForegroundNotification()
                Thread {
                    try {
                        startVpnInternal()
                    } catch (t: Throwable) {
                        log("[VPN] Fatal startVpn: ${t.javaClass.simpleName}: ${t.message}")
                        notifyStatus(false, "خطا: ${t.javaClass.simpleName}: ${t.message}")
                        stopVpn()
                    }
                }.start()
            }
            ACTION_STOP -> stopVpn()
            else -> stopVpn()
        }
        return START_STICKY
    }

    private fun log(msg: String) {
        VpnState.onLog?.invoke(msg)
        try {
            val logFile = File(filesDir, "vpn_debug.log")
            logFile.appendText("${System.currentTimeMillis()} $msg\n")
        } catch (_: Throwable) {}
    }

    private fun notifyStatus(connected: Boolean, text: String) {
        VpnState.connected = connected
        VpnState.statusText = text
        VpnState.onStatusChanged?.invoke(connected, text)
    }

    private fun startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(channelId) == null) {
                val ch = NotificationChannel(
                    channelId,
                    "MyVPN",
                    NotificationManager.IMPORTANCE_LOW
                )
                nm.createNotificationChannel(ch)
            }
        }

        val stopIntent = Intent(this, MyVpnService::class.java).apply {
            action = ACTION_STOP
        }
        val pi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("MyVPN متصل است")
            .setContentText("ترافیک از تونل Xray عبور می‌کند")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .addAction(0, "قطع VPN", pi)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(notifId, notification)
            }
        } catch (t: Throwable) {
            log("[VPN] startForeground threw: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun startVpnInternal() {
        notifyStatus(false, "در حال اتصال...")
        log("[VPN] Starting VPN service...")

        try {
            val cfgFile = File(filesDir, "xray_config.json")
            if (!cfgFile.exists()) {
                notifyStatus(false, "خطا: کانفیگ Xray پیدا نشد")
                log("[VPN] xray_config.json missing")
                stopVpn()
                return
            }
            val configJson = cfgFile.readText()

            if (!XrayManager.isRunning) {
                XrayManager.start(
                    context = this,
                    configJson = configJson,
                    onResult = { ok, msg ->
                        log("[VPN] Xray start -> ok=$ok msg=$msg")
                    },
                    onLog = { line ->
                        log(line)
                    }
                )
            }

            // انتظار هوشمندانه تا باز شدن پورت 10808 (حداکثر ~۳ ثانیه)
            var portReady = false
            for (i in 0 until 20) {
                try {
                    Socket().use { s ->
                        s.connect(InetSocketAddress("127.0.0.1", 10808), 150)
                    }
                    portReady = true
                    break
                } catch (_: Throwable) {
                    Thread.sleep(150)
                }
            }
            log("[VPN] Xray port 10808 ready=$portReady")

            log("[VPN] Creating TUN...")
            tunPfd?.let {
                runCatching { it.close() }
                tunPfd = null
            }

            val builder = Builder()
                .setSession("MyVPN")
                .setMtu(1500)
                .addAddress("10.0.0.2", 32)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")

            try {
                builder.addDisallowedApplication(packageName)
            } catch (t: Throwable) {
                log("[VPN] addDisallowedApplication failed: ${t.message}")
            }

            val pfd = builder.establish()
            if (pfd == null) {
                notifyStatus(false, "خطا در ساخت TUN (مجوز VPN داده نشده؟)")
                log("[VPN] establish() returned null")
                stopVpn()
                return
            }
            tunPfd = pfd
            log("[VPN] TUN established, fd=${pfd.fd}")

            val yamlFile = File(filesDir, "hev_config.yaml")
            yamlFile.writeText(
                """
                tunnel:
                  mtu: 1500
                socks5:
                  port: 10808
                  address: 127.0.0.1
                  udp: 'udp'
                misc:
                  task-stack-size: 20480
                  connect-timeout: 5000
                  read-write-timeout: 60000
                  log-file: off
                  log-level: warn
                """.trimIndent()
            )

            log("[VPN] Starting HevBridge tunnel...")
            val ret = try {
                HevBridge.startTunnel(pfd.fd, yamlFile.absolutePath)
            } catch (t: Throwable) {
                log("[VPN] HevBridge throwable: ${t.javaClass.simpleName}: ${t.message}")
                notifyStatus(false, "خطا در HevBridge: ${t.javaClass.simpleName}: ${t.message}")
                stopVpn()
                return
            }
            log("[VPN] HevBridge.startTunnel returned $ret")

            if (ret != 0) {
                notifyStatus(false, "خطا در راه‌اندازی hev-socks5-tunnel (کد $ret)")
                stopVpn()
                return
            }

            notifyStatus(true, "متصل ✅")
            log("[VPN] Tunnel started successfully")
        } catch (t: Throwable) {
            notifyStatus(false, "خطا: ${t.javaClass.simpleName}: ${t.message}")
            log("[VPN] Throwable: ${t.javaClass.simpleName}: ${t.message}")
            stopVpn()
        }
    }

    private fun stopVpn() {
        log("[VPN] Stopping VPN...")
        try {
            tunPfd?.close()
        } catch (_: Throwable) {
        }
        tunPfd = null
        XrayManager.stop()
        notifyStatus(false, "خاموش")
        try { stopForeground(true) } catch (_: Throwable) {}
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            tunPfd?.close()
        } catch (_: Throwable) {
        }
        tunPfd = null
        VpnState.connected = false
    }

    companion object {
        const val ACTION_START = "com.example.myvpn.ACTION_START"
        const val ACTION_STOP = "com.example.myvpn.ACTION_STOP"
    }
}
