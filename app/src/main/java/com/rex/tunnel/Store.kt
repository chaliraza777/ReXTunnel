package com.rex.tunnel

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class Profile(val id: String, var group: String, var link: String, var ping: Int = -1, var used: Long = 0,
              var usedUp: Long = 0, var usedDown: Long = 0) {   // used = lifetime total; up/down split (older saves have total only)
    val node: Node? get() = Node.parse(link)
}

class Group(val id: String, var name: String, var url: String, var pin: String = "", var up: Long = 0, var down: Long = 0, var total: Long = 0, var expire: Long = 0)

/**
 * Configs, subscription groups and settings, kept in app-private storage.
 * Profiles and groups (server credentials, subscription URLs) are encrypted at rest with an
 * Android Keystore AES-GCM key; older plaintext values are read once and rewritten encrypted.
 */
object Store {
    private fun p(c: Context) = c.getSharedPreferences("rt", Context.MODE_PRIVATE)

    private fun key(): javax.crypto.SecretKey {
        val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry("rex_tunnel_store", null) as? java.security.KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(android.security.keystore.KeyGenParameterSpec.Builder("rex_tunnel_store",
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return gen.generateKey()
    }

    @Volatile private var encWarned = false

    private fun encText(t: String): String = try {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key())
        "enc1:" + android.util.Base64.encodeToString(cipher.iv + cipher.doFinal(t.toByteArray(Charsets.UTF_8)), android.util.Base64.NO_WRAP)
    } catch (e: Exception) {
        // Keystore unavailable: app-private plaintext is the fallback, but never silently.
        if (!encWarned) { encWarned = true; Core.log("Note: encrypted storage unavailable, configs are kept in app-private storage only") }
        t
    }

    private fun decText(t: String): String {
        if (!t.startsWith("enc1:")) return t
        return try {
            val raw = android.util.Base64.decode(t.substring(5), android.util.Base64.NO_WRAP)
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, raw.copyOfRange(0, 12)))
            String(cipher.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
        } catch (e: Exception) { "" }   // never a known value: callers treat "" as missing/corrupt
    }

    private fun secret(c: Context, k: String, d: String): String {
        val raw = try { p(c).getString(k, null) } catch (e: Exception) { null } ?: return d
        if (raw.startsWith("enc1:")) {
            val v = decText(raw)
            if (v.isEmpty() && raw.length > 40) {
                // Undecryptable (key lost / corrupt): keep the blob aside once, so the next save
                // does not permanently overwrite configs that might still be recoverable.
                try { if (p(c).getString(k + "_corrupt", null) == null) p(c).edit().putString(k + "_corrupt", raw).apply() } catch (e: Exception) { }
                Core.log("Note: stored " + k + " could not be decrypted and was kept aside")
            }
            return v
        }
        putSecret(c, k, raw)   // plaintext from an older version: rewrite it encrypted now, not at the next save
        return raw
    }
    private fun putSecret(c: Context, k: String, v: String) = p(c).edit().putString(k, encText(v)).apply()

    /** Random token only this app knows: internal CONNECT/TOGGLE intents carry it, other apps cannot forge it. */
    fun internalToken(c: Context): String {
        var t = secret(c, "itoken", "")
        if (t.isEmpty()) {
            t = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            putSecret(c, "itoken", t)
        }
        return t
    }

    /** Proxy-tethering login (generated once): used only when Settings -> Require password is on. */
    fun shareUser(c: Context) = p(c).getString("share_user", "")?.ifEmpty { "rex" } ?: "rex"
    fun sharePass(c: Context): String {
        var t = secret(c, "share_pass", "")
        if (t.isEmpty()) {
            t = ByteArray(9).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            putSecret(c, "share_pass", t)
        }
        return t
    }

    /** Pure JSON round-trip (unit-tested). Corrupt / half-written entries are dropped, not shown as empty configs. */
    internal fun encodeProfiles(l: List<Profile>): String {
        val a = JSONArray()
        for (x in l) a.put(JSONObject().put("id", x.id).put("g", x.group).put("link", x.link).put("ping", x.ping).put("used", x.used).put("up", x.usedUp).put("down", x.usedDown))
        return a.toString()
    }

    internal fun decodeProfiles(json: String): MutableList<Profile> {
        val a = try { JSONArray(json) } catch (e: Exception) { return mutableListOf() }
        val seen = HashSet<String>()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { Profile(it.optString("id"), it.optString("g", "default").ifEmpty { "default" }, it.optString("link"), it.optInt("ping", -1), it.optLong("used", 0).coerceAtLeast(0),
                it.optLong("up", 0).coerceAtLeast(0), it.optLong("down", 0).coerceAtLeast(0)) }
            .filter { it.id.isNotEmpty() && it.link.isNotEmpty() && seen.add(it.id) }
            .toMutableList()
    }

    fun profiles(c: Context): MutableList<Profile> = decodeProfiles(secret(c, "profiles", "[]"))

    @Synchronized fun saveProfiles(c: Context, l: List<Profile>) = putSecret(c, "profiles", encodeProfiles(l))

