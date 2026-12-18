package com.rex.tunnel

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/** Checks GitHub Releases for a newer ReX Tunnel and reports the version + download page. */
object Update {
    // NOT /releases/latest: that endpoint skips pre-releases, and with the Settings
    // "Test updates" toggle ON they must be offered too. OFF (default) filters them
    // out in parse(), so users only ever see public releases.
    private const val API = "https://api.github.com/repos/chaliraza777/ReXTunnel/releases?per_page=30"
    private const val PAGE = "https://github.com/chaliraza777/ReXTunnel/releases/latest"

    data class Info(val latest: String, val current: String, val newer: Boolean, val url: String, val notes: String, val published: Long = 0, val apk: String = "")

    private const val DL = "https://github.com/chaliraza777/ReXTunnel/releases/download/"
    /** The release's APK file, only from this repo's own downloads. */
    internal fun apkOf(o: JSONObject): String {
        val a = o.optJSONArray("assets") ?: return ""
        for (i in 0 until a.length()) {
            val x = a.optJSONObject(i) ?: continue
            val u = x.optString("browser_download_url")
            if (x.optString("name").endsWith(".apk", true) && u.startsWith(DL) && !u.contains("/../")) return u
        }
        return ""
    }

    // v1.2.3, 1.2, v0.1.10-beta2 … anything else (dates, words) is not a version.
    private val VER = Regex("""^[vV]?(\d+(?:\.\d+)*)(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""")

    /** Core numbers + pre-release suffix of a version tag, or null when it is not one. */
    internal fun parseVer(s: String): Pair<List<Long>, String>? {
        val m = VER.matchEntire(s.trim()) ?: return null
        val core = m.groupValues[1].split('.').map { it.toLongOrNull() ?: return null }
        if (core.size == 1 && core[0] > 999) return null   // a date/build tag (2026-12-12), not a version
        return core to m.groupValues[2]
    }

    /** -1 / 0 / 1. A release beats its own pre-releases: 1.0.0 > 1.0.0-beta2 > 1.0.0-beta1. */
    internal fun compareVer(a: String, b: String): Int {
        val x = parseVer(a) ?: return if (parseVer(b) == null) 0 else -1
        val y = parseVer(b) ?: return 1
        for (i in 0 until maxOf(x.first.size, y.first.size)) {
            val p = x.first.getOrElse(i) { 0L }; val q = y.first.getOrElse(i) { 0L }
            if (p != q) return if (p > q) 1 else -1
        }
        if (x.second.isEmpty() != y.second.isEmpty()) return if (x.second.isEmpty()) 1 else -1
        // natural order inside the suffix too: beta10 > beta2, rc1 > beta9
        fun chunks(t: String) = Regex("""\d+|\D+""").findAll(t).map { it.value }.toList()
        val xs = chunks(x.second); val ys = chunks(y.second)
        for (i in 0 until maxOf(xs.size, ys.size)) {
            val p = xs.getOrNull(i) ?: return -1; val q = ys.getOrNull(i) ?: return 1
            val pn = p.toLongOrNull(); val qn = q.toLongOrNull()
            val c = if (pn != null && qn != null) pn.compareTo(qn) else p.compareTo(q)
            if (c != 0) return c
        }
        return 0
    }

    internal fun newer(a: String, b: String) = compareVer(a, b) > 0

    /** Only this repo's own pages are ever opened from an update answer. */
    internal fun trustedPage(u: String): String {
        val uri = try { URI(u) } catch (e: Exception) { return PAGE }
        val path = uri.path ?: return PAGE
        val ok = uri.scheme == "https" && uri.host == "github.com" && uri.userInfo == null &&
            (path == "/chaliraza777/ReXTunnel" || path.startsWith("/chaliraza777/ReXTunnel/")) &&
            path.split('/').none { it == ".." || it == "." }
        return if (ok) u else PAGE
    }

    private fun publishedAt(o: JSONObject): Long = try {
        java.time.Instant.parse(o.optString("published_at").ifEmpty { o.optString("created_at") }).toEpochMilli()
    } catch (e: Exception) { 0L }

    private fun infoOf(o: JSONObject, cur: String, includePre: Boolean): Info? {
        if (o.optBoolean("draft")) return null
        if (!includePre && o.optBoolean("prerelease")) return null
        val tag = o.optString("tag_name").trim().ifEmpty { o.optString("name").trim() }
        val v = parseVer(tag) ?: return null
        val latest = v.first.joinToString(".") + if (v.second.isEmpty()) "" else "-" + v.second
        return Info(latest, cur, newer(latest, cur), trustedPage(o.optString("html_url")), o.optString("body").take(1000), publishedAt(o), apkOf(o))
    }

