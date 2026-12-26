package com.example.myvpn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import com.google.android.material.button.MaterialButtonToggleGroup
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var drawerLayout: DrawerLayout

    private lateinit var statusBadge: TextView
    private lateinit var statusDot: View
    private lateinit var disconnectHintText: TextView
    private lateinit var vpnStatusText: TextView
    private lateinit var connectionTimeText: TextView
    private lateinit var nodeInfoText: TextView
    private lateinit var downloadSpeedText: TextView
    private lateinit var uploadSpeedText: TextView
    private lateinit var downloadTotalText: TextView
    private lateinit var uploadTotalText: TextView
    private var baseRxBytes: Long = 0L
    private var baseTxBytes: Long = 0L
    private lateinit var powerRingView: PowerRingView
    private lateinit var powerButton: ImageButton
    private lateinit var serverBar: View

    private lateinit var chipFragmentText: TextView
    private lateinit var chipFailoverText: TextView
    private lateinit var chipPingText: TextView

    private lateinit var detailOverlay: View
    private lateinit var detailTitleText: TextView
    private lateinit var detailBackButton: ImageButton

    private lateinit var pageSubscription: View
    private lateinit var pageConnection: View
    private lateinit var pageTest: View
    private lateinit var pageCore: View
    private lateinit var pageLog: View
    private lateinit var pageUpdate: View
    private lateinit var pageAbout: View

    private lateinit var nodeDetailText: TextView
    private lateinit var testResultText: TextView
    private lateinit var pingResultText: TextView
    private lateinit var pingAllResultsText: TextView
    private lateinit var pingAllResultsContainer: LinearLayout
    private lateinit var connectFastestButton: Button
    private lateinit var pingAllButton: Button
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var linkInput: EditText
    private lateinit var fragmentProfileGroup: MaterialButtonToggleGroup
    private lateinit var autoFailoverCheck: CheckBox
    private lateinit var smartConnectCheck: CheckBox
    private lateinit var subscriptionRefreshButton: Button
    private lateinit var subscriptionAgeText: TextView

    private lateinit var versionText: TextView
    private lateinit var aboutVersionText: TextView
    private lateinit var updateStatusText: TextView
    private lateinit var updateProgress: ProgressBar
    private lateinit var installUpdateButton: Button
    private lateinit var checkUpdateButton: Button

    private val logLines = ArrayDeque<String>()
    private var lastPingResults: List<NodePinger.Result>? = null

    private var downloadedApk: File? = null
    private var pendingInstall = false
    private var autoCheckDone = false
    private var lastParsed: ParsedConfig? = null

    private var connectedAtMs: Long = 0L
    private var lastRxBytes: Long = 0L
    private var lastTxBytes: Long = 0L
    private var lastStatsTimeMs: Long = 0L
    private var lastAutoTestAtMs: Long = 0L

    private val handler = Handler(Looper.getMainLooper())
    private val timerRunnable = object : Runnable {
        override fun run() {
            if (connectedAtMs > 0L) {
                val elapsed = (System.currentTimeMillis() - connectedAtMs) / 1000
                val h = elapsed / 3600
                val m = (elapsed % 3600) / 60
                val s = elapsed % 60
                connectionTimeText.text = String.format(Locale.US, "%02d:%02d:%02d", h, m, s)
                updateTrafficSpeeds()
                handler.postDelayed(this, 1000)
            } else {
                connectionTimeText.text = "00:00:00"
                downloadSpeedText.text = "0.00 MB/s"
                uploadSpeedText.text = "0.00 MB/s"
            }
        }
    }

    private val prefs by lazy { getSharedPreferences("myvpn_ui_prefs", Context.MODE_PRIVATE) }

    private val hubLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val action = result.data?.getStringExtra(HubActivity.EXTRA_ACTION)
            val raw = prefs.getString("saved_link", "")?.trim() ?: ""
            if (raw.isEmpty()) return@registerForActivityResult
            when (action) {
                HubActivity.ACTION_NODE -> {
                    val idx = result.data?.getIntExtra(HubActivity.EXTRA_INDEX, -1) ?: -1
                    if (idx >= 0) connectToNodeIndex(raw, idx)
                }
                HubActivity.ACTION_SMART -> {
                    if (VpnState.connected || XrayManager.isRunning) {
                        stopVpnNow()
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ smartConnect(raw) }, 1500)
                    } else {
                        smartConnect(raw)
                    }
                }
            }
        }
    }

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            appendLog("[VPN] مجوز VPN تأیید شد")
            launchVpnService()
        } else {
            SmartConnect.launching = false
            setMainDisconnectedUi()
            appendLog("[VPN] مجوز VPN رد شد")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        requestNotificationPermissionIfNeeded()
        drawerLayout = findViewById(R.id.drawerLayout)
        scheduleSubscriptionRefresh()

        statusBadge = findViewById(R.id.statusBadge)
        statusDot = findViewById(R.id.statusDot)
        disconnectHintText = findViewById(R.id.disconnectHintText)
        vpnStatusText = findViewById(R.id.vpnStatusText)
        connectionTimeText = findViewById(R.id.connectionTimeText)
        nodeInfoText = findViewById(R.id.nodeInfoText)
        downloadSpeedText = findViewById(R.id.downloadSpeedText)
        uploadSpeedText = findViewById(R.id.uploadSpeedText)
        downloadTotalText = findViewById(R.id.downloadTotalText)
        uploadTotalText = findViewById(R.id.uploadTotalText)
        showIdleTotals()
        powerButton = findViewById(R.id.powerButton)
        powerRingView = findViewById(R.id.powerRingView)
        powerRingView.setScaleTarget(findViewById(R.id.powerRing))
        serverBar = findViewById(R.id.serverBar)

        chipFragmentText = findViewById(R.id.chipFragmentText)
        chipFailoverText = findViewById(R.id.chipFailoverText)
        chipPingText = findViewById(R.id.chipPingText)

        detailOverlay = findViewById(R.id.detailOverlay)
        detailTitleText = findViewById(R.id.detailTitleText)
        detailBackButton = findViewById(R.id.detailBackButton)

        pageSubscription = findViewById(R.id.pageSubscription)
        pageConnection = findViewById(R.id.pageConnection)
        pageTest = findViewById(R.id.pageTest)
        pageCore = findViewById(R.id.pageCore)
        pageLog = findViewById(R.id.pageLog)
        pageUpdate = findViewById(R.id.pageUpdate)
        pageAbout = findViewById(R.id.pageAbout)

        nodeDetailText = findViewById(R.id.nodeDetailText)
        testResultText = findViewById(R.id.testResultText)
        pingResultText = findViewById(R.id.pingResultText)
        pingAllResultsText = findViewById(R.id.pingAllResultsText)
        pingAllResultsContainer = findViewById(R.id.pingAllResultsContainer)
        connectFastestButton = findViewById(R.id.connectFastestButton)
        pingAllButton = findViewById(R.id.pingAllButton)
        logText = findViewById(R.id.logText)
        logScroll = findViewById(R.id.logScroll)
        linkInput = findViewById(R.id.linkInput)
        fragmentProfileGroup = findViewById(R.id.fragmentProfileGroup)
        autoFailoverCheck = findViewById(R.id.autoFailoverCheck)
        smartConnectCheck = findViewById(R.id.smartConnectCheck)
        smartConnectCheck.isChecked = prefs.getBoolean("smart_connect", true)
        smartConnectCheck.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("smart_connect", isChecked).apply()
        }
        subscriptionRefreshButton = findViewById(R.id.subscriptionRefreshButton)
        subscriptionAgeText = findViewById(R.id.subscriptionAgeText)

        versionText = findViewById(R.id.versionText)
        aboutVersionText = findViewById(R.id.aboutVersionText)
        updateStatusText = findViewById(R.id.updateStatusText)
        updateProgress = findViewById(R.id.updateProgress)
        installUpdateButton = findViewById(R.id.installUpdateButton)
        checkUpdateButton = findViewById(R.id.checkUpdateButton)

        val drawerVersionText = findViewById<TextView>(R.id.drawerVersionText)
        val menuButton = findViewById<ImageButton>(R.id.menuButton)
        val pasteButton = findViewById<Button>(R.id.pasteButton)
        val clearButton = findViewById<Button>(R.id.clearButton)
        val btnStart = findViewById<Button>(R.id.startCoreButton)
        val btnNext = findViewById<Button>(R.id.nextNodeButton)
        val btnTest = findViewById<Button>(R.id.testProxyButton)
        val btnPing = findViewById<Button>(R.id.pingNodeButton)
        val btnStop = findViewById<Button>(R.id.stopCoreButton)
        val btnClearLog = findViewById<Button>(R.id.clearLogButton)
        val btnCopyLog = findViewById<Button>(R.id.copyLogButton)

        val menuSubscription = findViewById<View>(R.id.menuSubscription)
        val menuConnection = findViewById<View>(R.id.menuConnection)
        val menuTest = findViewById<View>(R.id.menuTest)
        val menuCore = findViewById<View>(R.id.menuCore)
        val menuLog = findViewById<View>(R.id.menuLog)
        val menuUpdate = findViewById<View>(R.id.menuUpdate)
        val menuAbout = findViewById<View>(R.id.menuAbout)
        val menuSplit = findViewById<View>(R.id.menuSplit)
        val menuNodes = findViewById<View>(R.id.menuNodes)
        val menuBackup = findViewById<View>(R.id.menuBackup)

        val verName = UpdateManager.currentVersionName(this)
        val verCode = UpdateManager.currentVersionCode(this)
        versionText.text = "نسخه فعلی: $verName (کد $verCode)"
        aboutVersionText.text = "نسخه: $verName (کد $verCode)"
        drawerVersionText.text = "نسخه $verName"

        val savedLink = prefs.getString("saved_link", "")
        if (!savedLink.isNullOrEmpty()) {
            linkInput.setText(savedLink)
            appendLog("[UI] لینک ذخیره‌شده بازیابی شد")
        }
        autoFailoverCheck.isChecked = prefs.getBoolean("auto_failover", true)

        val savedProfile = prefs.getString("fragment_profile", "normal") ?: "normal"
        val savedProfileId = when (savedProfile) {
            "off" -> R.id.profileOff
            "soft" -> R.id.profileSoft
            "severe" -> R.id.profileSevere
            "aggressive" -> R.id.profileAggressive
            else -> R.id.profileNormal
        }
        fragmentProfileGroup.check(savedProfileId)

        updateStatusChips()
        updateSubscriptionAge()

        linkInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                prefs.edit().putString("saved_link", s?.toString() ?: "").apply()
            }
        })

        fragmentProfileGroup.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val profileId = when (checkedId) {
                R.id.profileOff -> "off"
                R.id.profileSoft -> "soft"
                R.id.profileSevere -> "severe"
                R.id.profileAggressive -> "aggressive"
                else -> "normal"
            }
            prefs.edit().putString("fragment_profile", profileId).apply()
            updateStatusChips()
        }

        autoFailoverCheck.setOnCheckedChangeListener { _, isChecked ->
            prefs.edit().putBoolean("auto_failover", isChecked).apply()
            updateStatusChips()
        }

        subscriptionRefreshButton.setOnClickListener {
            val raw = linkInput.text.toString().trim()
            val urls = raw.lines().map { it.trim() }
                .filter { it.startsWith("http://") || it.startsWith("https://") }
            if (urls.isEmpty()) {
                Toast.makeText(this, "لینک اشتراک (http/https) نیست", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            subscriptionAgeText.text = "در حال بروزرسانی..."
            Thread {
                try {
                    val all = LinkedHashSet<String>()
                    var firstError: Throwable? = null
                    for (url in urls) {
                        try {
                            val l = ConfigBuilder.extractAllLinks(url)
                            if (l.isNotEmpty()) SubscriptionCache.save(this, url, l)
                            all.addAll(l)
                        } catch (e: Throwable) {
                            if (firstError == null) firstError = e
                        }
                    }
                    if (all.isEmpty() && firstError != null) throw firstError
                    val links = all.toList()
                    runOnUiThread {
                        subscriptionAgeText.text = "بروزرسانی شد: ${links.size} کانفیگ از ${urls.size} اشتراک • ${SubscriptionCache.ageLabel(this)}"
                        appendLog("[Subscription] Refreshed: ${links.size} nodes from ${urls.size} subscription(s)")
                        lastPingResults = null
                    }
                } catch (e: Throwable) {
                    runOnUiThread {
                        subscriptionAgeText.text = "خطا: ${ErrorTranslator.translate(e.message)}"
                    }
                }
            }.start()
        }

        VpnState.onLog = { line -> runOnUiThread { appendLog(line) } }

        VpnState.onStatusChanged = { connected, text ->
            runOnUiThread {
                vpnStatusText.text = "VPN: $text"
                nodeInfoText.text = VpnState.currentNodeInfo
                if (connected) {
                    SmartConnect.launching = false
                    setMainConnectedUi()
                    startConnectionTimer()
                } else {
                    stopConnectionTimer()
                    if (text == "خاموش" || text.startsWith("خطا") || text.startsWith("اتصال قطع")) {
                        SmartConnect.launching = false
                        if (!SmartConnect.running) setMainDisconnectedUi()
                    }
                }
            }
        }

        menuButton.setOnClickListener { drawerLayout.openDrawer(GravityCompat.END) }
        serverBar.setOnClickListener { openDetailPage(pageSubscription, "کانفیگ‌ها و اشتراک‌ها") }
        detailBackButton.setOnClickListener { detailOverlay.visibility = View.GONE }

        menuSubscription.setOnClickListener { openDetailPage(pageSubscription, "کانفیگ‌ها و اشتراک‌ها") }
        menuConnection.setOnClickListener { openDetailPage(pageConnection, "تنظیمات") }
        menuTest.setOnClickListener { openDetailPage(pageTest, "تست اتصال و پینگ") }
        menuCore.setOnClickListener { openDetailPage(pageCore, "کنترل هسته Xray") }
        menuLog.setOnClickListener { openDetailPage(pageLog, "لاگ زنده هسته") }
        menuUpdate.setOnClickListener { openDetailPage(pageUpdate, "بروزرسانی برنامه") }
        menuAbout.setOnClickListener { openDetailPage(pageAbout, "درباره MyVPN") }
        menuBackup.setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.END)
            startActivity(Intent(this, BackupActivity::class.java))
        }
        menuNodes.setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.END)
            hubLauncher.launch(Intent(this, HubActivity::class.java))
        }
        menuSplit.setOnClickListener {
            drawerLayout.closeDrawer(GravityCompat.END)
            startActivity(Intent(this, SplitTunnelActivity::class.java))
        }

        powerButton.setOnClickListener { toggleVpn() }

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
            nodeInfoText.text = "اتصال هوشمند"
            nodeDetailText.text = "هنوز کانفیگی انتخاب نشده"
            testResultText.text = "نتیجه تست اتصال: -"
            pingResultText.text = "پینگ کانفیگ: -"
            pingAllResultsText.text = "روی «پینگ همه» بزنید؛ سپس روی هر کانفیگ بزنید تا وصل شوید."
            pingAllResultsContainer.removeAllViews()
            lastParsed = null
            lastPingResults = null
            updateStatusChips()
            updateSubscriptionAge()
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

        pingAllButton.setOnClickListener { pingAllNodes() }

        connectFastestButton.setOnClickListener {
            val results = lastPingResults
            if (results.isNullOrEmpty()) {
                Toast.makeText(this, "اول یک بار «پینگ همه» را بزن", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val alive = results.filter { it.success }
            val best = alive.firstOrNull()
            val bestMs = best?.pingMs ?: 0L
            // کانفیگ علاقه‌مندی اگر پینگش خیلی بدتر از بهترین نبود اولویت دارد
            val favPick = alive.firstOrNull {
                NodeStore.isFavorite(this, NodeStore.key(it.address, it.port)) &&
                    (it.pingMs ?: Long.MAX_VALUE) <= bestMs * 2 + 150
            }
            val fastest = favPick ?: best
            if (fastest == null) {
                Toast.makeText(this, "هیچ کانفیگی جواب نداد", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val raw = linkInput.text.toString().trim()
            if (raw.isEmpty()) return@setOnClickListener
            connectToNodeIndex(raw, fastest.linkIndex)
        }

        btnStop.setOnClickListener {
            stopVpnNow()
            appendLog("[UI] درخواست توقف کامل VPN ارسال شد")
        }

        checkUpdateButton.setOnClickListener { autoCheckAndDownload(manual = true) }

        installUpdateButton.setOnClickListener {
            val apk = downloadedApk
            if (apk != null && apk.exists()) attemptInstall(apk)
            else updateStatusText.text = "فایل APK دانلود نشده است"
        }

        if (!autoCheckDone) {
            autoCheckDone = true
            autoCheckAndDownload(manual = false)
        }
    }

    private fun getCurrentProfileId(): String {
        return when (fragmentProfileGroup.checkedButtonId) {
            R.id.profileOff -> "off"
            R.id.profileSoft -> "soft"
            R.id.profileSevere -> "severe"
            R.id.profileAggressive -> "aggressive"
            else -> "normal"
        }
    }

    private fun updateSubscriptionAge() {
        try {
            val links = SubscriptionCache.load(this)
            if (links.isEmpty()) {
                subscriptionAgeText.text = "کش خالی است؛ یک لینک اشتراک را بروزرسانی کنید"
            } else {
                subscriptionAgeText.text = "${links.size} کانفیگ ذخیره‌شده • آخرین بروزرسانی: ${SubscriptionCache.ageLabel(this)}"
            }
        } catch (_: Throwable) {
            subscriptionAgeText.text = "-"
        }
    }

    private fun updateStatusChips() {
        val profileId = getCurrentProfileId()
        val profile = FragmentProfiles.getById(profileId)
        val fragOn = FragmentProfiles.enabled(profileId)
        val failoverOn = autoFailoverCheck.isChecked

        chipFragmentText.text = "Fragment: ${profile.displayName}"
        chipFragmentText.setTextColor(if (fragOn) c(R.color.ok_text) else c(R.color.chip_off))

        chipFailoverText.text = if (failoverOn) "Failover: روشن" else "Failover: خاموش"
        chipFailoverText.setTextColor(if (failoverOn) c(R.color.ok_text) else c(R.color.chip_off))
    }

    private fun dpToPx(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun pingAllNodes() {
        val raw = linkInput.text.toString().trim()
        if (raw.isEmpty()) {
            Toast.makeText(this, "لطفاً ابتدا لینک اشتراک یا کانفیگ را وارد کنید", Toast.LENGTH_LONG).show()
            return
        }
        pingAllResultsText.text = "در حال پینگ همه کانفیگ‌ها..."
        pingAllResultsContainer.removeAllViews()
        connectFastestButton.isEnabled = false

        Thread {
            try {
                val links = ConfigBuilder.extractAllLinksWithCache(this, raw)
                val sorted = ConfigBuilder.sortLinks(links)
                if (sorted.isEmpty()) {
                    runOnUiThread { pingAllResultsText.text = "کانفیگی پیدا نشد" }
                    return@Thread
                }
                runOnUiThread { pingAllResultsText.text = "در حال پینگ ${sorted.size} کانفیگ..." }

                val results = NodePinger.pingAll(sorted, 3000)
                lastPingResults = results
                NodeStore.savePings(this, results)

                runOnUiThread {
                    pingAllResultsText.text = "این تست فقط باز بودن پورت TCP را می‌سنجد؛ سلامت پروکسی پس از اتصال بررسی می‌شود:"
                    pingAllResultsContainer.removeAllViews()

                    val aliveCount = results.count { it.success }
                    chipPingText.text = "TCP: ${results.firstOrNull { it.success }?.pingMs ?: "-"} ms • پورت باز $aliveCount/${results.size}"
                    chipPingText.setTextColor(
                        if (aliveCount > 0) c(R.color.ok_text) else c(R.color.err_text)
                    )

                    val ordered = results.sortedByDescending {
                        NodeStore.isFavorite(this@MainActivity, NodeStore.key(it.address, it.port))
                    }
                    for ((displayIndex, r) in ordered.withIndex()) {
                        val nodeKey = NodeStore.key(r.address, r.port)
                        val row = LinearLayout(this@MainActivity).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(16, 14, 16, 14)
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { setMargins(0, 0, 0, 8) }
                            background = GradientDrawable().apply {
                                setColor(if (r.success) c(R.color.ok_bg) else c(R.color.err_bg))
                                cornerRadius = 12f
                                setStroke(1, if (r.success) c(R.color.ok_stroke) else c(R.color.err_stroke))
                            }
                            isClickable = true
                            setOnClickListener {
                                appendLog("[PingAll] User selected node ${r.linkIndex + 1}: ${r.address}:${r.port}")
                                connectToNodeIndex(raw, r.linkIndex)
                            }
                        }

                        val icon = TextView(this@MainActivity).apply {
                            text = if (r.success) "✅" else "❌"
                            textSize = 16f
                            layoutParams = LinearLayout.LayoutParams(dpToPx(28), LinearLayout.LayoutParams.WRAP_CONTENT)
                        }
                        val info = TextView(this@MainActivity).apply {
                            text = "${displayIndex + 1}. ${r.protocol} • ${r.address}:${r.port}"
                            textSize = 13f
                            setTextColor(c(R.color.text_dark))
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        val latency = TextView(this@MainActivity).apply {
                            val lastGood = NodeStore.lastGoodPing(this@MainActivity, nodeKey)
                            text = if (r.success) "TCP ${r.pingMs} ms"
                            else if (lastGood != null) "پورت بسته (آخرین: $lastGood ms)"
                            else "پورت بسته/خطا"
                            textSize = 13f
                            setTypeface(typeface, Typeface.BOLD)
                            setTextColor(if (r.success) c(R.color.ok_text) else c(R.color.err_text))
                        }
                        val star = TextView(this@MainActivity).apply {
                            text = if (NodeStore.isFavorite(this@MainActivity, nodeKey)) "⭐" else "☆"
                            textSize = 18f
                            setPadding(dpToPx(8), 0, dpToPx(4), 0)
                            isClickable = true
                            setOnClickListener {
                                val nowFav = NodeStore.toggleFavorite(this@MainActivity, nodeKey)
                                text = if (nowFav) "⭐" else "☆"
                                appendLog("[Nodes] $nodeKey " + (if (nowFav) "به علاقه‌مندی‌ها اضافه شد" else "از علاقه‌مندی‌ها حذف شد"))
                            }
                        }
                        row.addView(icon); row.addView(info); row.addView(latency); row.addView(star)
                        pingAllResultsContainer.addView(row)
                    }

                    connectFastestButton.isEnabled = aliveCount > 0
                    appendLog("[PingAll] Done: ${results.size} nodes, $aliveCount TCP ports reachable (proxy not verified)")
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    pingAllResultsText.text = "خطا: ${e.message}"
                    appendLog("[PingAll] Error: ${e.message}")
                }
            }
        }.start()
    }

    private fun connectToNodeIndex(raw: String, index: Int) {
        VpnState.lastManualNodeSelectionAtMs = android.os.SystemClock.elapsedRealtime()
        detailOverlay.visibility = View.GONE
        if (VpnState.connected || XrayManager.isRunning) {
            stopVpnNow()
        }
        statusBadge.text = "در حال اتصال"
        disconnectHintText.text = "در حال اتصال به کانفیگ انتخابی..."

        Thread {
            try {
                Thread.sleep(400)
                val parsed = ConfigBuilder.parseWithIndex(this, raw, index, getCurrentProfileId())
                lastParsed = parsed

                VpnState.currentInput = raw
                VpnState.currentNodeIndex = index
                VpnState.currentFragmentProfile = getCurrentProfileId()
                VpnState.totalNodes = parsed.totalNodes
                VpnState.currentNodeInfo = "${parsed.protocol} • ${parsed.address}:${parsed.port}"

                File(filesDir, "xray_config.json").writeText(parsed.configJson)

                runOnUiThread {
                    nodeInfoText.text = VpnState.currentNodeInfo
                    nodeDetailText.text = "کانفیگ ${parsed.nodeIndex} از ${parsed.totalNodes} • ${parsed.protocol}\n${parsed.address}:${parsed.port}"
                    appendLog("[Config] Selected node ${index + 1}/${parsed.totalNodes}: ${parsed.address}:${parsed.port}")

                    val prepareIntent = VpnService.prepare(this)
                    if (prepareIntent != null) vpnPermissionLauncher.launch(prepareIntent)
                    else launchVpnService()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    setMainDisconnectedUi()
                    nodeInfoText.text = "خطا: ${e.message}"
                    appendLog("[Error] ${e.message}")
                }
            }
        }.start()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED
            ) {
                try { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 100) } catch (_: Throwable) {}
            }
        }
    }

    private fun openDetailPage(page: View, title: String) {
        drawerLayout.closeDrawer(GravityCompat.END)
        pageSubscription.visibility = View.GONE
        pageConnection.visibility = View.GONE
        pageTest.visibility = View.GONE
        pageCore.visibility = View.GONE
        pageLog.visibility = View.GONE
        pageUpdate.visibility = View.GONE
        pageAbout.visibility = View.GONE
        page.visibility = View.VISIBLE
        detailTitleText.text = title
        detailOverlay.visibility = View.VISIBLE
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            detailOverlay.visibility == View.VISIBLE -> detailOverlay.visibility = View.GONE
            drawerLayout.isDrawerOpen(GravityCompat.END) -> drawerLayout.closeDrawer(GravityCompat.END)
            else -> super.onBackPressed()
        }
    }

    private fun toggleVpn() {
        if (SmartConnect.running) {
            SmartConnect.cancelled = true
            appendLog("[Smart] لغو جستجوی کانفیگ...")
            return
        }
        if (SmartConnect.launching || VpnState.connected || XrayManager.isRunning) {
            SmartConnect.launching = false
            stopVpnNow()
            return
        }
        var raw = linkInput.text.toString().trim()
        if (raw.isEmpty()) {
            raw = prefs.getString("saved_link", "")?.trim() ?: ""
            if (raw.isNotEmpty()) linkInput.setText(raw)
        }
        if (raw.isEmpty()) {
            Toast.makeText(this, "ابتدا از منوی کنار، لینک اشتراک یا VLESS/VMess را وارد کنید", Toast.LENGTH_LONG).show()
            openDetailPage(pageSubscription, "کانفیگ‌ها و اشتراک‌ها")
            return
        }
        if (prefs.getBoolean("smart_connect", true)) smartConnect(raw) else prepareAndStartVpn(rotate = false)
    }

    // اتصال هوشمند: کانفیگ‌های اشتراک را تست واقعی می‌کند و فقط روی کانفیگ سالم وصل می‌شود.
    // برای یک لینک تکی، همان روند عادی اجرا می‌شود.
    private fun smartConnect(raw: String) {
        VpnState.lastManualNodeSelectionAtMs = android.os.SystemClock.elapsedRealtime()
        setMainSearchingUi()
        SmartConnect.lastPercent = 3
        SmartConnect.lastMessage = "اتصال هوشمند: در حال آماده‌سازی..."
        nodeInfoText.text = SmartConnect.lastMessage
        appendLog("[Smart] شروع اتصال هوشمند")
        SmartConnect.running = true
        Thread {
            try {
                val links = ConfigBuilder.extractAllLinksWithCache(this, raw)
                if (links.size <= 1) {
                    SmartConnect.running = false
                    runOnUiThread { prepareAndStartVpn(rotate = false) }
                    return@Thread
                }
                val found = SmartConnect.find(
                    this, raw, getCurrentProfileId(), 20,
                    { msg ->
                        SmartConnect.lastMessage = msg
                        runOnUiThread { nodeInfoText.text = msg }
                    },
                    { line -> runOnUiThread { appendLog(line) } },
                    { pct ->
                        SmartConnect.lastPercent = pct
                        runOnUiThread { setSearchProgress(pct) }
                    }
                )
                if (found == null) {
                    val wasCancelled = SmartConnect.cancelled
                    runOnUiThread {
                        setMainDisconnectedUi()
                        nodeInfoText.text = if (wasCancelled) "جستجو لغو شد"
                        else "هیچ کانفیگی با اینترنت واقعی پیدا نشد"
                        appendLog(
                            if (wasCancelled) "[Smart] لغو شد"
                            else "[Smart] کانفیگ سالمی پیدا نشد؛ اشتراک را بروزرسانی کنید یا بعداً دوباره تلاش کنید"
                        )
                    }
                    return@Thread
                }
                val parsed = found.parsed
                lastParsed = parsed
                VpnState.currentInput = raw
                VpnState.currentNodeIndex = parsed.nodeIndex - 1
                VpnState.lastManualNodeSelectionAtMs = android.os.SystemClock.elapsedRealtime()
                VpnState.currentFragmentProfile = getCurrentProfileId()
                VpnState.totalNodes = parsed.totalNodes
                VpnState.currentNodeInfo = "${parsed.protocol} • ${parsed.address}:${parsed.port}"
                File(filesDir, "xray_config.json").writeText(parsed.configJson)

                runOnUiThread {
                    nodeInfoText.text = VpnState.currentNodeInfo
                    nodeDetailText.text = "کانفیگ ${parsed.nodeIndex} از ${parsed.totalNodes} • ${parsed.protocol}\n${parsed.address}:${parsed.port}"
                    pingResultText.text = "پینگ کانفیگ: -"
                    appendLog("[Smart] اتصال به ${parsed.address}:${parsed.port}")
                    SmartConnect.lastPercent = 92
                    SmartConnect.lastMessage = "در حال راه‌اندازی اتصال..."
                    SmartConnect.launching = true
                    setSearchProgress(92)
                    val prepareIntent = VpnService.prepare(this)
                    if (prepareIntent != null) vpnPermissionLauncher.launch(prepareIntent)
                    else launchVpnService()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    setMainDisconnectedUi()
                    nodeInfoText.text = "خطا: ${ErrorTranslator.translate(e.message)}"
                    appendLog("[Smart] خطا: ${e.javaClass.simpleName}: ${e.message}")
                }
            } finally {
                SmartConnect.running = false
            }
        }.start()
    }

    private fun stopVpnNow() {
        val stopIntent = Intent(this, MyVpnService::class.java).apply { action = MyVpnService.ACTION_STOP }
        startService(stopIntent)
        stopConnectionTimer()
        setMainDisconnectedUi()
        appendLog("[VPN] درخواست قطع VPN ارسال شد")
    }

    private fun c(id: Int): Int = ContextCompat.getColor(this, id)

    private fun scheduleSubscriptionRefresh() {
        try {
            val request = PeriodicWorkRequestBuilder<SubscriptionRefreshWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .build()
            WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
                "subscription_refresh", ExistingPeriodicWorkPolicy.KEEP, request
            )
        } catch (_: Throwable) {}
    }

    private fun setMainConnectedUi() {
        powerRingView.setMode(PowerRingView.Mode.CONNECTED)
        findViewById<View>(R.id.powerRing)?.setBackgroundResource(R.drawable.bg_power_outer_on)
        powerButton.setBackgroundResource(R.drawable.bg_power_inner_on)
        powerButton.imageTintList = ColorStateList.valueOf(c(R.color.power_icon_on))
        statusBadge.text = "متصل"
        statusDot.background?.mutate()?.setTint(c(R.color.dot_on))
        disconnectHintText.text = "برای قطع اتصال لمس کنید"
    }

    private fun setMainDisconnectedUi() {
        powerRingView.setMode(PowerRingView.Mode.IDLE)
        connectionTimeText.text = "00:00:00"
        findViewById<View>(R.id.powerRing)?.setBackgroundResource(R.drawable.bg_power_outer)
        powerButton.setBackgroundResource(R.drawable.bg_power_inner)
        powerButton.imageTintList = ColorStateList.valueOf(c(R.color.power_icon_off))
        statusBadge.text = "قطع"
        statusDot.background?.mutate()?.setTint(c(R.color.dot_off))
        disconnectHintText.text = "برای اتصال لمس کنید"
    }

    private fun uidRx(): Long {
        val v = TrafficStats.getUidRxBytes(android.os.Process.myUid())
        return if (v >= 0L) v else TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
    }

    private fun uidTx(): Long {
        val v = TrafficStats.getUidTxBytes(android.os.Process.myUid())
        return if (v >= 0L) v else TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
    }

    private fun showIdleTotals() {
        val today = TrafficLog.today(this)
        downloadTotalText.text = "جلسه: 0 B\nامروز: ${TrafficLog.format(today.first)}"
        uploadTotalText.text = "جلسه: 0 B\nامروز: ${TrafficLog.format(today.second)}"
    }

    private fun startConnectionTimer() {
        if (connectedAtMs == 0L) {
            connectedAtMs = System.currentTimeMillis()
            baseRxBytes = uidRx()
            baseTxBytes = uidTx()
            lastRxBytes = baseRxBytes
            lastTxBytes = baseTxBytes
            lastStatsTimeMs = System.currentTimeMillis()
            handler.removeCallbacks(timerRunnable)
            handler.post(timerRunnable)
        }
    }

    private fun stopConnectionTimer() {
        connectedAtMs = 0L
        handler.removeCallbacks(timerRunnable)
        connectionTimeText.text = "00:00:00"
        downloadSpeedText.text = "0.00 MB/s"
        uploadSpeedText.text = "0.00 MB/s"
        showIdleTotals()
    }

    // ترافیک خود برنامه (Xray) = ترافیک واقعی عبوری از پروکسی؛ شمارنده کل دستگاه دوبار حساب می‌کرد (tun و شبکه اصلی)
    private fun updateTrafficSpeeds() {
        val now = System.currentTimeMillis()
        val rx = uidRx()
        val tx = uidTx()
        val dt = (now - lastStatsTimeMs).coerceAtLeast(1) / 1000.0
        val dRx = (rx - lastRxBytes).coerceAtLeast(0L)
        val dTx = (tx - lastTxBytes).coerceAtLeast(0L)
        if (lastStatsTimeMs > 0 && dt > 0) {
            val downMb = (dRx / 1048576.0) / dt
            val upMb = (dTx / 1048576.0) / dt
            downloadSpeedText.text = String.format(Locale.US, "%.2f MB/s", downMb)
            uploadSpeedText.text = String.format(Locale.US, "%.2f MB/s", upMb)
        }
        TrafficLog.add(this, dRx, dTx)
        val today = TrafficLog.today(this)
        downloadTotalText.text = "جلسه: ${TrafficLog.format((rx - baseRxBytes).coerceAtLeast(0L))}\nامروز: ${TrafficLog.format(today.first)}"
        uploadTotalText.text = "جلسه: ${TrafficLog.format((tx - baseTxBytes).coerceAtLeast(0L))}\nامروز: ${TrafficLog.format(today.second)}"
        lastRxBytes = rx
        lastTxBytes = tx
        lastStatsTimeMs = now
    }

    // ---------- حالت گرافیکی «در حال اتصال» (اتصال هوشمند) ----------
    private fun setSearchProgress(percent: Int) {
        val p = percent.coerceIn(0, 100)
        powerRingView.setProgress(p)
        connectionTimeText.text = "$p%"
    }

    private fun setMainSearchingUi() {
        findViewById<View>(R.id.powerRing)?.setBackgroundResource(R.drawable.bg_power_outer_search)
        powerButton.setBackgroundResource(R.drawable.bg_power_inner_search)
        powerButton.imageTintList = ColorStateList.valueOf(c(R.color.power_icon_on))
        statusBadge.text = "در حال اتصال..."
        statusDot.background?.mutate()?.setTint(c(R.color.dot_search))
        powerRingView.setMode(PowerRingView.Mode.SEARCHING)
        setSearchProgress(3)
        disconnectHintText.text = "برای لغو بزنید"
    }

    private fun pingSelectedNode() {
        val parsed = lastParsed
        if (parsed == null) {
            pingResultText.text = "پینگ کانفیگ: ابتدا یک کانفیگ را روشن یا انتخاب کن"
            return
        }
        pingResultText.text = "پینگ کانفیگ: در حال اندازه‌گیری..."
        Thread {
            val start = System.currentTimeMillis()
            try {
                Socket().use { s -> s.connect(InetSocketAddress(parsed.address, parsed.port), 3000) }
                val ms = System.currentTimeMillis() - start
                runOnUiThread {
                    pingResultText.text = "پینگ کانفیگ (${parsed.address}:${parsed.port}): ${ms} ms ✅"
                    chipPingText.text = "Ping: ${ms} ms"
                    chipPingText.setTextColor(c(R.color.ok_text))
                    appendLog("[Ping] ${parsed.address}:${parsed.port} -> ${ms}ms")
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    pingResultText.text = "پینگ کانفیگ ❌ ${ErrorTranslator.translate(e.message)}"
                    chipPingText.text = "Ping: timeout"
                    chipPingText.setTextColor(c(R.color.err_text))
                    appendLog("[Ping] FAILED ${parsed.address}:${parsed.port} -> ${e.message}")
                }
            }
        }.start()
    }

    private fun prepareAndStartVpn(rotate: Boolean) {
        val raw = linkInput.text.toString().trim()
        if (raw.isEmpty()) {
            nodeInfoText.text = "اتصال هوشمند"
            Toast.makeText(this, "لطفاً ابتدا لینک VLESS/VMess/Trojan/SS یا لینک اشتراک را وارد کنید", Toast.LENGTH_LONG).show()
            openDetailPage(pageSubscription, "کانفیگ‌ها و اشتراک‌ها")
            return
        }
        statusBadge.text = "در حال اتصال"
        disconnectHintText.text = "در حال آماده‌سازی کانفیگ..."
        appendLog("[VPN] Parsing config for full VPN...")

        Thread {
            try {
                val parsed = ConfigBuilder.parse(this, raw, getCurrentProfileId(), rotate)
                lastParsed = parsed

                VpnState.currentInput = raw
                VpnState.currentNodeIndex = parsed.nodeIndex - 1
                VpnState.lastManualNodeSelectionAtMs = android.os.SystemClock.elapsedRealtime()
                VpnState.currentFragmentProfile = getCurrentProfileId()
                VpnState.totalNodes = parsed.totalNodes
                VpnState.currentNodeInfo = "${parsed.protocol} • ${parsed.address}:${parsed.port}"

                File(filesDir, "xray_config.json").writeText(parsed.configJson)

                runOnUiThread {
                    nodeInfoText.text = VpnState.currentNodeInfo
                    nodeDetailText.text = "کانفیگ ${parsed.nodeIndex} از ${parsed.totalNodes} • ${parsed.protocol}\n${parsed.address}:${parsed.port}"
                    pingResultText.text = "پینگ کانفیگ: -"
                    appendLog("[Config] Selected ${parsed.address}:${parsed.port} (${parsed.protocol})")

                    val prepareIntent = VpnService.prepare(this)
                    if (prepareIntent != null) vpnPermissionLauncher.launch(prepareIntent)
                    else launchVpnService()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    setMainDisconnectedUi()
                    nodeInfoText.text = "خطا: ${ErrorTranslator.translate(e.message)}"
                    appendLog("[Error] ${e.message}")
                }
            }
        }.start()
    }

    private fun launchVpnService() {
        val intent = Intent(this, MyVpnService::class.java).apply { action = MyVpnService.ACTION_START }
        ContextCompat.startForegroundService(this, intent)
        statusBadge.text = "در حال اتصال"
        vpnStatusText.text = "VPN: در حال اتصال..."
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
                        if (existing != null && existing.exists()) {
                            downloadedApk = existing
                            installUpdateButton.visibility = View.VISIBLE
                            updateProgress.visibility = View.VISIBLE
                            updateProgress.isIndeterminate = false
                            updateProgress.progress = 100
                            updateStatusText.text = "آپدیت ${info.tagName} قبلاً دانلود شده؛ روی «نصب آپدیت» بزن"
                            attemptInstall(existing)
                        } else downloadUpdate(info)
                    } else {
                        updateStatusText.text = "برنامه به‌روز است ✅ (آخرین نسخه: ${info.tagName})"
                        if (existing != null && existing.exists()) {
                            downloadedApk = existing
                            installUpdateButton.visibility = View.VISIBLE
                        }
                    }
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    updateStatusText.text = "بررسی آپدیت ناموفق: ${e.message}"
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
        Thread {
            try {
                val apk = UpdateManager.downloadApk(this, info) { pct ->
                    runOnUiThread {
                        if (pct < 0) updateProgress.isIndeterminate = true
                        else {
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
                    attemptInstall(apk)
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    updateProgress.isIndeterminate = false
                    updateStatusText.text = "خطا در دانلود آپدیت: ${e.message}"
                }
            }
        }.start()
    }

    private fun attemptInstall(apk: File) {
        if (UpdateManager.signaturesMatch(this, apk) == false) {
            val installed = UpdateManager.certShort(UpdateManager.installedCerts(this))
            val fresh = UpdateManager.certShort(UpdateManager.apkCerts(this, apk))
            updateStatusText.text = "امضای نسخه جدید ($fresh) با نسخه نصب‌شده ($installed) فرق دارد و اندروید اجازه به‌روزرسانی نمی‌دهد. " +
                "یک بار برنامه را حذف کنید و نسخه جدید را نصب کنید؛ از آن به بعد به‌روزرسانی‌ها کار می‌کنند."
            appendLog("[Update] Signature mismatch: installed=$installed new=$fresh")
            return
        }
        if (!UpdateManager.canInstallPackages(this)) {
            pendingInstall = true
            updateStatusText.text = "برای نصب خودکار، اجازه «نصب برنامه‌های ناشناس» را به MyVPN بدهید..."
            UpdateManager.openUnknownSourcesSettings(this)
            return
        }
        try {
            val started = UpdateManager.installApk(this, apk)
            if (started) updateStatusText.text = "نصب‌کننده اندروید باز شد؛ لطفاً «نصب/به‌روزرسانی» را بزنید"
            else pendingInstall = true
        } catch (e: Throwable) {
            updateStatusText.text = "خطا در باز کردن نصب‌کننده: ${e.message}"
        }
    }

    override fun onResume() {
        super.onResume()
        val latestLink = prefs.getString("saved_link", "") ?: ""
        if (latestLink != linkInput.text.toString()) linkInput.setText(latestLink)
        updateSubscriptionAge()
        if (pendingInstall) {
            val apk = downloadedApk
            if (apk != null && apk.exists() && UpdateManager.canInstallPackages(this)) {
                pendingInstall = false
                attemptInstall(apk)
            }
        }
        if (VpnState.connected) {
            setMainConnectedUi()
            vpnStatusText.text = "VPN: ${VpnState.statusText}"
            nodeInfoText.text = VpnState.currentNodeInfo
            startConnectionTimer()
            val now = System.currentTimeMillis()
            if (now - lastAutoTestAtMs > 5000) {
                lastAutoTestAtMs = now
                Thread {
                    Thread.sleep(1200)
                    runConnectivityTest()
                }.start()
            }
        } else if (SmartConnect.running || SmartConnect.launching) {
            // اتصال هوشمند هنوز در جریان است؛ نمایش جستجو را بازسازی می‌کنیم، نه ریست به حالت قطع
            setMainSearchingUi()
            setSearchProgress(SmartConnect.lastPercent)
            nodeInfoText.text = SmartConnect.lastMessage
        } else {
            setMainDisconnectedUi()
            stopConnectionTimer()
        }
    }

    private fun runConnectivityTest() {
        if (!XrayManager.isRunning) {
            testResultText.text = "نتیجه تست اتصال: هسته خاموش است؛ اول روشن کن"
            return
        }
        testResultText.text = "نتیجه تست اتصال: در حال تست..."
        Thread {
            try {
                val ip = ProxyTester.testThroughSocks()
                runOnUiThread {
                    testResultText.text = "نتیجه تست اتصال ✅ IP خروجی: $ip"
                    appendLog("[Test] OK: IP=$ip")
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    testResultText.text = "نتیجه تست اتصال ❌ ${ErrorTranslator.translate(e.message)}"
                    appendLog("[Test] FAILED: ${e.message}")
                }
            }
        }.start()
    }

    private fun startWithRotation(rotate: Boolean) {
        val raw = linkInput.text.toString().trim()
        if (raw.isEmpty()) {
            Toast.makeText(this, "لطفاً ابتدا لینک VLESS/VMess/Trojan/SS یا لینک اشتراک را وارد کنید", Toast.LENGTH_LONG).show()
            openDetailPage(pageSubscription, "کانفیگ‌ها و اشتراک‌ها")
            return
        }
        if (VpnState.connected || XrayManager.isRunning) stopVpnNow()

        statusBadge.text = "در حال اتصال"
        disconnectHintText.text = "در حال اتصال هسته..."
        testResultText.text = "نتیجه تست اتصال: -"
        pingResultText.text = "پینگ کانفیگ: -"
        appendLog(if (rotate) "[UI] رفتن به کانفیگ بعدی..." else "[UI] شروع با بهترین کانفیگ...")

        Thread {
            try {
                val parsed = ConfigBuilder.parse(this, raw, getCurrentProfileId(), rotate)
                lastParsed = parsed

                VpnState.currentInput = raw
                VpnState.currentNodeIndex = parsed.nodeIndex - 1
                VpnState.lastManualNodeSelectionAtMs = android.os.SystemClock.elapsedRealtime()
                VpnState.currentFragmentProfile = getCurrentProfileId()
                VpnState.totalNodes = parsed.totalNodes
                VpnState.currentNodeInfo = "${parsed.protocol} • ${parsed.address}:${parsed.port}"

                runOnUiThread {
                    nodeInfoText.text = VpnState.currentNodeInfo
                    nodeDetailText.text = "کانفیگ ${parsed.nodeIndex} از ${parsed.totalNodes} • ${parsed.protocol}\n${parsed.address}:${parsed.port}"
                    appendLog("[Config] Selected ${parsed.address}:${parsed.port} (${parsed.protocol})")
                }

                XrayManager.start(this, parsed.configJson, { ok, msg ->
                    runOnUiThread {
                        if (ok) {
                            setMainConnectedUi()
                            startConnectionTimer()
                            Thread {
                                Thread.sleep(1200)
                                runConnectivityTest()
                            }.start()
                        } else {
                            setMainDisconnectedUi()
                        }
                        appendLog("[Core] $msg")
                    }
                }, { line -> runOnUiThread { appendLog(line) } })
            } catch (e: Throwable) {
                runOnUiThread {
                    setMainDisconnectedUi()
                    nodeInfoText.text = "خطا: ${ErrorTranslator.translate(e.message)}"
                    appendLog("[Error] ${e.message}")
                }
            }
        }.start()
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
