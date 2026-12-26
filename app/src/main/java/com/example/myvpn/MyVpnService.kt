package com.example.myvpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import org.json.JSONObject

object VpnState {
    @Volatile var connected: Boolean = false
    @Volatile var statusText: String = "خاموش"
    @Volatile var currentNodeInfo: String = "اتصال هوشمند"
    @Volatile var currentInput: String? = null
    @Volatile var currentNodeIndex: Int = 0
    @Volatile var currentFragmentProfile: String = "normal"
    @Volatile var totalNodes: Int = 1
    @Volatile var lastManualNodeSelectionAtMs: Long = 0L

    var onLog: ((String) -> Unit)? = null
    var onStatusChanged: ((Boolean, String) -> Unit)? = null
}

class MyVpnService : VpnService() {

    private var tunPfd: ParcelFileDescriptor? = null
    private val channelId = "myvpn_channel"
    private val notifId = 1001

    private var watchdogThread: Thread? = null
    @Volatile private var watchdogRunning = false
    private val failoverLock = Any()
    private val lifecycleExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MyVPN-Lifecycle").apply { isDaemon = true }
    }
    @Volatile private var isFailoverInProgress = false

    private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var netSeen = false
    @Volatile private var lastDefaultNetworkHandle: Long? = null
    @Volatile private var networkRestartInProgress = false
    @Volatile private var lastNetRestartAtMs = -60_000L
    @Volatile private var hevMonitorRunning = false
    private var hevLogFile: File? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            // ACTION_START از برنامه؛ SERVICE_INTERFACE وقتی است که خود اندروید (Always-on VPN) سرویس را بالا می‌آورد
            ACTION_START, VpnService.SERVICE_INTERFACE -> handleStart(intent?.action)
            ACTION_STOP -> lifecycleExecutor.execute { stopVpn() }
            ACTION_SWITCH -> {
                startForegroundNotification()
                lifecycleExecutor.execute { switchNode(manual = true) }
            }
            else -> lifecycleExecutor.execute { stopVpn() }
        }
        return START_STICKY
    }

    private fun handleStart(action: String?) {
        startForegroundNotification()
        if (action == VpnService.SERVICE_INTERFACE) {
            log("[VPN] Started by Android (Always-on VPN)")
        }
        lifecycleExecutor.execute {
            try {
                synchronized(failoverLock) {
                    if (VpnState.connected) {
                        log("[VPN] Duplicate start ignored: VPN is already connected")
                    } else {
                        startVpnInternal()
                    }
                }
            } catch (t: Throwable) {
                log("[VPN] Fatal startVpn: ${t.javaClass.simpleName}: ${t.message}")
                notifyStatus(false, "خطا: ${t.javaClass.simpleName}: ${t.message}")
                stopVpn()
            }
        }
    }

    private fun log(msg: String) {
        VpnState.onLog?.invoke(msg)
        try {
            File(filesDir, "vpn_debug.log").appendText("${System.currentTimeMillis()} $msg\n")
        } catch (_: Throwable) {}
    }

    private fun notifyStatus(connected: Boolean, text: String) {
        VpnState.connected = connected
        VpnState.statusText = text
        VpnState.onStatusChanged?.invoke(connected, text)
        try {
            android.service.quicksettings.TileService.requestListeningState(
                this, android.content.ComponentName(this, VpnTileService::class.java)
            )
        } catch (_: Throwable) {}
    }

    private fun startForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(channelId) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(channelId, "MyVPN", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, MyVpnService::class.java).apply { action = ACTION_STOP }, flags
        )
        val switchPi = PendingIntent.getService(
            this, 2, Intent(this, MyVpnService::class.java).apply { action = ACTION_SWITCH }, flags
        )
        val openPi = PendingIntent.getActivity(
            this, 3, Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }, flags
        )
        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("MyVPN")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(0, "Disconnect", stopPi)
            .addAction(0, "تغییر کانفیگ", switchPi)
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
            // Resolve the proxy server hostname on Android's current physical network
            // before the VPN/TUN becomes the default route. Pinning only the outbound
            // address prevents Xray's bootstrap DNS from depending on a broken
            // localhost/DoH resolver; TLS/Reality serverName remains unchanged.
            val configJson = resolveProxyBootstrapAddress(cfgFile.readText())
            cfgFile.writeText(configJson)

            if (!XrayManager.isRunning) {
                XrayManager.start(this, configJson, { ok, msg ->
                    log("[VPN] Xray start -> ok=$ok msg=$msg")
                }, { line -> log(line) })
            }

            var portReady = false
            for (i in 0 until 80) {
                try {
                    Socket().use { s -> s.connect(InetSocketAddress("127.0.0.1", 10808), 150) }
                    portReady = true
                    break
                } catch (_: Throwable) {
                    Thread.sleep(150)
                }
            }
            log("[VPN] Xray port 10808 ready=$portReady")
            if (!portReady) {
                notifyStatus(false, "خطا: هسته Xray اجرا نشد (لاگ را کپی کنید)")
                log("[VPN] Xray is not listening on 10808, aborting")
                stopVpn()
                return
            }

            tunPfd?.let { runCatching { it.close() } ; tunPfd = null }

            val builder = Builder()
                .setSession("MyVPN")
                .setMtu(1500)
                .addAddress("10.0.0.2", 32)
                .addRoute("0.0.0.0", 0)
                .addDnsServer("1.1.1.1")
                .addDnsServer("8.8.8.8")

            // Split Tunneling: 0 = خاموش، 1 = برنامه‌های انتخابی مستثنا، 2 = فقط برنامه‌های انتخابی
            val splitPrefs = getSharedPreferences(SplitTunnelActivity.PREFS, MODE_PRIVATE)
            val splitMode = splitPrefs.getInt(SplitTunnelActivity.KEY_MODE, 0)
            val splitApps = (splitPrefs.getStringSet(SplitTunnelActivity.KEY_APPS, emptySet()) ?: emptySet())
                .filter { it != packageName }
            var allowedApplied = false
            if (splitMode == 2 && splitApps.isNotEmpty()) {
                var added = 0
                for (pkg in splitApps) {
                    try {
                        builder.addAllowedApplication(pkg)
                        added++
                    } catch (t: Throwable) {
                        log("[VPN] addAllowedApplication($pkg) failed: ${t.message}")
                    }
                }
                allowedApplied = added > 0
                log("[VPN] Split tunneling: only $added apps use the VPN")
            }
            if (!allowedApplied) {
                try {
                    builder.addDisallowedApplication(packageName)
                } catch (t: Throwable) {
                    log("[VPN] addDisallowedApplication failed: ${t.message}")
                }
                if (splitMode == 1) {
                    var skipped = 0
                    for (pkg in splitApps) {
                        try {
                            builder.addDisallowedApplication(pkg)
                            skipped++
                        } catch (t: Throwable) {
                            log("[VPN] addDisallowedApplication($pkg) failed: ${t.message}")
                        }
                    }
                    log("[VPN] Split tunneling: $skipped apps bypass the VPN")
                }
            }

            try {
                builder.addAddress("fd00::2", 128)
                builder.addRoute("::", 0)
            } catch (_: Throwable) {}

            val pfd = builder.establish()
            if (pfd == null) {
                notifyStatus(false, "خطا در ساخت TUN (مجوز VPN داده نشده؟)")
                log("[VPN] establish() returned null")
                stopVpn()
                return
            }
            tunPfd = pfd
            log("[VPN] TUN established, fd=${pfd.fd}")

            val hevLog = File(filesDir, "hev.log")
            try { hevLog.delete() } catch (_: Throwable) {}
            hevLogFile = hevLog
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
                  tcp-read-write-timeout: 300000
                  udp-read-write-timeout: 60000
                  tcp-buffer-size: 131072
                  log-file: ${hevLog.absolutePath}
                  log-level: info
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

            // startTunnel only confirms pthread_create; it does not prove that
            // hev_socks5_tunnel_main stayed alive. Give the native entry point
            // a short startup window and verify its thread is still running.
            var hevAlive = false
            for (i in 0 until 10) {
                try {
                    if (HevBridge.isTunnelRunning()) {
                        hevAlive = true
                        break
                    }
                    Thread.sleep(100)
                } catch (t: Throwable) {
                    log("[VPN] Hev liveness check failed: ${t.javaClass.simpleName}: ${t.message}")
                    break
                }
            }
            log("[VPN] Hev native thread alive=$hevAlive")
            if (!hevAlive) {
                notifyStatus(false, "خطا: تونل Hev بلافاصله متوقف شد؛ لاگ را بررسی کنید")
                stopVpn()
                return
            }

            notifyStatus(true, "متصل ✅")
            log("[VPN] Hev native thread is running")
            startWatchdog()
            startHevMonitor()
            registerNetworkCallback()
            Thread {
                try { Thread.sleep(3000) } catch (_: InterruptedException) {}
                val ok = healthCheck()
                log("[VPN] Post-connect internet test ok=$ok")
                if (!ok && VpnState.connected) {
                    notifyStatus(true, "متصل ⚠️ ولی اینترنت عبور نمی‌کند (لاگ را کپی کنید)")
                }
            }.apply { isDaemon = true; start() }
        } catch (t: Throwable) {
            notifyStatus(false, "خطا: ${t.javaClass.simpleName}: ${t.message}")
            log("[VPN] Throwable: ${t.javaClass.simpleName}: ${t.message}")
            stopVpn()
        }
    }

    /**
     * Resolve the proxy server hostname before establishing/restarting the VPN.
     * Only the transport destination is replaced; TLS/Reality SNI and WS Host
     * settings are deliberately left intact in streamSettings.
     */
    private fun resolveProxyBootstrapAddress(configJson: String): String {
        return try {
            val root = JSONObject(configJson)
            val outbounds = root.optJSONArray("outbounds") ?: return configJson
            var addressObject: JSONObject? = null
            var addressKey = "address"

            for (i in 0 until outbounds.length()) {
                val outbound = outbounds.optJSONObject(i) ?: continue
                if (outbound.optString("tag") != "proxy") continue
                val settings = outbound.optJSONObject("settings") ?: break
                if (settings.has("address")) {
                    addressObject = settings          // فرمت جدید Xray (settings تخت)
                } else {
                    val vnext = settings.optJSONArray("vnext")
                    if (vnext != null && vnext.length() > 0) {
                        addressObject = vnext.optJSONObject(0)
                    } else {
                        val servers = settings.optJSONArray("servers")
                        if (servers != null && servers.length() > 0) {
                            addressObject = servers.optJSONObject(0)
                        }
                    }
                }
                break
            }

            val target = addressObject ?: return configJson
            val host = target.optString(addressKey).trim()
            if (host.isEmpty() || host.matches(Regex("^[0-9.]+$")) || host.contains(':')) {
                return configJson
            }

            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val active = cm.activeNetwork
            val resolved = try {
                if (active != null) active.getAllByName(host) else InetAddress.getAllByName(host)
            } catch (t: Throwable) {
                log("[DNS] Android bootstrap lookup failed for $host: ${t.javaClass.simpleName}: ${t.message}")
                emptyArray<InetAddress>()
            }
            val ipv4 = resolved.firstOrNull { it is java.net.Inet4Address }
            if (ipv4 == null) {
                log("[DNS] No IPv4 bootstrap address for $host; keeping hostname")
                return configJson
            }

            target.put(addressKey, ipv4.hostAddress)
            log("[DNS] Bootstrap resolved $host -> ${ipv4.hostAddress}; TLS/Reality serverName preserved")
            root.toString()
        } catch (t: Throwable) {
            log("[DNS] Bootstrap address preparation failed: ${t.javaClass.simpleName}: ${t.message}")
            configJson
        }
    }

    private fun startWatchdog() {
        stopWatchdog()
        watchdogRunning = true
        watchdogThread = Thread {
            var consecutiveFails = 0
            var lastRx = uidRxBytes()
            while (watchdogRunning) {
                try { Thread.sleep(10000) } catch (e: InterruptedException) { break }
                if (!watchdogRunning || !VpnState.connected) break

                // اگر در این بازه ترافیک واقعی دریافت شده، کانفیگ زنده است؛ تست اضافه نمی‌گیریم
                // (تست در حالت اشباع شدن خط ممکن است زمان‌بر شود و جابجایی بی‌مورد بسازد)
                val rx = uidRxBytes()
                val delta = rx - lastRx
                lastRx = rx
                if (delta > 30_000L) {
                    consecutiveFails = 0
                    continue
                }

                if (healthCheck()) {
                    consecutiveFails = 0
                } else {
                    consecutiveFails++
                    log("[Watchdog] Health check failed ($consecutiveFails/3)")
                    if (consecutiveFails >= 3) {
                        consecutiveFails = 0
                        attemptFailover()
                        lastRx = uidRxBytes()
                    }
                }
            }
        }.apply { isDaemon = true; start() }
    }

    private fun stopWatchdog() {
        watchdogRunning = false
        watchdogThread?.interrupt()
        watchdogThread = null
    }

    private fun uidRxBytes(): Long {
        val v = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid())
        return if (v >= 0L) v else android.net.TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
    }

    private fun healthCheck(): Boolean {
        return try {
            ProxyTester.testThroughSocks(targetHost = "api.ipify.org", targetPort = 443, timeoutMs = 8000).isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    private fun attemptFailover() = switchNode(manual = false)

    private fun switchNode(manual: Boolean) {
        synchronized(failoverLock) {
            if (isFailoverInProgress) return
            isFailoverInProgress = true
            try {
                val manualAgeMs = android.os.SystemClock.elapsedRealtime() - VpnState.lastManualNodeSelectionAtMs
                if (!manual && manualAgeMs in 0 until 15000) {
                    log("[Watchdog] Failover postponed: manual node selection is recent (${manualAgeMs}ms)")
                    return
                }
                if (!VpnState.connected) {
                    log("[Watchdog] Failover skipped: VPN is not connected")
                    return
                }
                val autoFailover = getSharedPreferences("myvpn_ui_prefs", MODE_PRIVATE)
                    .getBoolean("auto_failover", true)
                if (!manual && !autoFailover) {
                    log("[Watchdog] Auto-failover disabled by user")
                    return
                }
                if (manual) {
                    VpnState.lastManualNodeSelectionAtMs = android.os.SystemClock.elapsedRealtime()
                    notifyStatus(true, "در حال تغییر کانفیگ...")
                }

                val input = VpnState.currentInput
                var currentIndex = VpnState.currentNodeIndex
                if (input.isNullOrEmpty()) {
                    log("[Watchdog] No input link for failover")
                    return
                }

                // از کش استفاده می‌شود تا failover به دسترسی شبکه به سرور اشتراک وابسته نباشد
                val links = ConfigBuilder.extractAllLinksWithCache(this, input)
                if (links.size <= 1) {
                    notifyStatus(false, "اتصال قطع شد - کانفیگ دیگری وجود ندارد")
                    return
                }

                // ترتیب انتخاب کانفیگ بعدی: کانفیگ‌هایی که اخیراً شکست نخورده‌اند و پینگ ذخیره‌شده‌شان کمتر است
                val sortedLinks = ConfigBuilder.sortLinks(links)
                val knownPings = NodeStore.allPings(this)
                val recentFails = NodeStore.recentlyFailed(this)
                fun keyOf(i: Int): String {
                    val ap = ConfigBuilder.extractAddressPort(sortedLinks[i])
                    return if (ap == null) "?" else NodeStore.key(ap.first, ap.second)
                }
                val candidates = sortedLinks.indices.filter { it != currentIndex }.sortedWith(
                    compareBy<Int> { recentFails.contains(keyOf(it)) }
                        .thenBy { knownPings[keyOf(it)] ?: Long.MAX_VALUE }
                        .thenBy { it }
                ).take(5)
                var attempt = 0
                for (candidate in candidates) {
                    attempt++
                    currentIndex = candidate
                    log("[Watchdog] Failover attempt $attempt -> node index $currentIndex")
                    try {
                        val parsed = ConfigBuilder.parseWithIndex(
                            this, input, currentIndex, VpnState.currentFragmentProfile
                        )
                        val failoverConfig = resolveProxyBootstrapAddress(parsed.configJson)
                        File(filesDir, "xray_config.json").writeText(failoverConfig)

                        XrayManager.stop()
                        Thread.sleep(800)

                        XrayManager.start(this, failoverConfig, { ok, msg ->
                            log("[Watchdog] Xray start attempt $attempt: $ok $msg")
                        }, { line -> log(line) })

                        Thread.sleep(2500)

                        val healthy = healthCheck()
                        NodeStore.markSmartResult(this, keyOf(currentIndex), healthy)
                        if (healthy) {
                            VpnState.currentNodeIndex = currentIndex
                            VpnState.currentNodeInfo = "${parsed.protocol} • ${parsed.address}:${parsed.port}"
                            notifyStatus(true, "متصل ✅ (کانفیگ ${currentIndex + 1}/${links.size})")
                            log("[Watchdog] Failover successful to node ${currentIndex + 1}/${links.size}")
                            return
                        } else {
                            log("[Watchdog] Node $currentIndex not healthy, trying next")
                        }
                    } catch (e: Throwable) {
                        log("[Watchdog] Attempt $attempt error: ${e.javaClass.name}: ${e.message}")
                        log(e.stackTraceToString())
                    }
                }

                notifyStatus(false, "اتصال قطع شد - هیچ کانفیگی جواب نداد (Kill Switch فعال)")
            } catch (t: Throwable) {
                log("[Watchdog] Failover fatal: ${t.javaClass.name}: ${t.message}")
                log(t.stackTraceToString())
            } finally {
                isFailoverInProgress = false
            }
        }
    }

    // ---------- مدیریت تغییر شبکه (Wi-Fi <-> 4G) ----------
    private fun registerNetworkCallback() {
        unregisterNetworkCallback()
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            netSeen = false
            lastDefaultNetworkHandle = null
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    // Ignore callbacks for networks that are not currently the
                    // app's active default network (including VPN transition noise).
                    val activeHandle = cm.activeNetwork?.networkHandle ?: return
                    if (network.networkHandle != activeHandle) return
                    synchronized(this@MyVpnService) {
                        val previous = lastDefaultNetworkHandle
                        lastDefaultNetworkHandle = activeHandle
                        netSeen = true
                        if (previous == null || previous == activeHandle) return
                    }
                    if (VpnState.connected) handleNetworkChanged()
                }

                override fun onLost(network: Network) {
                    if (VpnState.connected) {
                        log("[Net] Default network lost")
                        notifyStatus(true, "شبکه قطع شد؛ منتظر اتصال...")
                    }
                }
            }
            cm.registerDefaultNetworkCallback(cb)
            netCallback = cb
            log("[Net] Network callback registered")
        } catch (t: Throwable) {
            log("[Net] registerNetworkCallback failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun unregisterNetworkCallback() {
        val cb = netCallback ?: return
        netCallback = null
        netSeen = false
        lastDefaultNetworkHandle = null
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(cb)
        } catch (_: Throwable) {}
    }

    private fun handleNetworkChanged() {
        if (networkRestartInProgress || isFailoverInProgress) return
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (nowMs - lastNetRestartAtMs < 30_000L) {
            log("[Net] Network change ignored (cooldown)")
            return
        }
        lastNetRestartAtMs = nowMs
        networkRestartInProgress = true
        Thread {
            try {
                log("[Net] Network changed, restarting Xray core")
                notifyStatus(true, "تغییر شبکه تشخیص داده شد؛ در حال اتصال مجدد...")
                Thread.sleep(1500)
                if (!VpnState.connected) return@Thread

                val cfgFile = File(filesDir, "xray_config.json")
                if (!cfgFile.exists()) {
                    log("[Net] xray_config.json missing")
                    return@Thread
                }
                XrayManager.stop()
                Thread.sleep(600)
                val refreshedConfig = resolveProxyBootstrapAddress(cfgFile.readText())
                cfgFile.writeText(refreshedConfig)
                XrayManager.start(this, refreshedConfig, { ok, msg ->
                    log("[Net] Xray restart -> ok=$ok msg=$msg")
                }, { line -> log(line) })

                var ready = false
                for (i in 0 until 60) {
                    try {
                        Socket().use { sk -> sk.connect(InetSocketAddress("127.0.0.1", 10808), 150) }
                        ready = true
                        break
                    } catch (_: Throwable) {
                        Thread.sleep(150)
                    }
                }
                log("[Net] Xray port ready=$ready")
                Thread.sleep(1000)

                if (!VpnState.connected) return@Thread
                val ok = ready && healthCheck()
                log("[Net] Post-network-change internet test ok=$ok")
                if (ok) {
                    notifyStatus(true, "متصل ✅")
                } else {
                    notifyStatus(true, "متصل ⚠️ ولی اینترنت عبور نمی‌کند (لاگ را کپی کنید)")
                }
            } catch (t: Throwable) {
                log("[Net] handleNetworkChanged error: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                networkRestartInProgress = false
            }
        }.apply { isDaemon = true; start() }
    }

    // وقتی کاربر VPN را از تنظیمات اندروید قطع کند یا سیستم مجوز را پس بگیرد
    override fun onRevoke() {
        log("[VPN] onRevoke: VPN permission revoked")
        // روی صف چرخه‌عمر اجرا می‌شود تا ترد اصلی پشت قفل راه‌اندازی بلاک نشود
        try {
            lifecycleExecutor.execute { stopVpn() }
        } catch (_: Throwable) {
            stopVpn()
        }
    }

    // لاگ Hev را می‌خواند و می‌گوید ترافیک واقعاً از تونل به Hev می‌رسد یا نه (برای عیب‌یابی)
    private fun startHevMonitor() {
        val logFile = hevLogFile ?: return
        hevMonitorRunning = true
        Thread {
            var pos = 0L
            var totalTcp = 0
            var totalUdp = 0
            var ticks = 0
            while (hevMonitorRunning) {
                try {
                    Thread.sleep(10_000)
                } catch (_: InterruptedException) {
                    break
                }
                ticks++
                try {
                    if (!logFile.exists()) {
                        if (ticks == 2) log("[Hev] فایل لاگ ساخته نشده است")
                        continue
                    }
                    val len = logFile.length()
                    if (len < pos) pos = 0L
                    val toRead = minOf(len - pos, 65536L).toInt()
                    if (toRead <= 0) {
                        if (ticks == 2 && totalTcp + totalUdp == 0) {
                            log("[Hev] تا اینجا هیچ ترافیکی از تونل به Hev نرسیده است")
                        }
                        continue
                    }
                    val buf = ByteArray(toRead)
                    java.io.RandomAccessFile(logFile, "r").use { raf ->
                        raf.seek(len - toRead)
                        raf.readFully(buf)
                    }
                    pos = len
                    var tcp = 0
                    var udp = 0
                    var shown = 0
                    for (line in String(buf, Charsets.UTF_8).lines()) {
                        if (line.contains("socks5 client tcp ->")) {
                            tcp++
                        } else if (line.contains("socks5 client udp construct")) {
                            udp++
                        }
                        if ((line.contains("[E]") || line.contains("[W]")) && shown < 6) {
                            log("[Hev] " + line.substringAfter("] ", line).take(150))
                            shown++
                        }
                    }
                    totalTcp += tcp
                    totalUdp += udp
                    if (tcp + udp > 0) {
                        log("[Hev] جلسه جدید: TCP +$tcp، UDP +$udp (مجموع $totalTcp / $totalUdp)")
                    } else if (ticks == 2 && totalTcp + totalUdp == 0) {
                        log("[Hev] تا اینجا هیچ ترافیکی از تونل به Hev نرسیده است")
                    }
                    if (len > 3_000_000L) {
                        try {
                            java.io.RandomAccessFile(logFile, "rw").use { it.setLength(0) }
                            pos = 0L
                        } catch (_: Throwable) {}
                    }
                } catch (_: Throwable) {}
            }
        }.apply { isDaemon = true; start() }
    }

    private fun stopVpn() {
        synchronized(failoverLock) {
            log("[VPN] Stopping VPN...")
            unregisterNetworkCallback()
            hevMonitorRunning = false
            stopWatchdog()
            try { tunPfd?.close() } catch (_: Throwable) {}
            tunPfd = null
            XrayManager.stop()
            notifyStatus(false, "خاموش")
            try { stopForeground(true) } catch (_: Throwable) {}
            stopSelf()
        }
    }

    override fun onDestroy() {
        lifecycleExecutor.shutdownNow()
        super.onDestroy()
        unregisterNetworkCallback()
        stopWatchdog()
        try { tunPfd?.close() } catch (_: Throwable) {}
        tunPfd = null
        VpnState.connected = false
    }

    companion object {
        const val ACTION_START = "com.example.myvpn.ACTION_START"
        const val ACTION_STOP = "com.example.myvpn.ACTION_STOP"
        const val ACTION_SWITCH = "com.example.myvpn.ACTION_SWITCH"
    }
}
