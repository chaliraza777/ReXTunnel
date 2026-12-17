package com.rex.tunnel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedTest {
    @Test fun connectTarget() {
        assertEquals("fast.com" to 443, LocalConnectProxy.parseTarget("CONNECT", "fast.com:443"))
        assertEquals("api.fast.com" to 443, LocalConnectProxy.parseTarget("connect", "api.fast.com:443"))
        assertEquals("::1" to 8443, LocalConnectProxy.parseTarget("CONNECT", "[::1]:8443"))
        assertNull(LocalConnectProxy.parseTarget("CONNECT", "fast.com"))
        assertNull(LocalConnectProxy.parseTarget("CONNECT", "fast.com:0"))
        assertNull(LocalConnectProxy.parseTarget("CONNECT", ":443"))
    }

    @Test fun absoluteTarget() {
        assertEquals("fast.com" to 80, LocalConnectProxy.parseTarget("GET", "http://fast.com/x?y=1"))
        assertEquals("fast.com" to 8443, LocalConnectProxy.parseTarget("GET", "https://fast.com:8443/"))
        assertNull(LocalConnectProxy.parseTarget("GET", "/relative"))
    }

    @Test fun speedHostsOnly() {
        assertTrue(SpeedHosts.isSpeedHost("fast.com"))
        assertTrue(SpeedHosts.isSpeedHost("api.fast.com"))
        assertFalse(SpeedHosts.isSpeedHost("fast.com.evil.example"))
        assertFalse(SpeedHosts.isSpeedHost("evilfast.com"))
        assertFalse(SpeedHosts.isSpeedHost(null))
        assertEquals("https://fast.com/", SpeedHosts.URL)
        // the loopback proxy only carries fast.com and Netflix test servers
        assertTrue(SpeedHosts.proxyAllowed("ipv4-c001-jed001-ix.1.oca.nflxvideo.net"))
        assertTrue(SpeedHosts.proxyAllowed("api.fast.com"))
        assertFalse(SpeedHosts.proxyAllowed("example.com"))
        assertFalse(SpeedHosts.proxyAllowed("127.0.0.1"))
        assertFalse(SpeedHosts.proxyAllowed("nflxvideo.net.evil.example"))
    }


    @Test fun proxyRuleIsHttpConnectNotSocks() {
        // LocalConnectProxy speaks HTTP CONNECT; socks:// broke the speed page.
        assertEquals("http://127.0.0.1:18080", SpeedLoad.proxyRule(18080))
    }

    @Test fun loadingPercentMonotonic() {
        assertEquals(0, SpeedLoad.next(0, 0))
        assertEquals(40, SpeedLoad.next(0, 40))
        assertEquals(40, SpeedLoad.next(40, 10))   // never jumps back
        assertEquals(100, SpeedLoad.next(99, 100))
        assertEquals(100, SpeedLoad.next(100, 140))
        assertEquals(5, SpeedLoad.next(5, -3))
    }
}
