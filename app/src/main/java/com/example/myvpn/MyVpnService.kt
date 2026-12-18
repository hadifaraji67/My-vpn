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
import hev.htproxy.TProxyService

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
            ACTION_START -> startVpn()
            ACTION_STOP -> stopVpn()
            else -> stopVpn()
        }
        return START_STICKY
    }

    private fun log(msg: String) {
        VpnState.onLog?.invoke(msg)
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

        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(notifId, notification)
        }
    }

    private fun startVpn() {
        startForegroundNotification()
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

            // ۱) مطمئن شویم هسته Xray روشن است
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

            // کمی صبر برای بالا آمدن پورت 10808
            Thread.sleep(900)

            // ۲) ساخت TUN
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
            } catch (e: Exception) {
                log("[VPN] addDisallowedApplication failed: ${e.message}")
            }

            val pfd = builder.establish()
            if (pfd == null) {
                notifyStatus(false, "خطا در ساخت TUN (مجوز VPN داده نشده؟)")
                log("[VPN] establish() returned null")
                stopVpn()
                return
            }
            tunPfd = pfd

            // ۳) نوشتن کانفیگ YAML برای hev-socks5-tunnel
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

            // ۴) شروع تونل TUN -> SOCKS5 با TProxyService
            val ret = TProxyService.start(yamlFile.absolutePath, pfd.fd)
            log("[VPN] TProxyService.start returned $ret")

            if (ret != 0) {
                notifyStatus(false, "خطا در راه‌اندازی hev-socks5-tunnel (کد $ret)")
                stopVpn()
                return
            }

            notifyStatus(true, "متصل ✅")
            log("[VPN] Tunnel started successfully")
        } catch (e: Exception) {
            notifyStatus(false, "خطا: ${e.message}")
            log("[VPN] Exception: ${e.message}")
            stopVpn()
        }
    }

    private fun stopVpn() {
        log("[VPN] Stopping VPN...")
        try {
            tunPfd?.close()
        } catch (_: Exception) {
        }
        tunPfd = null
        XrayManager.stop()
        notifyStatus(false, "خاموش")
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            tunPfd?.close()
        } catch (_: Exception) {
        }
        tunPfd = null
        VpnState.connected = false
    }

    companion object {
        const val ACTION_START = "com.example.myvpn.ACTION_START"
        const val ACTION_STOP = "com.example.myvpn.ACTION_STOP"
    }
}
