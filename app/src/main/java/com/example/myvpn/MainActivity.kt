package com.example.myvpn

import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        status = findViewById(R.id.statusText)
        val linkInput = findViewById<EditText>(R.id.linkInput)
        val fragCheck = findViewById<CheckBox>(R.id.fragmentCheck)
        val btnStart = findViewById<Button>(R.id.startCoreButton)
        val btnStop = findViewById<Button>(R.id.stopCoreButton)

        btnStart.setOnClickListener {
            val raw = linkInput.text.toString().trim()
            if (raw.isEmpty()) {
                status.text = "لطفاً لینک VLESS یا VMess یا لینک اشتراک را وارد کنید"
                return@setOnClickListener
            }
            status.text = "در حال دریافت و ساخت کانفیگ..."
            Thread {
                try {
                    val config = ConfigBuilder.parseLinkOrSub(raw, fragCheck.isChecked)
                    val outboundInfo = Regex("\"address\"\\s*:\\s*\"([^\"]+)\"").find(config)?.groupValues?.get(1) ?: "نامشخص"
                    val portInfo = Regex("\"port\"\\s*:\\s*(\\d+)").find(config)?.groupValues?.get(1) ?: "?"
                    runOnUiThread { status.text = "نود انتخابی: $outboundInfo:$portInfo\nدر حال روشن شدن..." }
                    XrayManager.start(this, config) { ok, msg ->
                        runOnUiThread {
                            status.text = if (ok) "هسته روشن شد ✅\nنود: $outboundInfo:$portInfo\n$msg" else "خطا ❌\n$msg"
                        }
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        status.text = "خطا در لینک ❌\n${e.message}"
                    }
                }
            }.start()
        }

        btnStop.setOnClickListener {
            XrayManager.stop()
            status.text = "هسته خاموش شد"
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        XrayManager.stop()
    }
}
