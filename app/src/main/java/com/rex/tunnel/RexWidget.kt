package com.rex.tunnel

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.widget.RemoteViews

/** Home-screen widget: one tap connects / stops the selected config, without opening the app. */
class RexWidget : AppWidgetProvider() {
    companion object {
        private const val TOGGLE = "com.rex.tunnel.WIDGET_TOGGLE"

        fun refresh(c: Context) {
            val m = AppWidgetManager.getInstance(c) ?: return
            val ids = m.getAppWidgetIds(ComponentName(c, RexWidget::class.java))
            if (ids == null || ids.isEmpty()) return
            for (id in ids) m.updateAppWidget(id, view(c))
        }

        private fun view(c: Context): RemoteViews {
            val v = RemoteViews(c.packageName, R.layout.widget)
            val n = Store.selected(c)?.node
            val on = Core.state == Core.ON
            v.setImageViewResource(R.id.w_icon, if (on) R.drawable.ic_power_on else R.drawable.ic_power_off)
            v.setTextViewText(R.id.w_status, when (Core.state) {
                Core.ON -> "Connected · " + (n?.name?.ifEmpty { "" } ?: "")
                Core.CONNECTING -> "Connecting…"
                else -> n?.name?.ifEmpty { "Tap to connect" } ?: "No config"
            })
            val pi = PendingIntent.getBroadcast(c, 7, Intent(c, RexWidget::class.java).setAction(TOGGLE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            v.setOnClickPendingIntent(R.id.w_root, pi)
            return v
        }
    }

    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        for (id in ids) m.updateAppWidget(id, view(c))
    }

    override fun onReceive(c: Context, i: Intent) {
        super.onReceive(c, i)
        if (i.action != TOGGLE) return
        if (Core.state != Core.OFF) { TunService.stop(c); return }
        // first time (needs VPN permission) or no config selected -> open the app
        if (Store.selected(c) == null || VpnService.prepare(c) != null) {
            c.startActivity(Intent(c, MainActivity::class.java).setAction(MainActivity.CONNECT).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        TunService.start(c)
        Core.go(Core.CONNECTING)
        refresh(c)
    }
}
