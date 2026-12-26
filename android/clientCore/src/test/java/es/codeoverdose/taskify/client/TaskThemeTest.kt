package es.codeoverdose.taskify.client

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Test

class TaskThemeTest {
    private fun luminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val s = ((argb shr shift) and 255).toDouble() / 255.0
            return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
    private fun ratio(a: Long, b: Long): Double {
        val x = luminance(a); val y = luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    @Test fun fourActualThemeIdsAndDefaultAreStable() {
        assertEquals(listOf("light", "dark", "sepia", "midnight"), TaskTheme.entries.map { it.id })
        for (theme in TaskTheme.entries) assertEquals(theme, TaskTheme.fromId(theme.id))
        assertEquals(TaskTheme.DARK, TaskTheme.fromId(null))
        assertEquals(TaskTheme.DARK, TaskTheme.fromId("unknown"))
        assertFalse(TaskTheme.LIGHT.dark); assertFalse(TaskTheme.SEPIA.dark)
        assertTrue(TaskTheme.DARK.dark); assertTrue(TaskTheme.MIDNIGHT.dark)
        assertEquals(0xFFF5F4FCL, TaskTheme.LIGHT.palette.background)
        assertEquals(0xFF0D1024L, TaskTheme.DARK.palette.background)
        assertEquals(0xFFF7F1E5L, TaskTheme.SEPIA.palette.background)
        assertEquals(0xFF080C1BL, TaskTheme.MIDNIGHT.palette.background)
    }

    @Test fun actualPaletteForegroundsMeetAccessibleContrast() {
        for (theme in TaskTheme.entries) {
            val p = theme.palette
            val textPairs = listOf(
                p.onSurface to p.background, p.onSurface to p.surface,
                p.onSurfaceVariant to p.background, p.onSurfaceVariant to p.surface, p.onSurfaceVariant to p.surfaceVariant,
                p.primary to p.background, p.primary to p.surface, p.onPrimary to p.primary,
                p.onPrimaryContainer to p.primaryContainer, p.onSecondaryContainer to p.secondaryContainer,
                p.error to p.background, p.error to p.surface,
            )
            for ((a,b) in textPairs) assertTrue(theme.id + " text ratio " + ratio(a,b), ratio(a,b) >= 4.5)
            assertTrue(theme.id + " outline", ratio(p.outline,p.background) >= 3.0)
            assertTrue(theme.id + " surface outline", ratio(p.outline,p.surfaceVariant) >= 3.0)
        }
    }
}
