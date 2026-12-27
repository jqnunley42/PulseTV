package com.pulsetv.app.widget

import android.appwidget.AppWidgetManager
import android.content.Context
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import com.pulsetv.app.PulseTvApplication

/**
 * Home-screen widget receiver for [PulseTvGlanceWidget].
 *
 * Registers [PulseTvWidgetSynchronizer] when enabled or updated so newly placed
 * and reboot-restored widgets immediately receive the latest TV snapshot without
 * colliding with [GlanceAppWidgetReceiver]'s internal `goAsync()` handling.
 */
class PulseTvWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PulseTvGlanceWidget()

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        PulseTvWidgetSynchronizer.register(PulseTvApplication.from(context))
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        super.onUpdate(context, appWidgetManager, appWidgetIds)
        PulseTvWidgetSynchronizer.register(PulseTvApplication.from(context))
    }
}
