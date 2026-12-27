package com.pulsetv.app.widget

import android.content.Context
import androidx.glance.GlanceId
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import com.pulsetv.app.PulseTvApplication

/**
 * Handles one-shot button taps from [PulseTvGlanceWidget] directly through the
 * application-scoped [com.pulsetv.app.coordinator.TvRemoteCoordinator] without
 * starting a foreground service.
 */
class PulseTvWidgetActionCallback : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val app = PulseTvApplication.from(context)
        PulseTvWidgetSynchronizer.register(app)
        when (parameters[PARAM_ACTION_TYPE]) {
            ACTION_KEY -> {
                val keyCode = parameters[PARAM_KEY_CODE] ?: return
                app.coordinator.dispatchWidgetKey(keyCode)
            }
            ACTION_POWER -> app.coordinator.dispatchWidgetPower()
            ACTION_APP_LINK -> {
                val appLink = parameters[PARAM_APP_LINK]?.takeIf { it.isNotBlank() } ?: return
                app.coordinator.dispatchWidgetAppLink(appLink)
            }
            else -> Unit
        }
    }

    companion object {
        const val ACTION_KEY: String = "key"
        const val ACTION_POWER: String = "power"
        const val ACTION_APP_LINK: String = "app_link"

        val PARAM_ACTION_TYPE: ActionParameters.Key<String> = ActionParameters.Key("pulsetv_action_type")
        val PARAM_KEY_CODE: ActionParameters.Key<Int> = ActionParameters.Key("pulsetv_key_code")
        val PARAM_APP_LINK: ActionParameters.Key<String> = ActionParameters.Key("pulsetv_app_link")

        /** Builds a Glance callback action that injects a single TV keycode. */
        fun keyAction(keyCode: Int): Action =
            actionRunCallback<PulseTvWidgetActionCallback>(
                actionParametersOf(
                    PARAM_ACTION_TYPE to ACTION_KEY,
                    PARAM_KEY_CODE to keyCode
                )
            )

        /** Builds a Glance callback action that runs 2-step Smart Power/Wake. */
        fun powerAction(): Action =
            actionRunCallback<PulseTvWidgetActionCallback>(
                actionParametersOf(
                    PARAM_ACTION_TYPE to ACTION_POWER
                )
            )

        /** Builds a Glance callback action that launches a deep-link URI or package name on the TV. */
        fun appLinkAction(appLink: String): Action =
            actionRunCallback<PulseTvWidgetActionCallback>(
                actionParametersOf(
                    PARAM_ACTION_TYPE to ACTION_APP_LINK,
                    PARAM_APP_LINK to appLink
                )
            )
    }
}
