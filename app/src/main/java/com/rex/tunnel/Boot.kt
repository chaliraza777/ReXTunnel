package com.rex.tunnel

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService

/** Connect after the phone starts (if turned on in Settings and the VPN permission is already given). */
class Boot : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Store.flag(c, "boot", false) || Store.selected(c) == null || VpnService.prepare(c) != null) return
        try { TunService.start(c) } catch (e: Throwable) { }
    }
}
