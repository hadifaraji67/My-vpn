package com.example.myvpn

import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var statusBadge: TextView
    private lateinit var nodeInfoText: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var linkInput: EditText
    private lateinit var fragCheck: CheckBox

    private val logLines = ArrayDeque<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusBadge = findViewById(R.id.statusBadge)
        nodeInfoText = findViewById(R.id.nodeInfoText)
        logText = findViewById(R.id.logText)
        logScroll = findViewById(R.id.logScroll)
        linkInput = findViewById(R.id.linkInput)
        fragCheck = findViewById(R.id.fragmentCheck)

        val pasteButton = findViewById<Button>(R.id.pasteButton)
        val clearButton = findViewById<Button>(R.id.clearButton)
        val btnStart = findViewById<Button>(R.id.startCoreButton)
        val btnNext = findViewById<Button>(R.id.nextNodeButton)
        val btnStop = findViewById<Button>(R.id.stopCoreButton)

        pasteButton.setOnClickListener {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip
            if (clip != null && clip.itemCount > 0) {
                linkInput.setText(clip.getItemAt(0).coerceToText(this).toString())
            }
        }

        clearButton.setOnClickListener {
            linkInput.setText("")
            nodeInfoText.text = "نود انتخاب‌شده: هنوز شروع نشده"
            appendLog("[UI] کادر ورودی پاک شد")
        }

        btnStart.setOnClickListener { startWithRotation(false) }
        btnNext.setOnClickListener { startWithRotation(true) }

        btnStop.setOnClickListener {
            XrayManager.stop()
            updateStatus("وضعیت: خاموش", false)
            nodeInfoText.text = "نود انتخاب‌شده: متوقف شد"
            appendLog("[UI] هسته خاموش شد")
        }
    }

    private fun startWithRotation(rotate: Boolean) {
        val raw = linkInput.text.toString().trim()
        if (raw.isEmpty()) {
            nodeInfoText.text = "لطفاً ابتدا لینک VLESS/VMess یا لینک اشتراک را وارد کنید"
            return
        }

        if (XrayManager.isRunning) {
            XrayManager.stop()
        }

        updateStatus("وضعیت: در حال آماده‌سازی...", false)
        appendLog(if (rotate) "[UI] رفتن به نود بعدی..." else "[UI] شروع با بهترین نود...")

        Thread {
            try {
                val parsed = ConfigBuilder.parse(raw, fragCheck.isChecked, rotate)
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
            if (connected) getColorCompat(android.R.color.holo_green_dark)
            else getColorCompat(android.R.color.holo_red_dark)
        )
    }

    private fun getColorCompat(resId: Int): Int {
        return androidx.core.content.ContextCompat.getColor(this, resId)
    }

    private fun appendLog(line: String) {
        if (line.isBlank()) return
        logLines.addLast(line)
        while (logLines.size > 120) logLines.removeFirst()
        logText.text = logLines.joinToString("\n")
        logScroll.post { logScroll.fullScroll(ScrollView.FOCUS_DOWN) }
    }

    override fun onDestroy() {
        super.onDestroy()
        XrayManager.stop()
    }
}
