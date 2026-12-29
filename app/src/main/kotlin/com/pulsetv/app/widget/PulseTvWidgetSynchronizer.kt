package com.pulsetv.app.widget

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.glance.state.PreferencesGlanceStateDefinition
import com.pulsetv.app.PulseTvApplication
import com.pulsetv.app.coordinator.WidgetSnapshot
import com.pulsetv.app.coordinator.WidgetStateSynchronizer
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicReference

/**
 * Persists [WidgetSnapshot] payloads in [PreferencesGlanceStateDefinition] and refreshes
 * all active [PulseTvGlanceWidget] instances without starting any foreground service.
 */
object PulseTvWidgetSynchronizer : WidgetStateSynchronizer {
    /** DataStore key holding the JSON-encoded [WidgetSnapshot]. */
    val SNAPSHOT_JSON_KEY: Preferences.Key<String> = stringPreferencesKey("widget_snapshot_json")

    private const val TAG = "PulseTvWidgetSync"
    private val pushMutex = Mutex()
    private val appContextRef = AtomicReference<Context?>(null)
    private val widget = PulseTvGlanceWidget()
    private var lastPushedEncoded: String? = null
    private var lastWidgetCount: Int = -1
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    /** Registers this synchronizer on [application] and caches its application context. */
    fun register(application: PulseTvApplication) {
        appContextRef.set(application.applicationContext)
        application.setWidgetSynchronizer(this)
    }

    /** Registers lazily and forces a push of the coordinator's latest snapshot to all active widgets. */
    suspend fun refreshAll(context: Context) {
        val app = PulseTvApplication.from(context)
        register(app)
        pushSnapshotInternal(app.coordinator.currentWidgetSnapshot(), force = true)
    }

    override suspend fun pushSnapshot(snapshot: WidgetSnapshot) {
        pushSnapshotInternal(snapshot, force = false)
    }

    private suspend fun pushSnapshotInternal(
        snapshot: WidgetSnapshot,
        force: Boolean
    ) {
        val context = appContextRef.get() ?: return
        val encoded = json.encodeToString(WidgetSnapshot.serializer(), snapshot)
        pushMutex.withLock {
            val glanceIds = GlanceAppWidgetManager(context).getGlanceIds(PulseTvGlanceWidget::class.java)
            if (glanceIds.isEmpty()) {
                lastPushedEncoded = encoded
                lastWidgetCount = 0
                return
            }
            if (!force && encoded == lastPushedEncoded && glanceIds.size == lastWidgetCount) {
                return
            }
            for (glanceId in glanceIds) {
                try {
                    updateAppWidgetState(context, PreferencesGlanceStateDefinition, glanceId) { prefs ->
                        prefs.toMutablePreferences().apply {
                            this[SNAPSHOT_JSON_KEY] = encoded
                        }
                    }
                    widget.update(context, glanceId)
                } catch (error: IllegalArgumentException) {
                    Log.w(TAG, "Skipped removed widget instance (${error::class.simpleName})")
                }
            }
            lastPushedEncoded = encoded
            lastWidgetCount = glanceIds.size
        }
    }

    /** Decodes a persisted JSON snapshot, falling back to [WidgetSnapshot.EMPTY] when absent or corrupt. */
    internal fun decodeSnapshot(rawJson: String?): WidgetSnapshot {
        if (rawJson.isNullOrBlank()) return WidgetSnapshot.EMPTY
        return try {
            json.decodeFromString(WidgetSnapshot.serializer(), rawJson)
        } catch (error: SerializationException) {
            Log.w(TAG, "Ignoring unreadable widget snapshot (${error::class.simpleName})")
            WidgetSnapshot.EMPTY
        } catch (error: IllegalArgumentException) {
            Log.w(TAG, "Ignoring invalid widget snapshot (${error::class.simpleName})")
            WidgetSnapshot.EMPTY
        }
    }
}
