package dev.bilby.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class SheetMergeTest {

    @Test
    fun returnsZeroOutsideMergeZoneAndOneAtTop() {
        assertEquals(0f, computeSheetMergeFraction(offsetPx = 240f, mergeZonePx = 64f), 0f)
        assertEquals(0f, computeSheetMergeFraction(offsetPx = 64f, mergeZonePx = 64f), 0f)
        assertEquals(1f, computeSheetMergeFraction(offsetPx = 0f, mergeZonePx = 64f), 0f)
        assertEquals(1f, computeSheetMergeFraction(offsetPx = -12f, mergeZonePx = 64f), 0f)
    }

    @Test
    fun interpolatesLinearlyInsideMergeZone() {
        assertEquals(0.25f, computeSheetMergeFraction(offsetPx = 48f, mergeZonePx = 64f), 0.0001f)
        assertEquals(0.5f, computeSheetMergeFraction(offsetPx = 32f, mergeZonePx = 64f), 0.0001f)
        assertEquals(0.75f, computeSheetMergeFraction(offsetPx = 16f, mergeZonePx = 64f), 0.0001f)
    }

    @Test
    fun respectsNonZeroAnchorTopAndGuardsInvalidInputs() {
        assertEquals(0.5f, computeSheetMergeFraction(offsetPx = 80f, mergeZonePx = 64f, anchorTopPx = 48f), 0.0001f)
        assertEquals(1f, computeSheetMergeFraction(offsetPx = 48f, mergeZonePx = 64f, anchorTopPx = 48f), 0f)
        assertEquals(0f, computeSheetMergeFraction(offsetPx = Float.NaN, mergeZonePx = 64f), 0f)
        assertEquals(0f, computeSheetMergeFraction(offsetPx = 0f, mergeZonePx = 0f), 0f)
        assertEquals(0f, computeSheetMergeFraction(offsetPx = 0f, mergeZonePx = -10f), 0f)
    }
}
