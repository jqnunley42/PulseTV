package com.pulsetv.app.widget

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.state.GlanceStateDefinition
import androidx.glance.state.PreferencesGlanceStateDefinition
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.pulsetv.app.MainActivity
import com.pulsetv.app.R
import com.pulsetv.app.coordinator.WidgetSnapshot
import com.pulsetv.core.data.AppShortcut
import com.pulsetv.core.data.UserPreferences
import com.pulsetv.core.protocol.TvKeyCodes
import androidx.glance.color.ColorProvider as dayNightColorProvider

/** Responsive layout tiers selected from the host launcher's allocated [DpSize]. */
internal enum class WidgetLayoutTier {
    COMPACT_DPAD,
    TALL_COMPACT_DPAD,
    STANDARD,
    EXPANDED
}

/** Pure layout tier resolver mapping widget dimensions (`2x2`, `2x3`, `4x2`, `4x4`) to [WidgetLayoutTier]. */
internal fun resolveWidgetLayoutTier(size: DpSize): WidgetLayoutTier =
    when {
        size.width >= PulseTvGlanceWidget.EXPANDED_SIZE.width &&
            size.height >= PulseTvGlanceWidget.EXPANDED_SIZE.height -> WidgetLayoutTier.EXPANDED
        size.width >= PulseTvGlanceWidget.STANDARD_SIZE.width -> WidgetLayoutTier.STANDARD
        size.height >= PulseTvGlanceWidget.TALL_COMPACT_SIZE.height -> WidgetLayoutTier.TALL_COMPACT_DPAD
        else -> WidgetLayoutTier.COMPACT_DPAD
    }

/**
 * Responsive, Material You theme-aware home-screen remote widget backed by persisted
 * [WidgetSnapshot] state in [PreferencesGlanceStateDefinition].
 */
class PulseTvGlanceWidget : GlanceAppWidget() {
    override val stateDefinition: GlanceStateDefinition<Preferences> = PreferencesGlanceStateDefinition

    override val sizeMode: SizeMode =
        SizeMode.Responsive(
            setOf(COMPACT_SIZE, TALL_COMPACT_SIZE, STANDARD_SIZE, EXPANDED_SIZE)
        )

    override suspend fun provideGlance(
        context: Context,
        id: GlanceId
    ) {
        provideContent {
            val prefs = currentState<Preferences>()
            val snapshot =
                PulseTvWidgetSynchronizer.decodeSnapshot(
                    prefs[PulseTvWidgetSynchronizer.SNAPSHOT_JSON_KEY]
                )
            GlanceTheme {
                PulseTvWidgetRoot(snapshot = snapshot)
            }
        }
    }

    companion object {
        val COMPACT_SIZE: DpSize = DpSize(96.dp, 96.dp)
        val TALL_COMPACT_SIZE: DpSize = DpSize(96.dp, 215.dp)
        val STANDARD_SIZE: DpSize = DpSize(240.dp, 96.dp)
        val EXPANDED_SIZE: DpSize = DpSize(240.dp, 235.dp)
    }
}

private const val MAX_WIDGET_SHORTCUTS = 4
private const val WIDGET_SHORTCUT_MAX_CHARS = 8
private const val FULL_OPACITY_PERCENT = 100
private const val ALPHA_SCALE = 100f

private val COMPACT_WIDGET_LABELS: Map<String, String> =
    mapOf(
        "prime video" to "Prime",
        "youtube tv" to "YT TV",
        "youtube kids" to "YT Kids",
        "apple tv" to "AppleTV",
        "apple tv+" to "AppleTV",
        "paramount+" to "Paramnt+",
        "crunchyroll" to "Crunchy"
    )

/** Formats an app shortcut label cleanly for narrow Glance widget pills without awkward mid-word clipping. */
internal fun formatWidgetShortcutLabel(raw: String): String {
    val clean = raw.trim()
    if (clean.isEmpty()) return ""
    COMPACT_WIDGET_LABELS[clean.lowercase()]?.let { return it }
    if (clean.length <= WIDGET_SHORTCUT_MAX_CHARS) return clean
    return clean.take(WIDGET_SHORTCUT_MAX_CHARS - 1).trimEnd() + "…"
}

