package com.example.myvpn

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val status = findViewById<TextView>(R.id.statusText)
        val btn = findViewById<Button>(R.id.testButton)

        btn.setOnClickListener {
            status.text = "دکمه کار کرد ✅ (این تست اولیه است)"
        }
    }
}
