package com.rex.tunnel

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Locked configs (rext://): the real link is encrypted, server details are hidden in the app,
 * and the owner can add rules (device, expiry, root, sniffers, logs, Wi-Fi).
 * Note: this stops normal users from copying your server, not a determined reverse engineer.
 */
object Lock {
    private fun key(): SecretKeySpec = SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(("rxlock|" + BuildConfig.LOCK_KEY).toByteArray()), "AES")

    fun seal(o: JSONObject): String {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(128, iv))
        val ct = c.doFinal(o.toString().toByteArray())
        return "rext://" + Base64.encodeToString(iv + ct, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun open(link: String): JSONObject? = try {
        val b = Base64.decode(link.trim().removePrefix("rext://").substringBefore('#'), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        JSONObject(String(c.doFinal(b, 12, b.size - 12)))
    } catch (e: Throwable) { null }

    /** Short id of this phone (what a user sends to the config owner for "Lock to device"). */
    fun deviceId(c: Context): String {
        val a = Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID) ?: "x"
        val h = MessageDigest.getInstance("SHA-256").digest(("rexdev|" + a).toByteArray()).joinToString("") { "%02X".format(it) }
        return h.take(4) + "-" + h.substring(4, 8) + "-" + h.substring(8, 12) + "-" + h.substring(12, 16)
    }

    private val ROOT_APPS = listOf("com.topjohnwu.magisk", "io.github.vvb2060.magisk", "io.github.huskydg.magisk", "eu.chainfire.supersu",
        "me.weishu.kernelsu", "com.rifsxd.ksunext", "me.bmax.apatch", "com.koushikdutta.superuser", "com.noshufou.android.su", "com.kingroot.kinguser")
    private val SNIFFERS = listOf("com.guoshi.httpcanary", "com.guoshi.httpcanary.premium", "app.greyshirts.sslcapture", "com.emanuelef.remote_capture",
        "jp.co.taosoftware.android.packetcapture", "com.minhui.networkcapture", "com.minhui.networkcapture.pro", "com.reqable.android",
        "com.egorovandreyrm.pcapremote", "com.packagesniffer.frtparlak", "com.evbadroid.wicap", "com.evbadroid.wicapdemo",
        "com.datatheorem.android.trustkit", "tech.httptoolkit.android.v1", "com.hsv.freeadblockerbrowser.capture", "org.proxydroid",
        "com.charlesproxy.mobile", "com.nma.netmonitor", "io.github.muntashirakon.AppManager.debug")

    private fun has(c: Context, p: String) = try { c.packageManager.getPackageInfo(p, 0); true } catch (e: Exception) { false }

    fun rooted(c: Context): Boolean {
        if (Build.TAGS?.contains("test-keys") == true) return true
        for (p in listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/system/app/Superuser.apk", "/data/local/xbin/su", "/data/local/bin/su", "/system/sd/xbin/su", "/data/adb/magisk", "/data/adb/ksu"))
            if (File(p).exists()) return true
        return ROOT_APPS.any { has(c, it) }
    }

    fun sniffer(c: Context): String? {
        SNIFFERS.firstOrNull { has(c, it) }?.let { return try { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(it, 0)).toString() } catch (e: Exception) { it } }
        if (!System.getProperty("http.proxyHost").isNullOrEmpty()) return "a Wi-Fi proxy"
        return null
    }

    private fun onWifi(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        val nc = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /** This APK is the original build (same signing certificate as the official release). Empty SIG (debug build) = not checked. */
    fun original(c: Context): Boolean {
        val want = BuildConfig.SIG.uppercase()
        if (want.isEmpty()) return true
        return try {
            val pm = c.packageManager
            val certs: Array<out android.content.pm.Signature> = if (Build.VERSION.SDK_INT >= 28) {
                val si = pm.getPackageInfo(c.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES).signingInfo ?: return false
                if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(c.packageName, android.content.pm.PackageManager.GET_SIGNATURES).signatures ?: return false
            }
            certs.any { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02X".format(b) } == want }
        } catch (e: Throwable) { false }
    }

    private fun prop(k: String): String = try {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as? String ?: ""
    } catch (e: Throwable) { "" }

    private val CLONERS = listOf("com.lbe.parallel", "parallel", "com.excelliance", "dualspace", "multiaccount", "multiple", "virtual", "vmos", "sandbox",
        "com.vphonegaga", "io.va.exposed", "com.f1player", "x8zs", "twoaccounts", "clone", "island", "shelter", "app.greyshirts")

    /** Running inside an app cloner / virtual space (VMOS, Parallel Space, Dual Space…) or an emulator. */
    fun virtual(c: Context): String? {
        val dd = c.applicationInfo.dataDir ?: ""
        val ok = Regex("^/data/(user|user_de)/\\d+/" + Regex.escape(c.packageName) + "$").matches(dd) || dd == "/data/data/" + c.packageName ||
            Regex("^/mnt/expand/[^/]+/user/\\d+/" + Regex.escape(c.packageName) + "$").matches(dd)
        if (!ok) return "a cloned / virtual app space"
        val fp = (Build.FINGERPRINT + " " + Build.MODEL + " " + Build.PRODUCT + " " + Build.HARDWARE + " " + Build.BRAND).lowercase()
        if (listOf("vmos", "generic", "goldfish", "ranchu", "vbox", "emulator", "sdk_gphone", "bluestacks", "nox", "ttvm", "andy", "genymotion").any { fp.contains(it) }) return "a virtual phone / emulator"
        if (prop("ro.kernel.qemu") == "1" || prop("ro.boot.qemu") == "1" || prop("ro.vmos.simplest.rom").isNotEmpty() || prop("init.svc.qemud").isNotEmpty()) return "a virtual phone / emulator"
        if (listOf("/data/.bluestacks.prop", "/system/bin/nox-prop", "/system/lib/libvmos.so", "/system/bin/ldinit", "/dev/socket/qemud").any { File(it).exists() }) return "a virtual phone / emulator"
        val me = c.packageName
        if (CLONERS.any { dd.contains(it, true) && !me.contains(it, true) }) return "a cloned / virtual app space"
        return null
    }

    /** null = allowed, else why this locked config may not run here. */
    fun check(c: Context, o: JSONObject): String? {
        if (!original(c)) return "This config only runs in the original ReX Tunnel app"
        if (o.optBoolean("vm")) virtual(c)?.let { return "This config does not run in $it" }
        val exp = o.optLong("exp", 0)
        if (exp > 0 && System.currentTimeMillis() > exp) return "This config expired on " + java.text.DateFormat.getDateInstance().format(java.util.Date(exp))
        val hw = o.optString("hw").trim()
        if (hw.isNotEmpty() && hw.split(",").map { it.trim().uppercase() }.none { it == deviceId(c) }) return "This config is locked to another device"
        if (o.optBoolean("root") && rooted(c)) return "This config does not run on rooted phones"
        if (o.optBoolean("snf")) sniffer(c)?.let { return "Remove $it to use this config" }
        if (o.optBoolean("wifi") && onWifi(c)) return "This config works on mobile data only"
        return null
    }

    fun rules(o: JSONObject): List<String> {
        val l = mutableListOf("Server details hidden", "Original app only")
        if (o.optBoolean("vm")) l.add("No virtual / cloned apps")
        if (o.optString("hw").isNotEmpty()) l.add("Locked to device")
        if (o.optLong("exp") > 0) l.add("Expires " + java.text.DateFormat.getDateInstance().format(java.util.Date(o.optLong("exp"))))
        if (o.optBoolean("root")) l.add("No rooted phones")
        if (o.optBoolean("snf")) l.add("No packet sniffers")
        if (o.optBoolean("log")) l.add("Logs hidden")
        if (o.optBoolean("wifi")) l.add("Mobile data only")
        return l
    }
}