@Composable
private fun PulseTvWidgetRoot(snapshot: WidgetSnapshot) {
    val size = LocalSize.current
    val context = LocalContext.current
    val containerColor = resolveSurfaceColor(context, snapshot.opacityPercent)
    val tier = resolveWidgetLayoutTier(size)
    val outerPadding =
        if (tier == WidgetLayoutTier.COMPACT_DPAD || tier == WidgetLayoutTier.TALL_COMPACT_DPAD) {
            8.dp
        } else {
            10.dp
        }

    Column(
        modifier =
            GlanceModifier
                .fillMaxSize()
                .cornerRadius(26.dp)
                .background(containerColor)
                .padding(outerPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when (tier) {
            WidgetLayoutTier.EXPANDED -> ExpandedWidgetContent(snapshot)
            WidgetLayoutTier.STANDARD -> StandardWidgetContent(snapshot)
            WidgetLayoutTier.TALL_COMPACT_DPAD -> TallCompactDPadWidgetContent(snapshot)
            WidgetLayoutTier.COMPACT_DPAD -> CompactDPadWidgetContent(snapshot)
        }
    }
}

/**
 * `2x2` compact footprint matching the right half of the `4x2` widget: preserves the full 5-way
 * Directional D-Pad + OK cross with Power at top-left and Mute / Back / Home in the remaining corners.
 */
@Composable
private fun CompactDPadWidgetContent(snapshot: WidgetSnapshot) {
    Column(modifier = GlanceModifier.fillMaxSize()) {
        CompactWidgetHeader(snapshot = snapshot)
        Spacer(modifier = GlanceModifier.height(4.dp))
        CompactDPadWithPowerMatrix(
            snapshot = snapshot,
            modifier = GlanceModifier.fillMaxWidth().defaultWeight()
        )
    }
}

/**
 * `2x3` narrow vertical footprint: full 3x3 Directional D-Pad + Power matrix plus a bottom
 * Volume / Play-Pause bar so stretching vertically adds volume control in 2 columns.
 */
@Composable
private fun TallCompactDPadWidgetContent(snapshot: WidgetSnapshot) {
    val context = LocalContext.current
    Column(modifier = GlanceModifier.fillMaxSize()) {
        CompactWidgetHeader(snapshot = snapshot)
        Spacer(modifier = GlanceModifier.height(5.dp))
        CompactDPadWithPowerMatrix(
            snapshot = snapshot,
            modifier = GlanceModifier.fillMaxWidth().defaultWeight()
        )
        Spacer(modifier = GlanceModifier.height(5.dp))
        CompactKeyRow(
            firstIcon = R.drawable.ic_widget_volume_down,
            firstDesc = context.getString(R.string.widget_cd_volume_down),
            firstAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.VOLUME_DOWN),
            firstTint = GlanceTheme.colors.onSurface,
            secondIcon = R.drawable.ic_widget_play_pause,
            secondDesc = context.getString(R.string.widget_cd_play_pause),
            secondAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.MEDIA_PLAY_PAUSE),
            secondTint = GlanceTheme.colors.onSurface,
            thirdIcon = R.drawable.ic_widget_volume_up,
            thirdDesc = context.getString(R.string.widget_cd_volume_up),
            thirdAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.VOLUME_UP),
            modifier = GlanceModifier.fillMaxWidth().height(40.dp)
        )
    }
}

@Composable
private fun CompactWidgetHeader(snapshot: WidgetSnapshot) {
    val context = LocalContext.current
    val headerLabel =
        if (snapshot.needsWifi) {
            context.getString(R.string.widget_wifi_needed)
        } else {
            snapshot.tvName.ifBlank { context.getString(R.string.widget_default_tv_name) }
        }
    Row(
        modifier = GlanceModifier.fillMaxWidth().clickable(actionStartActivity<MainActivity>()),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusDot(snapshot = snapshot)
        Spacer(modifier = GlanceModifier.width(4.dp))
        Text(
            text = headerLabel,
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                ),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight()
        )
        Spacer(modifier = GlanceModifier.width(4.dp))
        WidgetIconButton(
            iconRes = R.drawable.ic_widget_open_app,
            contentDescription = context.getString(R.string.widget_cd_open_app),
            onClick = actionStartActivity<MainActivity>(),
            modifier = GlanceModifier.size(24.dp),
            iconSize = 13.dp,
            cornerRadiusDp = 12.dp
        )
    }
}