    /**
     * Parse a GitHub releases answer (the list endpoint; a single release object is also
     * accepted). Picks the highest version; pre-releases only when [includePre] (the
     * Settings "Test updates" toggle, default OFF). Null when the answer holds no usable
     * release — the UI must say "could not check", never "latest".
     */
    internal fun parse(body: String, cur: String, includePre: Boolean = false): Info? = if (parseVer(cur) == null) null else try {
        val t = body.trim()
        val list = when {
            t.startsWith("[") -> JSONArray(t).let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
            t.startsWith("{") -> listOf(JSONObject(t))
            else -> listOf()
        }
        // Beta tags are 0.1.x, public tags 1.0.x: plain version order would ALWAYS
        // hide a newer beta behind the older public release (Ali: Test updates ON,
        // beta update never came). So with test updates ON the candidate is the
        // most recently PUBLISHED release, and "newer" is judged by publish time
        // against the installed release's own publish time when it is in the list.
        val eligible = list.mapNotNull { infoOf(it, cur, includePre) }
        val cand = if (includePre) eligible.maxWithOrNull(
            compareBy<Info> { it.published }.thenComparator { a, b -> compareVer(a.latest, b.latest) })
        else eligible.maxWithOrNull { a, b -> compareVer(a.latest, b.latest) }
        if (cand == null) null else {
        val curPub = list.mapNotNull { infoOf(it, cur, true) }
            .firstOrNull { compareVer(it.latest, cur) == 0 }?.published ?: 0L
        // Beta install (0.1.x) whose own release is gone from the list: a public
        // release older than the newest beta in the list is a downgrade, not an update.
        val betaLineAhead = !includePre && (parseVer(cur)?.first?.firstOrNull() ?: 1L) == 0L &&
            list.mapNotNull { infoOf(it, cur, true) }.any { it.published > cand.published && cand.published > 0 }
        val isNewer = cand.latest != cur && !betaLineAhead && when {
            curPub > 0 && cand.published > 0 -> cand.published > curPub
            else -> newer(cand.latest, cur)
        }
        cand.copy(newer = isNewer)
        }
    } catch (e: Throwable) { null }

    /** Public release from github.com/…/releases/latest (no API limit): its tag and APK. */
    internal fun latestFromPage(cur: String): Info? = Net.fetch(PAGE, "ReXTunnel", follow = false) { h ->
        val loc = h.getHeaderField("Location") ?: throw Exception("no redirect")
        infoFromTagUrl(loc, cur)
    }
    internal fun infoFromTagUrl(loc: String, cur: String): Info? {
        val tag = loc.substringAfter("/releases/tag/", "").substringBefore('?').substringBefore('#')
        val v = parseVer(tag) ?: return null
        if (v.second.isNotEmpty() || parseVer(cur) == null) return null
        val latest = v.first.joinToString(".")
        return Info(latest, cur, newer(latest, cur), trustedPage("https://github.com/chaliraza777/ReXTunnel/releases/tag/$tag"), "", 0,
            DL + tag + "/ReXTunnel-" + latest + ".apk")
    }

    const val CHECK_EVERY_MS = 6 * 60 * 60_000L        // auto-check at most every 6 hours
    const val SNOOZE_MS = 24 * 60 * 60_000L            // "Later" snoozes the popup for a day

    /** Auto popup decision (pure): newer + not skipped + not snoozed. Manual check ignores snooze/skip. */
    internal fun shouldPopup(newer: Boolean, latest: String, skipped: String, snoozeUntil: Long, now: Long): Boolean =
        newer && latest != skipped && now >= snoozeUntil

    internal fun checkDue(lastCheck: Long, now: Long): Boolean = now - lastCheck >= CHECK_EVERY_MS

    /** Short clean highlights from release notes markdown (first bullet lines, markup stripped). */
    internal fun highlights(notes: String): String {
        val lines = notes.lines().map { it.trim() }
            .filter { it.startsWith("- ") || it.startsWith("* ") }
            .map { "• " + it.drop(2).replace("**", "").replace("`", "").take(110) }
            .take(4)
        return lines.joinToString("\n")
    }

    /** Runs on a background thread; calls back on the given [post] (usually the UI thread). */
    fun check(c: Context, post: (Info?) -> Unit) {
        Thread {
            val cur = try { c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }
            val test = Store.flag(c, "testupd", false)
            // through the tunnel when the VPN is on (the plain internet can be blocked then), else straight
            val info = try {
                Net.fetch(API, "ReXTunnel") { h ->
                    h.setRequestProperty("Accept", "application/vnd.github+json")
                    if (h.responseCode != 200) throw Exception("HTTP " + h.responseCode)
                    val body = h.inputStream.use { inp ->
                        val out = java.io.ByteArrayOutputStream(); val buf = ByteArray(16384)
                        while (out.size() < 1_048_576) { val k = inp.read(buf, 0, minOf(buf.size, 1_048_576 - out.size())); if (k < 0) break; out.write(buf, 0, k) }
                        String(out.toByteArray(), Charsets.UTF_8)
                    }
                    parse(body, cur, test) ?: throw Exception("no release")
                }
            } catch (e: Throwable) {
                // GitHub's API allows few checks per IP (a shared VPN server runs out): ask the releases page instead
                try { latestFromPage(cur) } catch (e2: Throwable) { null }
            }
            Core.main.post { post(info) }
        }.start()
    }
}
