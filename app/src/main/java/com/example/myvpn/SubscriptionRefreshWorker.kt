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
        val urls = raw.lines().map { it.trim() }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
        if (urls.isEmpty()) return Result.success()
        var anyFailed = false
        for (url in urls) {
            try {
                val links = ConfigBuilder.extractAllLinks(url)
                if (links.isNotEmpty()) SubscriptionCache.save(applicationContext, url, links)
            } catch (_: Throwable) {
                anyFailed = true
            }
        }
        return if (anyFailed) Result.retry() else Result.success()
    }
}