@Composable
private fun CompactDPadWithPowerMatrix(
    snapshot: WidgetSnapshot,
    modifier: GlanceModifier = GlanceModifier
) {
    val context = LocalContext.current
    Column(modifier = modifier) {
        CompactKeyRow(
            firstIcon = R.drawable.ic_widget_power,
            firstDesc = context.getString(R.string.widget_cd_power),
            firstAction = PulseTvWidgetActionCallback.powerAction(),
            firstTint = GlanceTheme.colors.onErrorContainer,
            firstBackground = GlanceTheme.colors.errorContainer,
            secondIcon = R.drawable.ic_widget_arrow_up,
            secondDesc = context.getString(R.string.widget_cd_dpad_up),
            secondAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.DPAD_UP),
            secondTint = GlanceTheme.colors.onSurface,
            thirdIcon = R.drawable.ic_widget_volume_off,
            thirdDesc = context.getString(R.string.widget_cd_mute),
            thirdAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.VOLUME_MUTE),
            thirdTint =
                if (snapshot.isMuted) GlanceTheme.colors.onPrimaryContainer else GlanceTheme.colors.onSurface,
            thirdBackground =
                if (snapshot.isMuted) GlanceTheme.colors.primaryContainer else GlanceTheme.colors.surfaceVariant,
            modifier = GlanceModifier.fillMaxWidth().defaultWeight()
        )
        Spacer(modifier = GlanceModifier.height(4.dp))
        Row(
            modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WidgetIconButton(
                iconRes = R.drawable.ic_widget_arrow_left,
                contentDescription = context.getString(R.string.widget_cd_dpad_left),
                onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.DPAD_LEFT),
                iconSize = 18.dp,
                cornerRadiusDp = 13.dp,
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
            Spacer(modifier = GlanceModifier.width(4.dp))
            WidgetTextButton(
                label = context.getString(R.string.widget_ok),
                onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.DPAD_CENTER),
                backgroundColor = GlanceTheme.colors.primary,
                contentColor = GlanceTheme.colors.onPrimary,
                cornerRadiusDp = 14.dp,
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
            Spacer(modifier = GlanceModifier.width(4.dp))
            WidgetIconButton(
                iconRes = R.drawable.ic_widget_arrow_right,
                contentDescription = context.getString(R.string.widget_cd_dpad_right),
                onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.DPAD_RIGHT),
                iconSize = 18.dp,
                cornerRadiusDp = 13.dp,
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
        }
        Spacer(modifier = GlanceModifier.height(4.dp))
        CompactKeyRow(
            firstIcon = R.drawable.ic_widget_back,
            firstDesc = context.getString(R.string.widget_cd_back),
            firstAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.BACK),
            firstTint = GlanceTheme.colors.onSurface,
            secondIcon = R.drawable.ic_widget_arrow_down,
            secondDesc = context.getString(R.string.widget_cd_dpad_down),
            secondAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.DPAD_DOWN),
            secondTint = GlanceTheme.colors.onSurface,
            thirdIcon = R.drawable.ic_widget_home,
            thirdDesc = context.getString(R.string.widget_cd_home),
            thirdAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.HOME),
            modifier = GlanceModifier.fillMaxWidth().defaultWeight()
        )
    }
}

