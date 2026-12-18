package com.rex.tunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Update check: GitHub releases answers simulated as JSON. Pre-releases are seen only
 * with Test updates ON; OFF (default) offers public releases only. A broken answer
 * must come back null ("could not check"), never as "you are on the latest".
 */
class UpdateTest {

    private fun rel(tag: String, pre: Boolean = false, draft: Boolean = false,
                    url: String = "https://github.com/chaliraza777/ReXTunnel/releases/tag/$tag",
                    body: String = "notes", pub: String = ""): String =
        """{"tag_name":"$tag","name":"ReX Tunnel $tag","prerelease":$pre,"draft":$draft,"html_url":"$url","body":"$body","published_at":"$pub"}"""

    @Test fun prereleaseNewerThanInstalledPrerelease() {
        val info = Update.parse("[${rel("v0.1.9", pre = true)},${rel("v0.1.10", pre = true)}]", "0.1.9", includePre = true)
        assertNotNull(info)
        assertEquals("0.1.10", info!!.latest)
        assertTrue(info.newer)
        assertEquals("https://github.com/chaliraza777/ReXTunnel/releases/tag/v0.1.10", info.url)
    }

    @Test fun stableNewerThanPrereleaseInstall() {
        val info = Update.parse("[${rel("v1.0.0")},${rel("v0.1.10", pre = true)}]", "0.1.10", includePre = true)
        assertEquals("1.0.0", info!!.latest)
        assertTrue(info.newer)
    }

    @Test fun equalAndOlderAreNotNewer() {
        assertFalse(Update.parse("[${rel("v1.0.0")}]", "1.0.0")!!.newer)
        assertFalse(Update.parse("[${rel("v0.1.9", pre = true)}]", "1.0.0", includePre = true)!!.newer)
        assertFalse(Update.parse("[${rel("v1.0.0")}]", "1.0.1")!!.newer)
    }

    @Test fun highestVersionWinsNotListOrder() {
        val info = Update.parse("[${rel("v0.2.0", pre = true)},${rel("v1.0.0")},${rel("v0.9.9")}]", "0.1.0", includePre = true)
        assertEquals("1.0.0", info!!.latest)
    }

    @Test fun draftIsIgnored() {
        val info = Update.parse("[${rel("v9.9.9", draft = true)},${rel("v1.0.0")}]", "0.1.0")
        assertEquals("1.0.0", info!!.latest)
        assertNull(Update.parse("[${rel("v9.9.9", draft = true)}]", "0.1.0"))
    }

    @Test fun releaseBeatsItsPrereleases() {
        assertTrue(Update.newer("1.0.0", "1.0.0-beta2"))
        assertFalse(Update.newer("1.0.0-beta2", "1.0.0"))
        assertTrue(Update.newer("1.0.0-beta2", "1.0.0-beta1"))
        assertTrue(Update.newer("1.0.0-beta10", "1.0.0-beta2"))
        val info = Update.parse("[${rel("v1.0.0-beta2", pre = true)},${rel("v1.0.0")}]", "1.0.0-beta2", includePre = true)
        assertEquals("1.0.0", info!!.latest)
        assertTrue(info.newer)
    }

    @Test fun versionComparison() {
        assertTrue(Update.newer("v0.1.10", "0.1.9"))       // numeric, not text order
        assertTrue(Update.newer("1.0", "0.9.9"))
        assertFalse(Update.newer("1.0.0", "1.0"))
        assertFalse(Update.newer("1.0", "1.0.0"))
        assertTrue(Update.newer("2", "1.9.9"))
        assertFalse(Update.newer("garbage", "1.0.0"))
        assertFalse(Update.newer("2026-12-12", "1.0.0"))   // a date is not a version
    }

    @Test fun singleObjectAnswerAlsoParses() {
        val info = Update.parse(rel("v1.2.3"), "1.0.0")
        assertEquals("1.2.3", info!!.latest)
        assertTrue(info.newer)
    }