    @Synchronized fun add(c: Context, group: String, nodes: List<Node>): Int {
        val l = profiles(c)
        for (n in nodes) l.add(Profile(UUID.randomUUID().toString(), group, n.toLink()))
        saveProfiles(c, l)
        if (selected(c) == null && l.isNotEmpty()) select(c, l.first().id)
        return nodes.size
    }

    /**
     * Subscription refresh: the group's configs become [nodes], but a config that is still
     * there keeps its id (matched by exact link, then by type + name + server), so the chosen
     * config, its usage and the user's order of other groups stay. Ping is kept only for an
     * unchanged link. Returns true when the chosen config was in this group and is gone
     * (then the group's first config is chosen).
     */
    @Synchronized fun replaceGroup(c: Context, group: String, nodes: List<Node>): Boolean {
        val all = profiles(c)
        val sel = p(c).getString("sel", "") ?: ""
        val selWasHere = all.any { it.id == sel && it.group == group }
        val l = mergeGroup(all, group, nodes.map { it.toLink() }, { subKey(it) }) { UUID.randomUUID().toString() }
        saveProfiles(c, l)
        if (l.none { it.id == sel }) {
            (l.firstOrNull { it.group == group } ?: l.firstOrNull())?.let { select(c, it.id) }
            return selWasHere
        }
        return false
    }

    /**
     * Move config [id] by [by] places among the configs of its own group (Int.MIN_VALUE = to the
     * top of its group). Null when it can't move. Pure, unit-tested.
     */
    internal fun moveInGroup(all: List<Profile>, id: String, by: Int, whole: Boolean = false): MutableList<Profile>? {
        val p = all.firstOrNull { it.id == id } ?: return null
        if (whole) {   // Default showing every config: move in the full list
            val l = all.toMutableList(); val i = l.indexOfFirst { it.id == id }
            val j = if (by == Int.MIN_VALUE) 0 else (i + by).coerceIn(0, l.size - 1)
            if (j == i) return null
            l.removeAt(i); l.add(j, p); return l
        }
        val mine = all.filter { it.group == p.group }.toMutableList()
        val i = mine.indexOfFirst { it.id == id }
        val j = if (by == Int.MIN_VALUE) 0 else (i + by).coerceIn(0, mine.size - 1)
        if (j == i) return null
        mine.removeAt(i); mine.add(j, p)
        var k = 0
        return all.map { if (it.group == p.group) mine[k++] else it }.toMutableList()
    }

    /** Same config across refreshes even if one field changed: protocol + name + server. */
    internal fun subKey(link: String): String =
        try { Node.parse(link)?.let { n -> n.type + "|" + n.name + "|" + n.addr + ":" + n.port } } catch (e: Exception) { null } ?: link

    /** Pure merge behind [replaceGroup] (unit-tested). */
    internal fun mergeGroup(all: List<Profile>, group: String, links: List<String>,
                            key: (String) -> String, newId: () -> String): MutableList<Profile> {
        val old = all.filter { it.group == group }
        val byLink = HashMap<String, ArrayDeque<Profile>>()
        val byKey = HashMap<String, ArrayDeque<Profile>>()
        for (p in old) { byLink.getOrPut(p.link) { ArrayDeque() }.add(p); byKey.getOrPut(key(p.link)) { ArrayDeque() }.add(p) }
        val taken = HashSet<String>()
        fun take(m: Map<String, ArrayDeque<Profile>>, k: String): Profile? {
            val q = m[k] ?: return null
            while (q.isNotEmpty()) { val p = q.removeFirst(); if (taken.add(p.id)) return p }
            return null
        }
        val fresh = links.map { link ->
            val p = take(byLink, link) ?: take(byKey, key(link))
            if (p == null) Profile(newId(), group, link)
            else Profile(p.id, group, link, if (p.link == link) p.ping else -1, p.used, p.usedUp, p.usedDown)
        }
        val out = mutableListOf<Profile>()
        var placed = false
        for (p in all) {
            if (p.group != group) out.add(p)
            else if (!placed) { out.addAll(fresh); placed = true }
        }
        if (!placed) out.addAll(fresh)
        return out
    }

    internal fun encodeGroups(l: List<Group>): String {
        val a = JSONArray()
        for (g in l) if (g.id != "default" && g.id.isNotEmpty()) a.put(JSONObject().put("id", g.id).put("name", g.name).put("url", g.url).put("pin", g.pin).put("up", g.up).put("down", g.down).put("total", g.total).put("expire", g.expire))
        return a.toString()
    }

    internal fun decodeGroups(json: String): MutableList<Group> {
        val a = try { JSONArray(json) } catch (e: Exception) { JSONArray() }
        val l = mutableListOf(Group("default", "Default", ""))
        val seen = hashSetOf("default")
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { Group(it.optString("id"), it.optString("name"), it.optString("url"), it.optString("pin"), it.optLong("up").coerceAtLeast(0), it.optLong("down").coerceAtLeast(0), it.optLong("total").coerceAtLeast(0), it.optLong("expire").coerceAtLeast(0)) }
            .filter { it.id.isNotEmpty() && seen.add(it.id) }
            .forEach { l.add(it) }
        return l
    }