@Composable
private fun StandardWidgetContent(snapshot: WidgetSnapshot) {
    Column(modifier = GlanceModifier.fillMaxSize()) {
        WidgetHeader(snapshot = snapshot, showBadge = true)
        Spacer(modifier = GlanceModifier.height(6.dp))
        Row(
            modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StandardLeftControls(
                snapshot = snapshot,
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
            Spacer(modifier = GlanceModifier.width(8.dp))
            WidgetDPad(modifier = GlanceModifier.defaultWeight().fillMaxHeight())
        }
    }
}

@Composable
private fun StandardLeftControls(
    snapshot: WidgetSnapshot,
    modifier: GlanceModifier = GlanceModifier
) {
    val context = LocalContext.current
    Column(modifier = modifier) {
        Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            WidgetIconButton(
                iconRes = R.drawable.ic_widget_power,
                contentDescription = context.getString(R.string.widget_cd_power),
                onClick = PulseTvWidgetActionCallback.powerAction(),
                backgroundColor = GlanceTheme.colors.errorContainer,
                tintColor = GlanceTheme.colors.onErrorContainer,
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
            Spacer(modifier = GlanceModifier.width(4.dp))
            WidgetIconButton(
                iconRes = R.drawable.ic_widget_volume_off,
                contentDescription = context.getString(R.string.widget_cd_mute),
                onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.VOLUME_MUTE),
                backgroundColor =
                    if (snapshot.isMuted) GlanceTheme.colors.primaryContainer else GlanceTheme.colors.surfaceVariant,
                tintColor =
                    if (snapshot.isMuted) GlanceTheme.colors.onPrimaryContainer else GlanceTheme.colors.onSurface,
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
        }
        Spacer(modifier = GlanceModifier.height(4.dp))
        Row(modifier = GlanceModifier.fillMaxWidth().defaultWeight()) {
            WidgetIconButton(
                iconRes = R.drawable.ic_widget_volume_down,
                contentDescription = context.getString(R.string.widget_cd_volume_down),
                onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.VOLUME_DOWN),
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
            Spacer(modifier = GlanceModifier.width(4.dp))
            WidgetIconButton(
                iconRes = R.drawable.ic_widget_volume_up,
                contentDescription = context.getString(R.string.widget_cd_volume_up),
                onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.VOLUME_UP),
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
        }
        Spacer(modifier = GlanceModifier.height(4.dp))
        CompactKeyRow(
            firstIcon = R.drawable.ic_widget_back,
            firstDesc = context.getString(R.string.widget_cd_back),
            firstAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.BACK),
            firstTint = GlanceTheme.colors.onSurface,
            secondIcon = R.drawable.ic_widget_play_pause,
            secondDesc = context.getString(R.string.widget_cd_play_pause),
            secondAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.MEDIA_PLAY_PAUSE),
            secondTint = GlanceTheme.colors.onSurface,
            thirdIcon = R.drawable.ic_widget_home,
            thirdDesc = context.getString(R.string.widget_cd_home),
            thirdAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.HOME),
            modifier = GlanceModifier.fillMaxWidth().defaultWeight()
        )
    }
}

@Composable
private fun ExpandedWidgetContent(snapshot: WidgetSnapshot) {
    val context = LocalContext.current
    Column(modifier = GlanceModifier.fillMaxSize()) {
        WidgetHeader(snapshot = snapshot, showBadge = true)
        Spacer(modifier = GlanceModifier.height(8.dp))
        Row(
            modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ExpandedSideColumn(
                topIcon = R.drawable.ic_widget_power,
                topDesc = context.getString(R.string.widget_cd_power),
                topAction = PulseTvWidgetActionCallback.powerAction(),
                topTint = GlanceTheme.colors.onErrorContainer,
                topBackground = GlanceTheme.colors.errorContainer,
                middleIcon = R.drawable.ic_widget_volume_up,
                middleDesc = context.getString(R.string.widget_cd_volume_up),
                middleAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.VOLUME_UP),
                bottomIcon = R.drawable.ic_widget_volume_down,
                bottomDesc = context.getString(R.string.widget_cd_volume_down),
                bottomAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.VOLUME_DOWN),
                modifier = GlanceModifier.width(52.dp).fillMaxHeight()
            )
            Spacer(modifier = GlanceModifier.width(8.dp))
            WidgetDPad(modifier = GlanceModifier.defaultWeight().fillMaxHeight())
            Spacer(modifier = GlanceModifier.width(8.dp))
            ExpandedSideColumn(
                topIcon = R.drawable.ic_widget_volume_off,
                topDesc = context.getString(R.string.widget_cd_mute),
                topAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.VOLUME_MUTE),
                topTint = if (snapshot.isMuted) GlanceTheme.colors.onPrimaryContainer else GlanceTheme.colors.onSurface,
                topBackground =
                    if (snapshot.isMuted) GlanceTheme.colors.primaryContainer else GlanceTheme.colors.surfaceVariant,
                middleIcon = R.drawable.ic_widget_home,
                middleDesc = context.getString(R.string.widget_cd_home),
                middleAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.HOME),
                bottomIcon = R.drawable.ic_widget_back,
                bottomDesc = context.getString(R.string.widget_cd_back),
                bottomAction = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.BACK),
                modifier = GlanceModifier.width(52.dp).fillMaxHeight()
            )
        }
        Spacer(modifier = GlanceModifier.height(8.dp))
        ExpandedUtilityRow()
        val shortcuts = snapshot.shortcuts.take(MAX_WIDGET_SHORTCUTS)
        if (shortcuts.isNotEmpty()) {
            Spacer(modifier = GlanceModifier.height(6.dp))
            WidgetShortcutsRow(shortcuts = shortcuts)
        }
    }
}