    @Test fun malformedAndMissingFieldsAreNull() {
        assertNull(Update.parse("", "1.0.0"))
        assertNull(Update.parse("not json", "1.0.0"))
        assertNull(Update.parse("[]", "1.0.0"))
        assertNull(Update.parse("""{"message":"Not Found"}""", "1.0.0"))                 // 404 body
        assertNull(Update.parse("""{"message":"API rate limit exceeded"}""", "1.0.0"))    // 403 body
        assertNull(Update.parse("""[{"html_url":"https://github.com/chaliraza777/ReXTunnel/releases/tag/x"}]""", "1.0.0"))
        assertNull(Update.parse("""[{"tag_name":"nightly"}]""", "1.0.0"))
        assertNull(Update.parse("[${rel("v1.0.0")}]", ""))                               // unknown current
        assertNull(Update.parse("[${rel("v1.0.0")}]", "unknown"))
    }

    @Test fun nameFallbackOnlyWhenItIsAVersion() {
        val ok = Update.parse("""[{"name":"v1.1.0","html_url":"https://github.com/chaliraza777/ReXTunnel/releases/tag/v1.1.0"}]""", "1.0.0")
        assertEquals("1.1.0", ok!!.latest)
        assertNull(Update.parse("""[{"name":"ReX Tunnel December build"}]""", "1.0.0"))
    }

