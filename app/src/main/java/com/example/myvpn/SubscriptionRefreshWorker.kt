package com.example.myvpn

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

class SubscriptionRefreshWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    override fun doWork(): Result {
        val raw = applicationContext
            .getSharedPreferences("myvpn_ui_prefs", Context.MODE_PRIVATE)
            .getString("saved_link", "")
            ?.trim()
            ?: ""
        if (!raw.startsWith("http://") && !raw.startsWith("https://")) return Result.success()
        return try {
            val links = ConfigBuilder.extractAllLinks(raw)
            if (links.isNotEmpty()) SubscriptionCache.save(applicationContext, raw, links)
            Result.success()
        } catch (_: Throwable) {
            Result.retry()
        }
    }
}