@Composable
private fun ExpandedSideColumn(
    @DrawableRes topIcon: Int,
    topDesc: String,
    topAction: Action,
    topTint: ColorProvider,
    topBackground: ColorProvider,
    @DrawableRes middleIcon: Int,
    middleDesc: String,
    middleAction: Action,
    @DrawableRes bottomIcon: Int,
    bottomDesc: String,
    bottomAction: Action,
    modifier: GlanceModifier = GlanceModifier
) {
    Column(modifier = modifier) {
        WidgetIconButton(
            iconRes = topIcon,
            contentDescription = topDesc,
            onClick = topAction,
            backgroundColor = topBackground,
            tintColor = topTint,
            modifier = GlanceModifier.fillMaxWidth().defaultWeight()
        )
        Spacer(modifier = GlanceModifier.height(6.dp))
        WidgetIconButton(
            iconRes = middleIcon,
            contentDescription = middleDesc,
            onClick = middleAction,
            modifier = GlanceModifier.fillMaxWidth().defaultWeight()
        )
        Spacer(modifier = GlanceModifier.height(6.dp))
        WidgetIconButton(
            iconRes = bottomIcon,
            contentDescription = bottomDesc,
            onClick = bottomAction,
            modifier = GlanceModifier.fillMaxWidth().defaultWeight()
        )
    }
}

@Composable
private fun ExpandedUtilityRow() {
    val context = LocalContext.current
    Row(
        modifier = GlanceModifier.fillMaxWidth().height(40.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        WidgetIconButton(
            iconRes = R.drawable.ic_widget_rewind,
            contentDescription = context.getString(R.string.widget_cd_rewind),
            onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.MEDIA_SKIP_BACKWARD),
            modifier = GlanceModifier.defaultWeight().fillMaxHeight()
        )
        Spacer(modifier = GlanceModifier.width(6.dp))
        WidgetIconButton(
            iconRes = R.drawable.ic_widget_play_pause,
            contentDescription = context.getString(R.string.widget_cd_play_pause),
            onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.MEDIA_PLAY_PAUSE),
            modifier = GlanceModifier.defaultWeight().fillMaxHeight()
        )
        Spacer(modifier = GlanceModifier.width(6.dp))
        WidgetIconButton(
            iconRes = R.drawable.ic_widget_fast_forward,
            contentDescription = context.getString(R.string.widget_cd_fast_forward),
            onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.MEDIA_SKIP_FORWARD),
            modifier = GlanceModifier.defaultWeight().fillMaxHeight()
        )
        Spacer(modifier = GlanceModifier.width(6.dp))
        WidgetIconButton(
            iconRes = R.drawable.ic_widget_input,
            contentDescription = context.getString(R.string.widget_cd_input),
            onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.TV_INPUT),
            modifier = GlanceModifier.defaultWeight().fillMaxHeight()
        )
    }
}

@Composable
private fun WidgetHeader(
    snapshot: WidgetSnapshot,
    showBadge: Boolean
) {
    val context = LocalContext.current
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StatusDot(snapshot = snapshot)
        Spacer(modifier = GlanceModifier.width(6.dp))
        Text(
            text = snapshot.tvName.ifBlank { context.getString(R.string.widget_default_tv_name) },
            style =
                TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                ),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight()
        )
        if (showBadge) {
            StatusBadge(snapshot = snapshot)
            Spacer(modifier = GlanceModifier.width(6.dp))
        }
        WidgetIconButton(
            iconRes = R.drawable.ic_widget_open_app,
            contentDescription = context.getString(R.string.widget_cd_open_app),
            onClick = actionStartActivity<MainActivity>(),
            modifier = GlanceModifier.size(28.dp),
            iconSize = 16.dp,
            cornerRadiusDp = 14.dp
        )
    }
}

