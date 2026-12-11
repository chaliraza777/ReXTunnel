package com.rex.tunnel

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Checks GitHub Releases for a newer ReX Tunnel and reports the version + download page. */
object Update {
    private const val API = "https://api.github.com/repos/chaliraza777/ReXTunnel/releases/latest"
    private const val PAGE = "https://github.com/chaliraza777/ReXTunnel/releases/latest"

    data class Info(val latest: String, val current: String, val newer: Boolean, val url: String, val notes: String)

    private fun ver(s: String): List<Int> =
        Regex("\\d+").findAll(s.removePrefix("v")).map { it.value.toIntOrNull() ?: 0 }.toList().ifEmpty { listOf(0) }

    private fun newer(a: String, b: String): Boolean {
        val x = ver(a); val y = ver(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }; val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    /** Runs on a background thread; calls back on the given [post] (usually the UI thread). */
    fun check(c: Context, post: (Info?) -> Unit) {
        Thread {
            val cur = try { c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
            val info = try {
                val h = URL(API).openConnection() as HttpURLConnection
                h.connectTimeout = 8000; h.readTimeout = 8000
                h.setRequestProperty("Accept", "application/vnd.github+json")
                h.setRequestProperty("User-Agent", "ReXTunnel")
                val body = h.inputStream.bufferedReader().readText()
                val o = JSONObject(body)
                val tag = o.optString("tag_name").ifEmpty { o.optString("name") }
                val page = o.optString("html_url").ifEmpty { PAGE }
                Info(tag.removePrefix("v"), cur, newer(tag, cur), page, o.optString("body").take(1000))
            } catch (e: Throwable) { null }
            Core.main.post { post(info) }
        }.start()
    }
}
