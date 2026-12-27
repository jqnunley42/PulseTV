package com.pulsetv.app.coordinator

import com.pulsetv.core.data.AppShortcut
import com.pulsetv.core.data.UserPreferences
import kotlinx.serialization.Serializable

/** Supported one-shot commands dispatched from the Glance home-screen widget. */
enum class WidgetCommandType {
    KEY_SHORT,
    APP_LINK,
    SMART_POWER
}

/**
 * Immutable, JSON-serializable state snapshot pushed to the Jetpack Glance widget.
 *
 * Persisted in `PreferencesGlanceStateDefinition` so widgets render accurately after reboot,
 * wallpaper change, rotation, or foldable posture transitions without keeping a foreground service.
 */
@Serializable
data class WidgetSnapshot(
    val tvName: String,
    val connectionLabel: String,
    val isConnected: Boolean,
    val needsWifi: Boolean,
    val volumeLabel: String?,
    val isMuted: Boolean,
    val opacityPercent: Int,
    val shortcuts: List<AppShortcut>
) {
    companion object {
        /** Default snapshot before any paired TV profile is loaded. */
        val EMPTY: WidgetSnapshot =
            WidgetSnapshot(
                tvName = "PulseTV",
                connectionLabel = "Not paired",
                isConnected = false,
                needsWifi = false,
                volumeLabel = null,
                isMuted = false,
                opacityPercent = UserPreferences.DEFAULT_WIDGET_OPACITY_PERCENT,
                shortcuts = emptyList()
            )
    }
}

/** Bridge implemented by the widget layer to persist and refresh active Glance widget instances. */
interface WidgetStateSynchronizer {
    /** Persists [snapshot] and requests a refresh of all active widget instances. */
    suspend fun pushSnapshot(snapshot: WidgetSnapshot)
}
