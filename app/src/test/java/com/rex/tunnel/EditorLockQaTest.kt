package com.rex.tunnel

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QA slice D (editor / import-export / locked): JVM-pure parts only.
 * android.util.Base64 / android.net.Uri paths (vmess/ss/wg/socks link codecs,
 * Lock.seal/open) are exercised in the sandbox harness with stubs, not here,
 * because the Gradle unit-test android.jar stubs throw "not mocked".
 */
class EditorLockQaTest {

    // ---- free Host / SNI validation (EditActivity save gate) ----
    @Test fun hostSniFreeForm() {
        for (ok in listOf("", "example.com", "a.b-c_d.example.org", "localhost", "x",
            "*.example.com", "example.com.", "host.example.com:8080", "[2001:db8::1]",
            "[2001:db8::1]:443", "xn--nxasmq6b.example", "123.45.67.89", "a_b"))
            assertTrue("should allow: $ok", validHostName(ok))
        for (bad in listOf("exa mple.com", "https://example.com", "example.com/path",
            "-bad.com", "bad-.com", "exam ple", "host:abc", "host:123456", "[::1",
            "user@example.com", "exam|ple.com", "*example.com", ".example.com"))
            assertFalse("should reject: $bad", validHostName(bad))
    }

    // ---- locked: rules / expiry / device binding (pure) ----
    @Test fun lockRules() {
        val o = JSONObject().put("root", true).put("hw", "AAAA-BBBB").put("exp", 1893456000000L)
            .put("snf", true).put("log", true).put("wifi", true).put("vm", true)
        val r = Lock.rules(o)
        assertTrue(r.contains("Server details hidden"))
        assertTrue(r.contains("Original app only"))
        assertTrue(r.contains("Locked to device"))
        assertTrue(r.contains("No rooted phones"))
        assertTrue(r.contains("No packet sniffers"))
        assertTrue(r.contains("Logs hidden"))
        assertTrue(r.contains("Mobile data only"))
        assertTrue(r.contains("No virtual / cloned apps"))
        assertEquals(listOf("Server details hidden", "Original app only"), Lock.rules(JSONObject()))
    }

    @Test fun lockExpiry() {
        assertFalse(Lock.expired(0, Long.MAX_VALUE))          // 0 = never
        assertFalse(Lock.expired(1000, 1000))                 // expires strictly after
        assertTrue(Lock.expired(1000, 1001))
    }

    @Test fun lockDeviceBinding() {
        assertTrue(Lock.hwMatches("", "AAAA-BBBB-CCCC-DDDD"))  // unbound
        assertTrue(Lock.hwMatches("AAAA-BBBB-CCCC-DDDD", "AAAA-BBBB-CCCC-DDDD"))
        assertTrue(Lock.hwMatches("aaaabbbbccccdddd", "AAAA-BBBB-CCCC-DDDD"))  // pasted without dashes/lowercase
        assertTrue(Lock.hwMatches("1111-2222, AAAA-BBBB-CCCC-DDDD", "AAAA-BBBB-CCCC-DDDD"))
        assertFalse(Lock.hwMatches("1111-2222-3333-4444", "AAAA-BBBB-CCCC-DDDD"))
        assertFalse(Lock.hwMatches("not-an-id", "AAAA-BBBB-CCCC-DDDD"))  // unusable list fails closed
    }

    @Test fun lockedBlobStaysSealedWhenNotVerified() {
        // Lock.verified is null until armed (and false on a re-signed build):
        // parse must keep only the blob + display name, never server details.
        if (Lock.verified == true) return
        val n = Node.parse("rext://AAAAbbbbCCCC#My%20Locked")
        assertNotNull(n)
        assertEquals("locked", n!!.type)
        assertTrue(n.locked)
        assertEquals("My Locked", n.name)
        assertEquals("", n.addr)
        assertEquals("", n.id)
        assertEquals("rext://AAAAbbbbCCCC", n.toLink())
    }






    // ---- UDP Custom editor line ----
    @Test fun udpLineRoundTrip() {
        val n = Node.parse("udpcustom://udp.example.com:36712@user:pass#QA%20UDP")
        assertNotNull(n)
        assertEquals("udp", n!!.type); assertEquals("udp.example.com", n.addr)
        assertEquals(36712, n.port); assertEquals("user:pass", n.id)
        val m = Node.parse(n.toLink())
        assertEquals(n.addr, m!!.addr); assertEquals(n.port, m.port); assertEquals(n.id, m.id)
        // editor line form (host:1-65535@user:pass) parses, range collapses to the panel port
        val r = Node.parseMany("udp.example.com:1-65535@user:pass").firstOrNull()
        assertNotNull(r); assertEquals(36712, r!!.port)
        assertTrue(Node.parseMany("not a config line").isEmpty())
    }

    // ---- ReX Tunnel locked files: rext://, old files (no format fields) keep working ----
    @Test fun tunnelLockFormat() {
        assertTrue(Lock.formatOk(JSONObject()))                                   // file from an older ReX Tunnel
        assertTrue(Lock.formatOk(JSONObject().put("app", "rextunnel").put("v", Lock.FORMAT_V)))
        assertFalse(Lock.formatOk(JSONObject().put("app", "rexvpn").put("v", 2)))  // another app's file
        assertTrue(Lock.isLockedLink("rext://abc#Name"))
        assertFalse(Lock.isLockedLink("vless://abc"))
        assertFalse(Lock.isLegacyLink("rext://abc#Name"))
    }

    @Test fun tunnelLockSealOpen() {
        val blob = Lock.seal(JSONObject().put("l", "vless://example"))
        assertTrue(blob.startsWith("rext://"))
        val o = Lock.open(blob)
        assertNotNull(o)
        assertEquals("vless://example", o!!.optString("l"))
        val mid = blob.length / 2
        val bad = blob.substring(0, mid) + (if (blob[mid] == 'A') 'B' else 'A') + blob.substring(mid + 1)
        assertNull(Lock.open(bad))
        assertNull(Lock.open("rext://AAAA"))
        assertNull(Lock.open("vless://example"))
    }

    @Test fun noDirectSshInTunnel() {
        assertNull(Node.parse("rexssh://ws/u:p@h.example.com:80?payload=GET%20/#X"))
    }
}
