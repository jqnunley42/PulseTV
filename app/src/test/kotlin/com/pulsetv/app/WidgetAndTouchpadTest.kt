package com.pulsetv.app

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.pulsetv.app.ui.components.computeTouchpadStepOutcome
import com.pulsetv.app.widget.WidgetLayoutTier
import com.pulsetv.app.widget.formatWidgetShortcutLabel
import com.pulsetv.app.widget.resolveWidgetLayoutTier
import com.pulsetv.core.protocol.TvKeyCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WidgetAndTouchpadTest {
    @Test
    fun resolvesCompactDPadTallCompactStandardAndExpandedWidgetTiers() {
        // 2x2 right-side footprint on Pixel Launcher (~155dp x 165dp, and down to 96dp x 96dp)
        assertEquals(WidgetLayoutTier.COMPACT_DPAD, resolveWidgetLayoutTier(DpSize(96.dp, 96.dp)))
        assertEquals(WidgetLayoutTier.COMPACT_DPAD, resolveWidgetLayoutTier(DpSize(160.dp, 175.dp)))

        // 2x3 narrow tall footprint (~160dp x 230dp)
        assertEquals(WidgetLayoutTier.TALL_COMPACT_DPAD, resolveWidgetLayoutTier(DpSize(160.dp, 230.dp)))

        // 4x2 standard wide footprint (~310dp x 165dp)
        assertEquals(WidgetLayoutTier.STANDARD, resolveWidgetLayoutTier(DpSize(310.dp, 165.dp)))

        // 4x4 expanded deck (~310dp x 290dp)
        assertEquals(WidgetLayoutTier.EXPANDED, resolveWidgetLayoutTier(DpSize(310.dp, 290.dp)))

        assertEquals("Prime", formatWidgetShortcutLabel("Prime Video"))
    }

    @Test
    fun touchpadVelocityScalingPreservesPrecisionOnSlowDragAndAcceleratesOnFlick() {
        // Below threshold returns null
        assertNull(computeTouchpadStepOutcome(dx = 25f, dy = 4f, baseThresholdPx = 40f, speedPxPerMs = 0.4f))

        // Slow drag (0.5 px/ms) emits max 1 step and preserves exact remainder (55 - 40 = 15)
        val slow = computeTouchpadStepOutcome(dx = 55f, dy = 6f, baseThresholdPx = 40f, speedPxPerMs = 0.5f)
        assertNotNull(slow)
        assertEquals(TvKeyCodes.DPAD_RIGHT, slow?.keyCode)
        assertEquals(1, slow?.steps)
        assertEquals(15f, slow?.remX ?: 0f, 0.01f)

        // Fast flick (2.6 px/ms) lowers threshold to 22.4px (40 * 0.56) and emits up to 3 steps
        val fast = computeTouchpadStepOutcome(dx = 0f, dy = -72f, baseThresholdPx = 40f, speedPxPerMs = 2.6f)
        assertNotNull(fast)
        assertEquals(TvKeyCodes.DPAD_UP, fast?.keyCode)
        assertEquals(3, fast?.steps)
    }
}
