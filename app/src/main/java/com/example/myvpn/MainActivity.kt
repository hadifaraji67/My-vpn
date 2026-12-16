package com.example.myvpn

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        status = findViewById(R.id.statusText)
        val btnStart = findViewById<Button>(R.id.startCoreButton)
        val btnStop = findViewById<Button>(R.id.stopCoreButton)

        btnStart.setOnClickListener {
            status.text = "در حال شروع هسته..."
            XrayManager.start(XrayManager.sampleConfig) { ok, msg ->
                runOnUiThread {
                    status.text = if (ok) "هسته روشن شد ✅\n$msg" else "خطا ❌\n$msg"
                }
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
