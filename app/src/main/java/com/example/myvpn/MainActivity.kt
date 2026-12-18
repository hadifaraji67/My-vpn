package com.example.myvpn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

class MainActivity : AppCompatActivity() {

    private lateinit var statusBadge: TextView
    private lateinit var vpnStatusText: TextView
    private lateinit var connectionTimeText: TextView
    private lateinit var nodeInfoText: TextView
    private lateinit var testResultText: TextView
    private lateinit var pingResultText: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var linkInput: EditText
    private lateinit var fragCheck: CheckBox

    private lateinit var versionText: TextView
    private lateinit var updateStatusText: TextView
    private lateinit var updateProgress: ProgressBar
    private lateinit var installUpdateButton: Button
    private lateinit var checkUpdateButton: Button

    private val logLines = ArrayDeque<String>()

    private var downloadedApk: File? = null
    private var pendingInstall = false
    private var autoCheckDone = false
    private var lastParsed: ParsedConfig? = null

    private var connectedAtMs: Long = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (connectedAtMs > 0L) {
                val elapsed = (System.currentTimeMillis() - connectedAtMs) / 1000
                val h = elapsed / 3600
                val m = (elapsed % 3600) / 60
                val s = elapsed % 60
                connectionTimeText.text = String.format("مدت اتصال: %02d:%02d:%02d", h, m, s)
                handler.postDelayed(this, 1000)
            } else {
                connectionTimeText.text = "مدت اتصال: 00:00:00"
            }
        }
    }

    private val prefs by lazy { getSharedPreferences("myvpn_ui_prefs", Context.MODE_PRIVATE) }

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            appendLog("[VPN] مجوز VPN تأیید شد")
            launchVpnService()
        } else {
            updateStatus("وضعیت: مجوز VPN رد شد ❌", false)
            appendLog("[VPN] مجوز VPN رد شد")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusBadge = findViewById(R.id.statusBadge)
        vpnStatusText = findViewById(R.id.vpnStatusText)
        connectionTimeText = findViewById(R.id.connectionTimeText)
        nodeInfoText = findViewById(R.id.nodeInfoText)
        testResultText = findViewById(R.id.testResultText)
        pingResultText = findViewById(R.id.pingResultText)
        logText = findViewById(R.id.logText)
        logScroll = findViewById(R.id.logScroll)
        linkInput = findViewById(R.id.linkInput)
        fragCheck = findViewById(R.id.fragmentCheck)

        versionText = findViewById(R.id.versionText)
        updateStatusText = findViewById(R.id.updateStatusText)
        updateProgress = findViewById(R.id.updateProgress)
        installUpdateButton = findViewById(R.id.installUpdateButton)
        checkUpdateButton = findViewById(R.id.checkUpdateButton)

        val pasteButton = findViewById<Button>(R.id.pasteButton)
        val clearButton = findViewById<Button>(R.id.clearButton)
        val btnStart = findViewById<Button>(R.id.startCoreButton)
        val btnNext = findViewById<Button>(R.id.nextNodeButton)
        val btnTest = findViewById<Button>(R.id.testProxyButton)
        val btnPing = findViewById<Button>(R.id.pingNodeButton)
        val btnStop = findViewById<Button>(R.id.stopCoreButton)
        val btnClearLog = findViewById<Button>(R.id.clearLogButton)
        val btnCopyLog = findViewById<Button>(R.id.copyLogButton)
        val vpnStartButton = findViewById<Button>(R.id.vpnStartButton)
        val vpnStopButton = findViewById<Button>(R.id.vpnStopButton)

        versionText.text = "نسخه فعلی: ${UpdateManager.currentVersionName(this)} (کد ${UpdateManager.currentVersionCode(this)})"

        val savedLink = prefs.getString("saved_link", "")
        if (!savedLink.isNullOrEmpty()) {
            linkInput.setText(savedLink)
            appendLog("[UI] لینک ذخیره‌شده بازیابی شد")
        }
        fragCheck.isChecked = prefs.getBoolean("fragment_enabled", true)

        linkInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                prefs.edit().putString("saved_link", s?.toString() ?: "").apply()
            }
        })

        fragCheck.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("fragment_enabled", isChecked).apply()
        }

        VpnState.onLog = { line ->
            runOnUiThread { appendLog(line) }
        }

        VpnState.onStatusChanged = { connected, text ->
            runOnUiThread {
                vpnStatusText.text = "VPN کل گوشی: $text"
                if (connected) {
                    updateStatus("وضعیت: VPN متصل است ✅", true)
                    startConnectionTimer()
                } else {
                    stopConnectionTimer()
                    if (text == "خاموش" || text.startsWith("خطا")) {
                        updateStatus("وضعیت: خاموش", false)
                    }
                }
            }
        }

        pasteButton.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) {
                linkInput.setText(clip.getItemAt(0).coerceToText(this).toString())
            }
        }

        clearButton.setOnClickListener {
            linkInput.setText("")
            prefs.edit().putString("saved_link", "").apply()
            nodeInfoText.text = "نود انتخاب‌شده: هنوز شروع نشده"
            testResultText.text = "نتیجه تست اتصال: -"
            pingResultText.text = "پینگ نود: -"
            lastParsed = null
            appendLog("[UI] کادر ورودی پاک شد")
        }

        btnClearLog.setOnClickListener {
            logLines.clear()
            logText.text = "آماده..."
        }

        btnCopyLog.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("MyVPN Log", logText.text.toString()))
            Toast.makeText(this, "لاگ کپی شد", Toast.LENGTH_SHORT).show()
        }

        btnStart.setOnClickListener { startWithRotation(false) }
        btnNext.setOnClickListener { startWithRotation(true) }
        btnTest.setOnClickListener { runConnectivityTest() }
        btnPing.setOnClickListener { pingSelectedNode() }

        btnStop.setOnClickListener {
            XrayManager.stop()
            stopConnectionTimer()
            updateStatus("وضعیت: خاموش", false)
            nodeInfoText.text = "نود انتخاب‌شده: متوقف شد"
            appendLog("[UI] هسته خاموش شد")
        }

        vpnStartButton.setOnClickListener {
            prepareAndStartVpn(rotate = false)
        }

        vpnStopButton.setOnClickListener {
            val stopIntent = Intent(this, MyVpnService::class.java).apply {
                action = MyVpnService.ACTION_STOP
            }
            startService(stopIntent)
            stopConnectionTimer()
            updateStatus("وضعیت: خاموش", false)
            vpnStatusText.text = "VPN کل گوشی: خاموش"
            appendLog("[VPN] درخواست قطع VPN ارسال شد")
        }

        checkUpdateButton.setOnClickListener {
            autoCheckAndDownload(manual = true)
        }

        installUpdateButton.setOnClickListener {
            val apk = downloadedApk
            if (apk != null && apk.exists()) {
                attemptInstall(apk)
            } else {
                updateStatusText.text = "فایل APK دانلود نشده است"
            }
        }

        if (!autoCheckDone) {
            autoCheckDone = true
            autoCheckAndDownload(manual = false)
        }
    }

    private fun startConnectionTimer() {
        if (connectedAtMs == 0L) {
            connectedAtMs = System.currentTimeMillis()
            handler.removeCallbacks(timerRunnable)
            handler.post(timerRunnable)
        }
    }

    private fun stopConnectionTimer() {
        connectedAtMs = 0L
        handler.removeCallbacks(timerRunnable)
        connectionTimeText.text = "مدت اتصال: 00:00:00"
    }

    private fun pingSelectedNode() {
        val parsed = lastParsed
        if (parsed == null) {
            pingResultText.text = "پینگ نود: ابتدا یک نود را روشن یا انتخاب کن"
            return
        }
        pingResultText.text = "پینگ نود: در حال اندازه‌گیری..."
        Thread {
            val start = System.currentTimeMillis()
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(parsed.address, parsed.port), 3000)
                }
                val ms = System.currentTimeMillis() - start
                runOnUiThread {
                    pingResultText.text = "پینگ نود (${parsed.address}:${parsed.port}): ${ms} ms ✅"
                    appendLog("[Ping] ${parsed.address}:${parsed.port} -> ${ms}ms")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    pingResultText.text = "پینگ نود ❌ ${e.message}"
                    appendLog("[Ping] FAILED ${parsed.address}:${parsed.port} -> ${e.message}")
                }
            }
        }.start()
    }

    private fun prepareAndStartVpn(rotate: Boolean) {
        val raw = linkInput.text.toString().trim()
        if (raw.isEmpty()) {
            nodeInfoText.text = "لطفاً ابتدا لینک VLESS/VMess/Trojan/SS یا لینک اشتراک را وارد کنید"
            return
        }

        updateStatus("وضعیت: در حال آماده‌سازی VPN...", false)
        appendLog("[VPN] Parsing config for full VPN...")

        Thread {
            try {
                val parsed = ConfigBuilder.parse(raw, fragCheck.isChecked, rotate)
                lastParsed = parsed
                val cfgFile = File(filesDir, "xray_config.json")
                cfgFile.writeText(parsed.configJson)

                runOnUiThread {
                    nodeInfoText.text = "نود ${parsed.nodeIndex} از ${parsed.totalNodes} • ${parsed.protocol} • ${parsed.address}:${parsed.port}"
                    pingResultText.text = "پینگ نود: -"
                    appendLog("[Config] Selected ${parsed.address}:${parsed.port} (${parsed.protocol})")

                    val prepareIntent = VpnService.prepare(this)
                    if (prepareIntent != null) {
                        appendLog("[VPN] درخواست مجوز VPN از اندروید...")
                        vpnPermissionLauncher.launch(prepareIntent)
                    } else {
                        launchVpnService()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateStatus("وضعیت: خطای لینک ❌", false)
                    nodeInfoText.text = "خطا: ${e.message}"
                    appendLog("[Error] ${e.message}")
                }
            }
        }.start()
    }

    private fun launchVpnService() {
        val intent = Intent(this, MyVpnService::class.java).apply {
            action = MyVpnService.ACTION_START
        }
        ContextCompat.startForegroundService(this, intent)
        updateStatus("وضعیت: VPN در حال اتصال...", false)
        vpnStatusText.text = "VPN کل گوشی: در حال اتصال..."
    }

    private fun autoCheckAndDownload(manual: Boolean) {
        runOnUiThread {
            updateStatusText.text = "در حال بررسی آپدیت..."
            if (manual) appendLog("[Update] Manual check...")
        }
        Thread {
            try {
                val info = UpdateManager.checkLatest()
                val currentCode = UpdateManager.currentVersionCode(this)
                val existing = UpdateManager.getDownloadedApkForVersion(this, info.versionNumber)

                runOnUiThread {
                    if (info.versionNumber > currentCode) {
                        updateStatusText.text = "آپدیت جدید یافت شد: ${info.tagName} (نسخه فعلی $currentCode)"
                        appendLog("[Update] New version found: ${info.tagName}")

                        if (existing != null && existing.exists()) {
                            downloadedApk = existing
                            installUpdateButton.visibility = View.VISIBLE
                            updateProgress.visibility = View.VISIBLE
                            updateProgress.isIndeterminate = false
                            updateProgress.progress = 100
                            updateStatusText.text = "آپدیت ${info.tagName} قبلاً دانلود شده؛ روی «نصب آپدیت» بزن"
                            attemptInstall(existing)
                        } else {
                            downloadUpdate(info)
                        }
                    } else {
                        updateStatusText.text = "برنامه به‌روز است ✅ (آخرین نسخه: ${info.tagName})"
                        appendLog("[Update] Already up to date (current=$currentCode, latest=${info.versionNumber})")
                        if (existing != null && existing.exists()) {
                            downloadedApk = existing
                            installUpdateButton.visibility = View.VISIBLE
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateStatusText.text = "بررسی آپدیت ناموفق: ${e.message}"
                    appendLog("[Update] Check failed: ${e.message}")
                }
            }
        }.start()
    }

    private fun downloadUpdate(info: UpdateInfo) {
        runOnUiThread {
            updateStatusText.text = "در حال دانلود آپدیت ${info.tagName}..."
            updateProgress.visibility = View.VISIBLE
            updateProgress.isIndeterminate = true
            updateProgress.progress = 0
            installUpdateButton.visibility = View.GONE
        }
        appendLog("[Update] Downloading ${info.fileName} ...")

        Thread {
            try {
                val apk = UpdateManager.downloadApk(this, info) { pct ->
                    runOnUiThread {
                        if (pct < 0) {
                            updateProgress.isIndeterminate = true
                        } else {
                            updateProgress.isIndeterminate = false
                            updateProgress.progress = pct
                            updateStatusText.text = "در حال دانلود آپدیت ${info.tagName}... $pct٪"
                        }
                    }
                }
                downloadedApk = apk
                runOnUiThread {
                    updateProgress.isIndeterminate = false
                    updateProgress.progress = 100
                    installUpdateButton.visibility = View.VISIBLE
                    updateStatusText.text = "دانلود کامل شد (${apk.length() / 1024} KB)؛ در حال باز کردن نصب‌کننده..."
                    appendLog("[Update] Downloaded to ${apk.absolutePath}")
                    attemptInstall(apk)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    updateProgress.isIndeterminate = false
                    updateStatusText.text = "خطا در دانلود آپدیت: ${e.message}"
                    appendLog("[Update] Download failed: ${e.message}")
                }
            }
        }.start()
    }

    private fun attemptInstall(apk: File) {
        if (!UpdateManager.canInstallPackages(this)) {
            pendingInstall = true
            updateStatusText.text = "برای نصب خودکار، اجازه «نصب برنامه‌های ناشناس» را به MyVPN بدهید..."
            appendLog("[Update] Unknown sources permission needed; opening settings...")
            UpdateManager.openUnknownSourcesSettings(this)
            return
        }
        try {
            val started = UpdateManager.installApk(this, apk)
            if (started) {
                updateStatusText.text = "نصب‌کننده اندروید باز شد؛ لطفاً «نصب/به‌روزرسانی» را بزنید"
            } else {
                pendingInstall = true
                updateStatusText.text = "اجازه نصب داده نشد؛ بعد از فعال‌سازی دوباره تلاش کن"
            }
        } catch (e: Exception) {
            updateStatusText.text = "خطا در باز کردن نصب‌کننده: ${e.message}"
            appendLog("[Update] Installer error: ${e.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        if (pendingInstall) {
            val apk = downloadedApk
            if (apk != null && apk.exists() && UpdateManager.canInstallPackages(this)) {
                pendingInstall = false
                attemptInstall(apk)
            }
        }

        if (VpnState.connected) {
            updateStatus("وضعیت: VPN متصل است ✅", true)
            vpnStatusText.text = "VPN کل گوشی: ${VpnState.statusText}"
            startConnectionTimer()
            Thread {
                Thread.sleep(1200)
                runConnectivityTest()
            }.start()
        } else {
            vpnStatusText.text = "VPN کل گوشی: ${VpnState.statusText}"
            stopConnectionTimer()
        }
    }

    private fun runConnectivityTest() {
        if (!XrayManager.isRunning) {
            testResultText.text = "نتیجه تست اتصال: هسته خاموش است؛ اول روشن کن"
            return
        }
        testResultText.text = "نتیجه تست اتصال: در حال تست..."
        appendLog("[Test] Testing SOCKS5 -> api.ipify.org ...")

        Thread {
            try {
                val ip = ProxyTester.testThroughSocks()
                runOnUiThread {
                    testResultText.text = "نتیجه تست اتصال ✅ IP خروجی: $ip"
                    appendLog("[Test] OK: IP=$ip")
                }
            } catch (e: Exception) {
                runOnUiThread {
                    testResultText.text = "نتیجه تست اتصال ❌ ${e.message}"
                    appendLog("[Test] FAILED: ${e.message}")
                }
            }
        }.start()
    }

    private fun startWithRotation(rotate: Boolean) {
        val raw = linkInput.text.toString().trim()
        if (raw.isEmpty()) {
            nodeInfoText.text = "لطفاً ابتدا لینک VLESS/VMess/Trojan/SS یا لینک اشتراک را وارد کنید"
            return
        }

        if (XrayManager.isRunning) {
            XrayManager.stop()
        }

        updateStatus("وضعیت: در حال آماده‌سازی...", false)
        testResultText.text = "نتیجه تست اتصال: -"
        pingResultText.text = "پینگ نود: -"
        appendLog(if (rotate) "[UI] رفتن به نود بعدی..." else "[UI] شروع با بهترین نود...")

        Thread {
            try {
                val parsed = ConfigBuilder.parse(raw, fragCheck.isChecked, rotate)
                lastParsed = parsed
                runOnUiThread {
                    nodeInfoText.text = "نود ${parsed.nodeIndex} از ${parsed.totalNodes} • ${parsed.protocol} • ${parsed.address}:${parsed.port}"
                    updateStatus("وضعیت: در حال اتصال...", false)
                    appendLog("[Config] Selected ${parsed.address}:${parsed.port} (${parsed.protocol})")
                }

                XrayManager.start(
                    context = this,
                    configJson = parsed.configJson,
                    onResult = { ok, msg ->
                        runOnUiThread {
                            if (ok) {
                                updateStatus("وضعیت: هسته روشن است ✅", true)
                                Thread {
                                    Thread.sleep(1200)
                                    runConnectivityTest()
                                }.start()
                            } else {
                                updateStatus("وضعیت: خطا ❌", false)
                            }
                            appendLog("[Core] $msg")
                        }
                    },
                    onLog = { line ->
                        runOnUiThread { appendLog(line) }
                    }
                )
            } catch (e: Exception) {
                runOnUiThread {
                    updateStatus("وضعیت: خطای لینک ❌", false)
                    nodeInfoText.text = "خطا: ${e.message}"
                    appendLog("[Error] ${e.message}")
                }
            }
        }.start()
    }

    private fun updateStatus(text: String, connected: Boolean) {
        statusBadge.text = text
        statusBadge.setTextColor(
            if (connected) ContextCompat.getColor(this, android.R.color.holo_green_dark)
            else ContextCompat.getColor(this, android.R.color.holo_red_dark)
        )
    }

    private fun appendLog(line: String) {
        if (line.isBlank()) return
        logLines.addLast(line)
        while (logLines.size > 150) logLines.removeFirst()
        logText.text = logLines.joinToString("\n")
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(timerRunnable)
        VpnState.onLog = null
        VpnState.onStatusChanged = null
    }
}