    @Test fun onlyOwnRepoPagesAreTrusted() {
        val page = "https://github.com/chaliraza777/ReXTunnel/releases/latest"
        assertEquals("https://github.com/chaliraza777/ReXTunnel/releases/tag/v1.0.0",
            Update.trustedPage("https://github.com/chaliraza777/ReXTunnel/releases/tag/v1.0.0"))
        assertEquals(page, Update.trustedPage("https://github.com/someoneelse/ReXTunnel/releases/tag/v9"))
        assertEquals(page, Update.trustedPage("https://github.com/chaliraza777/ReXTunnel.evil.com/releases"))
        assertEquals(page, Update.trustedPage("https://github.com/chaliraza777/ReXTunnel/../OtherRepo/releases"))
        assertEquals(page, Update.trustedPage("http://github.com/chaliraza777/ReXTunnel/releases/tag/v1"))
        assertEquals(page, Update.trustedPage("https://github.com@evil.example/chaliraza777/ReXTunnel/releases"))
        assertEquals(page, Update.trustedPage("https://evil.example/chaliraza777/ReXTunnel/releases"))
        assertEquals(page, Update.trustedPage(""))
        assertEquals(page, Update.trustedPage("not a url"))
        // and through parse(): a hostile html_url never reaches the UI
        val info = Update.parse("[${rel("v2.0.0", url = "https://evil.example/x.apk")}]", "1.0.0")
        assertEquals(page, info!!.url)
    }

    @Test fun notesAreCapped() {
        val info = Update.parse("[${rel("v1.0.1", body = "x".repeat(5000))}]", "1.0.0")
        assertEquals(1000, info!!.notes.length)
    }

    @Test fun popupSnoozeSkipAndThrottle() {
        val now = 1_000_000_000L
        assertTrue(Update.shouldPopup(true, "1.0.6", "", 0, now))
        assertTrue(!Update.shouldPopup(false, "1.0.6", "", 0, now))                 // not newer
        assertTrue(!Update.shouldPopup(true, "1.0.6", "1.0.6", 0, now))             // skipped version
        assertTrue(Update.shouldPopup(true, "1.0.7", "1.0.6", 0, now))              // next version pops again
        assertTrue(!Update.shouldPopup(true, "1.0.6", "", now + 1000, now))         // snoozed (Later)
        assertTrue(Update.shouldPopup(true, "1.0.6", "", now - 1000, now))          // snooze expired
        assertTrue(!Update.checkDue(now, now + 60_000))                              // checked just now
        assertTrue(Update.checkDue(now, now + Update.CHECK_EVERY_MS))                // 6 h later: due
    }

    @Test fun highlightsCleaned() {
        val h = Update.highlights("# Title\n\n- **Fast** swipe\n- Wave `smooth`\nplain line\n- three\n- four\n- five")
        assertEquals("• Fast swipe\n• Wave smooth\n• three\n• four", h)
        assertEquals("", Update.highlights("no bullets here"))
    }

    @Test fun testUpdatesOffOffersPublicOnly() {
        // default OFF: a newer pre-release is invisible, public wins / nothing newer
        val both = "[${rel("v1.0.26")},${rel("v0.1.99", pre = true)},${rel("v9.9.9", pre = true)}]"
        assertEquals("1.0.26", Update.parse(both, "1.0.25")!!.latest)
        assertFalse(Update.parse("[${rel("v1.0.25")},${rel("v9.9.9", pre = true)}]", "1.0.25")!!.newer)
        assertNull(Update.parse("[${rel("v9.9.9", pre = true)}]", "1.0.25"))
    }

    @Test fun testUpdatesOnOffersPrereleases() {
        val both = "[${rel("v1.0.26")},${rel("v9.9.9", pre = true)}]"
        val info = Update.parse(both, "1.0.25", includePre = true)
        assertEquals("9.9.9", info!!.latest)
        assertTrue(info.newer)
    }

    @Test fun betaNewerThanPublicOfferedWithTestUpdatesOn() {
        // Real tags: public v1.0.26, then beta v0.1.58 published LATER.
        // Version order alone hides the beta; publish order must win.
        val list = "[" + rel("v0.1.58", pre = true, pub = "2026-12-15T00:40:00Z") + "," +
            rel("v1.0.26", pub = "2026-12-14T16:51:00Z") + "]"
        val fromPublic = Update.parse(list, "1.0.26", includePre = true)
        assertEquals("0.1.58", fromPublic!!.latest); assertTrue(fromPublic.newer)
        val fromBeta = Update.parse(list, "0.1.57", includePre = true)
        assertEquals("0.1.58", fromBeta!!.latest); assertTrue(fromBeta.newer)
        // already on that beta: not newer
        assertFalse(Update.parse(list, "0.1.58", includePre = true)!!.newer)
        // OFF: beta invisible, and the older public is NOT offered as a downgrade to a beta install
        assertFalse(Update.parse(list, "1.0.26")!!.newer)
        assertFalse(Update.parse(list, "0.1.57")!!.newer)
        // a public release published after the beta is offered to beta users (test ON)
        val pubLater = "[" + rel("v1.0.27", pub = "2026-12-16T10:00:00Z") + "," +
            rel("v0.1.58", pre = true, pub = "2026-12-15T00:40:00Z") + "]"
        val info = Update.parse(pubLater, "0.1.58", includePre = true)
        assertEquals("1.0.27", info!!.latest); assertTrue(info.newer)
    }

    @Test fun apkFromAssetsOnlyFromThisRepo() {
        val ok = """{"tag_name":"v1.1.2","prerelease":false,"draft":false,"html_url":"https://github.com/chaliraza777/ReXTunnel/releases/tag/v1.1.2","body":"","assets":[{"name":"ReXTunnel-1.1.2.apk","browser_download_url":"https://github.com/chaliraza777/ReXTunnel/releases/download/v1.1.2/ReXTunnel-1.1.2.apk"}]}"""
        assertEquals("https://github.com/chaliraza777/ReXTunnel/releases/download/v1.1.2/ReXTunnel-1.1.2.apk", Update.parse("[$ok]", "1.1.1")!!.apk)
        val bad = ok.replace("https://github.com/chaliraza777/ReXTunnel/releases/download/", "https://evil.example/")
        assertEquals("", Update.parse("[$bad]", "1.1.1")!!.apk)
    }

    @Test fun releasesPageRedirectGivesTagAndApk() {
        val i = Update.infoFromTagUrl("https://github.com/chaliraza777/ReXTunnel/releases/tag/v1.1.2", "1.1.1")!!
        assertEquals("1.1.2", i.latest); assertTrue(i.newer)
        assertEquals("https://github.com/chaliraza777/ReXTunnel/releases/download/v1.1.2/ReXTunnel-1.1.2.apk", i.apk)
        assertNull(Update.infoFromTagUrl("https://github.com/chaliraza777/ReXTunnel/releases/tag/v1.1.2-beta.3", "1.1.1"))
    }
}
