package com.example.myvpn

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class BackupActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_backup)

        val status = findViewById<TextView>(R.id.backupStatusText)
        val text = findViewById<EditText>(R.id.backupText)
        findViewById<ImageButton>(R.id.backupBackButton).setOnClickListener { finish() }

        findViewById<Button>(R.id.backupExportButton).setOnClickListener {
            try {
                val json = BackupManager.export(this)
                text.setText(json)
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("MyVPN backup", json))
                status.text = "پشتیبان ساخته و در کلیپ‌بورد کپی شد. آن را در یادداشت یا پیام‌های ذخیره‌شده نگه دارید."
            } catch (e: Throwable) {
                status.text = "خطا در ساخت پشتیبان: ${e.message}"
            }
        }

        findViewById<Button>(R.id.backupImportButton).setOnClickListener {
            try {
                var json = text.text.toString().trim()
                if (json.isEmpty()) {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val clip = cm.primaryClip
                    if (clip != null && clip.itemCount > 0) {
                        json = clip.getItemAt(0).coerceToText(this).toString().trim()
                    }
                }
                if (json.isEmpty()) {
                    status.text = "متنی برای بازیابی پیدا نشد."
                    return@setOnClickListener
                }
                val n = BackupManager.import(this, json)
                status.text = "$n مقدار بازیابی شد. برنامه را کامل ببندید و دوباره باز کنید تا اعمال شود."
            } catch (e: Throwable) {
                status.text = "بازیابی ناموفق: ${e.message}"
            }
        }
    }
}
