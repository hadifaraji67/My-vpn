package com.example.myvpn

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest

data class UpdateInfo(
    val tagName: String,
    val versionNumber: Int,
    val downloadUrl: String,
    val fileName: String,
    val body: String
)

object UpdateManager {
    private const val REPO = "hadifaraji67/My-vpn"
    private const val API_URL = "https://api.github.com/repos/$REPO/releases/latest"
    private const val RELEASES_LATEST = "https://github.com/$REPO/releases/latest"
    private const val PREFS = "update_prefs"
    private const val KEY_DOWNLOADED_VERSION = "downloaded_version"
    private const val KEY_DOWNLOADED_PATH = "downloaded_path"

    fun currentVersionCode(context: Context): Int {
        return try {
            val pi = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pi.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                pi.versionCode
            }
        } catch (_: Exception) {
            1
        }
    }

    fun currentVersionName(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
    }

    fun checkLatest(): UpdateInfo {
        try {
            val json = httpGetString(API_URL)
            val obj = JSONObject(json)
            val tag = obj.optString("tag_name", "")
            val body = obj.optString("body", "")
            val assets = obj.optJSONArray("assets")
            var downloadUrl = ""
            var fileName = ""
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    val name = a.optString("name")
                    if (name.endsWith(".apk")) {
                        downloadUrl = a.optString("browser_download_url")
                        fileName = name
                        break
                    }
                }
            }
            val ver = parseVersionNumber(tag)
            if (downloadUrl.isEmpty()) {
                val (u, n) = deriveFromTag(tag)
                downloadUrl = u
                fileName = n
            }
            return UpdateInfo(tag, ver, downloadUrl, fileName, body)
        } catch (e: Exception) {
            val tag = resolveLatestTagViaRedirect()
            val ver = parseVersionNumber(tag)
            val (u, n) = deriveFromTag(tag)
            return UpdateInfo(tag, ver, u, n, "")
        }
    }

    private fun resolveLatestTagViaRedirect(): String {
        val conn = URL(RELEASES_LATEST).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        conn.setRequestProperty("User-Agent", "MyVPN-Updater")
        conn.requestMethod = "GET"
        val code = conn.responseCode
        val location = conn.getHeaderField("Location") ?: ""
        conn.disconnect()
        if (code in 300..399 && location.isNotEmpty()) {
            return location.substringAfterLast("/tag/", "")
        }
        throw IllegalStateException("Could not resolve latest release")
    }

    private fun deriveFromTag(tag: String): Pair<String, String> {
        val cleanTag = tag.ifEmpty { "v1.0.1" }
        val fileName = "MyVpn-$cleanTag.apk"
        val url = "https://github.com/$REPO/releases/download/$cleanTag/$fileName"
        return Pair(url, fileName)
    }

    private fun parseVersionNumber(tag: String): Int {
        val m = Regex("(\\d+)$").find(tag.trim())
        return m?.groupValues?.get(1)?.toIntOrNull() ?: 0
    }

    private fun httpGetString(urlStr: String): String {
        val conn = URL(urlStr).openConnection() as HttpURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "MyVPN-Updater")
        conn.setRequestProperty("Accept", "application/vnd.github+json")
        return try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun isValidApk(file: File): Boolean {
        if (!file.exists() || file.length() < 100_000L) return false
        return try {
            java.util.zip.ZipFile(file).use { zf -> zf.getEntry("AndroidManifest.xml") != null }
        } catch (_: Exception) {
            false
        }
    }

    // اگر هسته Xray روشن است، دانلود از طریق پروکسی محلی انجام می‌شود (خود برنامه از تونل VPN مستثنی است)
    private fun openDownloadConnection(urlStr: String): HttpURLConnection {
        val u = URL(urlStr)
        val c = if (XrayManager.isRunning) {
            u.openConnection(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", 10808)))
        } else {
            u.openConnection()
        }
        return c as HttpURLConnection
    }

    fun downloadApk(context: Context, info: UpdateInfo, onProgress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "updates")
        if (!dir.exists()) dir.mkdirs()
        val outFile = File(dir, "update-${info.versionNumber}.apk")
        if (isValidApk(outFile)) {
            onProgress(100)
            saveDownloadedPref(context, info.versionNumber, outFile)
            return outFile
        }
        outFile.delete()
        val partFile = File(dir, "update-${info.versionNumber}.apk.part")
        partFile.delete()

        val conn = openDownloadConnection(info.downloadUrl)
        conn.instanceFollowRedirects = true
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("User-Agent", "MyVPN-Updater")
        try {
            val code = conn.responseCode
            if (code != 200) throw IllegalStateException("دانلود ناموفق بود (HTTP $code)")
            val total = conn.contentLengthLong
            if (total <= 0) onProgress(-1)

            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(8192)
                    var lastPct = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        if (total > 0) {
                            val pct = ((downloaded * 100) / total).toInt()
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
            if (total > 0 && downloaded != total) {
                throw IllegalStateException("دانلود ناقص ماند ($downloaded از $total بایت)")
            }
        } catch (e: Exception) {
            partFile.delete()
            throw e
        } finally {
            conn.disconnect()
        }

        if (!isValidApk(partFile)) {
            partFile.delete()
            throw IllegalStateException("فایل دانلودشده APK معتبر نیست؛ دوباره تلاش کنید")
        }
        if (!partFile.renameTo(outFile)) {
            partFile.delete()
            throw IllegalStateException("ذخیره فایل آپدیت ناموفق بود")
        }
        onProgress(100)
        saveDownloadedPref(context, info.versionNumber, outFile)
        return outFile
    }

    private fun saveDownloadedPref(context: Context, version: Int, file: File) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_DOWNLOADED_VERSION, version)
            .putString(KEY_DOWNLOADED_PATH, file.absolutePath)
            .apply()
    }

    fun getDownloadedApkForVersion(context: Context, versionNumber: Int): File? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedVer = prefs.getInt(KEY_DOWNLOADED_VERSION, -1)
        val path = prefs.getString(KEY_DOWNLOADED_PATH, null)
        if (savedVer == versionNumber && path != null) {
            val f = File(path)
            if (isValidApk(f)) return f
        }
        val candidate = File(File(context.cacheDir, "updates"), "update-$versionNumber.apk")
        return if (isValidApk(candidate)) candidate else null
    }

    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun openUnknownSourcesSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    fun installApk(context: Context, apkFile: File): Boolean {
        if (!apkFile.exists()) return false
        if (!canInstallPackages(context)) {
            openUnknownSourcesSettings(context)
            return false
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        return true
    }

    // ---------- بررسی امضای APK قبل از نصب ----------
    private fun certDigests(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        } ?: return emptySet()
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { sig ->
            md.digest(sig.toByteArray()).joinToString("") { b -> "%02X".format(b) }
        }.toSet()
    }

    private fun signingFlags(): Int =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES

    fun installedCerts(context: Context): Set<String> {
        val info = try {
            context.packageManager.getPackageInfo(context.packageName, signingFlags())
        } catch (_: Throwable) {
            null
        }
        return certDigests(info)
    }

    fun apkCerts(context: Context, apk: File): Set<String> {
        val info = try {
            context.packageManager.getPackageArchiveInfo(apk.absolutePath, signingFlags())
        } catch (_: Throwable) {
            null
        }
        return certDigests(info)
    }

    // true = امضا یکی است، false = فرق دارد (اندروید نصب را رد می‌کند)، null = قابل تشخیص نبود
    fun signaturesMatch(context: Context, apk: File): Boolean? {
        val a = installedCerts(context)
        val b = apkCerts(context, apk)
        if (a.isEmpty() || b.isEmpty()) return null
        return a == b
    }

    fun certShort(certs: Set<String>): String =
        certs.firstOrNull()?.take(8) ?: "?"
}