@Composable
private fun StatusBadge(snapshot: WidgetSnapshot) {
    val context = LocalContext.current
    val badgeText =
        when {
            snapshot.needsWifi -> context.getString(R.string.widget_wifi_needed)
            snapshot.isConnected && snapshot.isMuted -> context.getString(R.string.widget_muted_badge)
            snapshot.isConnected && !snapshot.volumeLabel.isNullOrBlank() -> snapshot.volumeLabel
            snapshot.connectionLabel.isNotBlank() -> snapshot.connectionLabel
            snapshot.isConnected -> context.getString(R.string.widget_status_connected)
            else -> context.getString(R.string.widget_status_disconnected)
        }
    val containerColor =
        if (snapshot.needsWifi) {
            GlanceTheme.colors.errorContainer
        } else {
            GlanceTheme.colors.secondaryContainer
        }
    val contentColor =
        if (snapshot.needsWifi) {
            GlanceTheme.colors.onErrorContainer
        } else {
            GlanceTheme.colors.onSecondaryContainer
        }

    Row(
        modifier =
            GlanceModifier
                .cornerRadius(12.dp)
                .background(containerColor)
                .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (snapshot.needsWifi) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_wifi_off),
                contentDescription = context.getString(R.string.widget_cd_wifi_needed),
                colorFilter = ColorFilter.tint(contentColor),
                modifier = GlanceModifier.size(12.dp)
            )
            Spacer(modifier = GlanceModifier.width(4.dp))
        }
        Text(
            text = badgeText,
            style =
                TextStyle(
                    color = contentColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium
                ),
            maxLines = 1
        )
    }
}

@Composable
private fun StatusDot(snapshot: WidgetSnapshot) {
    val color =
        when {
            snapshot.needsWifi -> GlanceTheme.colors.error
            snapshot.isConnected -> GlanceTheme.colors.primary
            else -> GlanceTheme.colors.outline
        }
    Box(
        modifier =
            GlanceModifier
                .size(8.dp)
                .cornerRadius(4.dp)
                .background(color),
        content = {}
    )
}

@Composable
private fun WidgetDPad(modifier: GlanceModifier = GlanceModifier) {
    val context = LocalContext.current
    Column(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = GlanceModifier.defaultWeight())
            WidgetIconButton(
                iconRes = R.drawable.ic_widget_arrow_up,
                contentDescription = context.getString(R.string.widget_cd_dpad_up),
                onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.DPAD_UP),
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
            Spacer(modifier = GlanceModifier.defaultWeight())
        }
        Spacer(modifier = GlanceModifier.height(4.dp))
        Row(
            modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WidgetIconButton(
                iconRes = R.drawable.ic_widget_arrow_left,
                contentDescription = context.getString(R.string.widget_cd_dpad_left),
                onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.DPAD_LEFT),
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
            Spacer(modifier = GlanceModifier.width(4.dp))
            WidgetTextButton(
                label = context.getString(R.string.widget_ok),
                onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.DPAD_CENTER),
                backgroundColor = GlanceTheme.colors.primary,
                contentColor = GlanceTheme.colors.onPrimary,
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
            Spacer(modifier = GlanceModifier.width(4.dp))
            WidgetIconButton(
                iconRes = R.drawable.ic_widget_arrow_right,
                contentDescription = context.getString(R.string.widget_cd_dpad_right),
                onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.DPAD_RIGHT),
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
        }
        Spacer(modifier = GlanceModifier.height(4.dp))
        Row(
            modifier = GlanceModifier.fillMaxWidth().defaultWeight(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = GlanceModifier.defaultWeight())
            WidgetIconButton(
                iconRes = R.drawable.ic_widget_arrow_down,
                contentDescription = context.getString(R.string.widget_cd_dpad_down),
                onClick = PulseTvWidgetActionCallback.keyAction(TvKeyCodes.DPAD_DOWN),
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
            Spacer(modifier = GlanceModifier.defaultWeight())
        }
    }
}