    fun groups(c: Context): MutableList<Group> = decodeGroups(secret(c, "groups", "[]"))

    @Synchronized fun saveGroups(c: Context, l: List<Group>) = putSecret(c, "groups", encodeGroups(l))

    /** A subscription link we accept: http(s) with a real host, no spaces. */
    internal fun validSubUrl(u: String): Boolean {
        val s = u.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return false
        val uri = try { java.net.URI(s) } catch (e: Exception) { return false }
        if (!uri.scheme.equals("https", true) && !uri.scheme.equals("http", true)) return false
        if (uri.host.isNullOrEmpty()) return false
        return uri.port == -1 || uri.port in 1..65535
    }

    /**
     * Edit a subscription's name and/or link in place. The group's identity (id, so its
     * configs and tab stay attached) and its usage figures are preserved; a blank name
     * keeps the old one. The pinned panel certificate is kept only while the link still
     * points at the same host — a new host must confirm its own certificate on update.
     * Returns the edited group, or null (nothing changed) for an unknown id / bad link.
     */
    internal fun editGroup(groups: MutableList<Group>, id: String, name: String, url: String): Group? {
        val g = groups.firstOrNull { it.id == id && it.id != "default" } ?: return null
        val u = url.trim()
        if (!validSubUrl(u)) return null
        val host = { s: String -> try { java.net.URI(s).host?.lowercase() } catch (e: Exception) { null } }
        if (host(u) != host(g.url)) g.pin = ""
        g.name = name.trim().ifEmpty { g.name }
        g.url = u
        return g
    }

    /**
     * Cached server-country lookup for the row flag. The preference key is a hash of the
     * host, so no server hostname is stored in plaintext; the value is just code + time.
     */
    fun geoCache(c: Context, host: String): Geo.Cached? =
        Geo.parseCache(str(c, "geo_" + Geo.cacheKey(host), ""), System.currentTimeMillis())

    fun putGeoCache(c: Context, host: String, code: String?) =
        setStr(c, "geo_" + Geo.cacheKey(host), Geo.encodeCache(code, System.currentTimeMillis()))

    fun selected(c: Context): Profile? { val id = p(c).getString("sel", "") ?: ""; return profiles(c).firstOrNull { it.id == id } }
    fun select(c: Context, id: String) = p(c).edit().putString("sel", id).apply()
    var tab: String = "default"

    /** Add bytes used through a config (kept per config, shown ↑/↓ on its row). */
    @Synchronized fun addUsed(c: Context, id: String, down: Long, up: Long) {
        if (down <= 0 && up <= 0) return
        val l = profiles(c); val x = l.firstOrNull { it.id == id } ?: return
        x.used += down.coerceAtLeast(0) + up.coerceAtLeast(0)
        x.usedDown += down.coerceAtLeast(0); x.usedUp += up.coerceAtLeast(0)
        saveProfiles(c, l)
    }

    /** Daily usage history for the Usage card. Encrypted like profiles:
     *  it contains config display names. Starts empty in v1.0.14 — older
     *  usage is never back-filled into days that were not measured. */
    fun usageHist(c: Context): MutableMap<String, UsageHist.Day> =
        UsageHist.decode(secret(c, "usage_hist", "{}"))

    @Synchronized fun recordUsage(
        c: Context, down: Long, up: Long, sessSec: Long,
        longestSec: Long, peakBps: Long, server: String, proto: String
    ) {
        val hist = usageHist(c)
        UsageHist.record(hist, java.time.LocalDate.now(), down, up, sessSec, longestSec, peakBps, server, proto)
        putSecret(c, "usage_hist", UsageHist.encode(hist))
    }

    @Synchronized fun clearUsageHist(c: Context) = putSecret(c, "usage_hist", "{}")

    fun size(b0: Long): String {
        val b = b0.coerceAtLeast(0)
        if (b < 1024) return "$b B"
        val u = arrayOf("KB", "MB", "GB", "TB"); var v = b / 1024.0; var i = 0
        while (v >= 1024 && i < u.size - 1) { v /= 1024; i++ }
        return (if (v >= 100) "%.0f" else if (v >= 10) "%.1f" else "%.2f").format(v) + " " + u[i]
    }

    /** Per-app choice as stored: package names, this app never among them. */
    internal fun selectedApps(csv: String, pkg: String): List<String> =
        csv.split(",").map { it.trim() }.filter { it.isNotEmpty() && it != pkg }.distinct()

    /** "Only selected apps" with none selected must refuse, not tunnel everything (or this app itself). */
    internal fun onlyModeEmpty(mode: String, csv: String, pkg: String) =
        mode == "only" && selectedApps(csv, pkg).isEmpty()

    fun str(c: Context, k: String, d: String) = try { p(c).getString(k, d) ?: d } catch (e: Exception) { d }
    fun setStr(c: Context, k: String, v: String) = p(c).edit().putString(k, v).apply()
    fun flag(c: Context, k: String, d: Boolean) = try { p(c).getBoolean(k, d) } catch (e: Exception) { d }
    fun setFlag(c: Context, k: String, v: Boolean) = p(c).edit().putBoolean(k, v).apply()
}
