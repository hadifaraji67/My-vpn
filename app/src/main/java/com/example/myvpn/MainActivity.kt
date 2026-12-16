package com.example.myvpn

import android.os.Bundle
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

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
            status.text = "در حال ساخت کانفیگ..."
            try {
                val config = ConfigBuilder.parseLinkOrSub(raw, fragCheck.isChecked)
                XrayManager.start(this, config) { ok, msg ->
                    runOnUiThread {
                        status.text = if (ok) "هسته روشن شد ✅\n$msg" else "خطا ❌\n$msg"
                    }
                }
            } catch (e: Exception) {
                status.text = "خطا در لینک ❌\n${e.message}"
            }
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