@Composable
private fun WidgetShortcutsRow(shortcuts: List<AppShortcut>) {
    Row(
        modifier = GlanceModifier.fillMaxWidth().height(34.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        shortcuts.forEachIndexed { index, shortcut ->
            if (index > 0) {
                Spacer(modifier = GlanceModifier.width(4.dp))
            }
            WidgetTextButton(
                label = formatWidgetShortcutLabel(shortcut.label),
                onClick = PulseTvWidgetActionCallback.appLinkAction(shortcut.uri),
                backgroundColor = GlanceTheme.colors.surfaceVariant,
                contentColor = GlanceTheme.colors.onSurfaceVariant,
                fontSizeSp = 11,
                cornerRadiusDp = 12.dp,
                modifier = GlanceModifier.defaultWeight().fillMaxHeight()
            )
        }
    }
}

@Composable
private fun CompactKeyRow(
    @DrawableRes firstIcon: Int,
    firstDesc: String,
    firstAction: Action,
    firstTint: ColorProvider,
    @DrawableRes secondIcon: Int,
    secondDesc: String,
    secondAction: Action,
    secondTint: ColorProvider,
    @DrawableRes thirdIcon: Int,
    thirdDesc: String,
    thirdAction: Action,
    modifier: GlanceModifier = GlanceModifier,
    firstBackground: ColorProvider = GlanceTheme.colors.surfaceVariant,
    secondBackground: ColorProvider = GlanceTheme.colors.surfaceVariant,
    thirdTint: ColorProvider = GlanceTheme.colors.onSurface,
    thirdBackground: ColorProvider = GlanceTheme.colors.surfaceVariant
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        WidgetIconButton(
            iconRes = firstIcon,
            contentDescription = firstDesc,
            onClick = firstAction,
            backgroundColor = firstBackground,
            tintColor = firstTint,
            iconSize = 18.dp,
            cornerRadiusDp = 12.dp,
            modifier = GlanceModifier.defaultWeight().fillMaxHeight()
        )
        Spacer(modifier = GlanceModifier.width(4.dp))
        WidgetIconButton(
            iconRes = secondIcon,
            contentDescription = secondDesc,
            onClick = secondAction,
            backgroundColor = secondBackground,
            tintColor = secondTint,
            iconSize = 18.dp,
            cornerRadiusDp = 12.dp,
            modifier = GlanceModifier.defaultWeight().fillMaxHeight()
        )
        Spacer(modifier = GlanceModifier.width(4.dp))
        WidgetIconButton(
            iconRes = thirdIcon,
            contentDescription = thirdDesc,
            onClick = thirdAction,
            backgroundColor = thirdBackground,
            tintColor = thirdTint,
            iconSize = 18.dp,
            cornerRadiusDp = 12.dp,
            modifier = GlanceModifier.defaultWeight().fillMaxHeight()
        )
    }
}

@Composable
private fun WidgetIconButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    onClick: Action,
    modifier: GlanceModifier = GlanceModifier,
    backgroundColor: ColorProvider = GlanceTheme.colors.surfaceVariant,
    tintColor: ColorProvider = GlanceTheme.colors.onSurface,
    iconSize: Dp = 20.dp,
    cornerRadiusDp: Dp = 14.dp
) {
    Box(
        modifier =
            modifier
                .cornerRadius(cornerRadiusDp)
                .background(backgroundColor)
                .clickable(onClick),
        contentAlignment = Alignment.Center
    ) {
        Image(
            provider = ImageProvider(iconRes),
            contentDescription = contentDescription,
            colorFilter = ColorFilter.tint(tintColor),
            modifier = GlanceModifier.size(iconSize)
        )
    }
}

@Composable
private fun WidgetTextButton(
    label: String,
    onClick: Action,
    backgroundColor: ColorProvider,
    contentColor: ColorProvider,
    modifier: GlanceModifier = GlanceModifier,
    fontSizeSp: Int = 12,
    cornerRadiusDp: Dp = 16.dp
) {
    Box(
        modifier =
            modifier
                .cornerRadius(cornerRadiusDp)
                .background(backgroundColor)
                .clickable(onClick)
                .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style =
                TextStyle(
                    color = contentColor,
                    fontSize = fontSizeSp.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                ),
            maxLines = 1
        )
    }
}

@Composable
private fun resolveSurfaceColor(
    context: Context,
    opacityPercent: Int
): ColorProvider {
    val clamped =
        opacityPercent.coerceIn(
            UserPreferences.MIN_WIDGET_OPACITY_PERCENT,
            UserPreferences.MAX_WIDGET_OPACITY_PERCENT
        )
    val baseProvider = GlanceTheme.colors.surface
    if (clamped >= FULL_OPACITY_PERCENT) {
        return baseProvider
    }
    val alpha = clamped / ALPHA_SCALE
    val dayContext = context.withNightMode(Configuration.UI_MODE_NIGHT_NO)
    val nightContext = context.withNightMode(Configuration.UI_MODE_NIGHT_YES)
    return dayNightColorProvider(
        day = baseProvider.getColor(dayContext).copy(alpha = alpha),
        night = baseProvider.getColor(nightContext).copy(alpha = alpha)
    )
}

private fun Context.withNightMode(nightModeMask: Int): Context {
    val config = Configuration(resources.configuration)
    config.uiMode = (config.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or nightModeMask
    return createConfigurationContext(config)
}
