package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import java.time.Instant
import kotlin.math.pow
import org.junit.Assert.*
import org.junit.Test

class GravityProjectionTest {
    private val owner = "synthetic-owner"
    private fun task(id: String, due: TaskInstant?, order: Double, completed: Boolean = false, user: String = owner) =
        TaskRecord(id, "Synthetic " + id, completed, user, order, TaskInstant(1, 0), due)

    @Test fun focusUsesExactFutureInstantStableIdAndOwnerWithoutChangingManualOrder() {
        val now = Instant.ofEpochSecond(100, 123)
        val rows = listOf(
            task("first-manual", TaskInstant(102, 0), 1.0),
            task("later-nano", TaskInstant(101, 2), 2.0),
            task("z-tie", TaskInstant(101, 1), 3.0),
            task("a-tie", TaskInstant(101, 1), 4.0),
            task("overdue", TaskInstant(100, 122), 5.0),
            task("exact-now", TaskInstant(100, 123), 6.0),
            task("completed", TaskInstant(100, 124), 7.0, completed = true),
            task("foreign", TaskInstant(100, 124), 8.0, user = "other"),
            task("undated", null, 9.0),
        )
        val before = rows.toList()
        val result = TaskifyViews.gravityFocus(rows, owner, now)
        assertEquals("a-tie", result.next?.id)
        assertEquals(2, result.overdue)
        assertEquals(before, rows)
        assertEquals(listOf("first-manual", "later-nano", "z-tie", "a-tie", "overdue", "exact-now", "undated"),
            TaskifyViews.tasks(rows, owner, false, "").map { it.id })
        assertEquals("later-nano", TaskifyViews.gravityFocus(rows, owner, Instant.ofEpochSecond(101, 1)).next?.id)
        assertEquals(4, TaskifyViews.gravityFocus(rows, owner, Instant.ofEpochSecond(101, 1)).overdue)
    }

    @Test fun undatedCompletedForeignAndOverdueOnlyNeverInventUpcomingTask() {
        val now = Instant.ofEpochSecond(100)
        val rows = listOf(task("undated", null, 0.0), task("someone-completed", TaskInstant(200, 0), 1.0, completed = true),
            task("foreign-due", TaskInstant(200, 0), 2.0, user = "other"))
        assertEquals(GravityFocus(null, 0), TaskifyViews.gravityFocus(rows, owner, now))
        val late = TaskifyViews.gravityFocus(rows + task("expired", TaskInstant(99, 0), 3.0), owner, now)
        assertEquals(GravityFocus(null, 1), late)
        assertEquals(GravityFocus(null, 0), TaskifyViews.gravityFocus(emptyList(), owner, now))
    }

    private fun luminance(rgb: Long): Double {
        fun linear(channel: Long): Double {
            val c = channel / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(rgb shr 16 and 255) + 0.7152 * linear(rgb shr 8 and 255) + 0.0722 * linear(rgb and 255)
    }
    private fun contrast(a: Long, b: Long): Double {
        val one = luminance(a); val two = luminance(b)
        return (maxOf(one, two) + 0.05) / (minOf(one, two) + 0.05)
    }

    // Blend opaque source-over in sRGB, rounding each layer to actual 8-bit pixels.
    private fun composite(background: Long, foreground: Long, alpha: Float): Long {
        var result = 0xFF000000L
        for (shift in listOf(16, 8, 0)) {
            val under = (background shr shift and 255).toDouble()
            val over = (foreground shr shift and 255).toDouble()
            val channel = kotlin.math.round(under * (1.0 - alpha) + over * alpha).toLong()
            result = result or (channel shl shift)
        }
        return result
    }

    @Test fun orbitMaximumOverlapPreservesFunctionalContrastOnEveryTheme() {
        for (theme in TaskTheme.entries) {
            val p = theme.palette
            val worst = gravityOrbitAlphas.fold(p.primaryContainer) { bg, alpha -> composite(bg, p.primary, alpha) }
            for (foreground in listOf(p.onPrimaryContainer, p.onSurfaceVariant, p.primary, p.due)) {
                assertTrue(theme.id + ": ornament overlap contrast", contrast(foreground, worst) >= 4.5)
            }
        }
    }

    @Test fun approvedFourThemeTokensAndFunctionalContrastAreExact() {
        val expected = mapOf(
            TaskTheme.DARK to listOf(0xFF0D1024, 0xFF171B35, 0xFF28284F, 0xFFB9B5FF, 0xFFF4F3FF, 0xFFB8BEDD, 0xFF8288AE, 0xFF211B4D),
            TaskTheme.LIGHT to listOf(0xFFF5F4FC, 0xFFFFFFFF, 0xFFE6E3FB, 0xFF4C48AC, 0xFF1B1B33, 0xFF535575, 0xFF797D9A, 0xFFFFFFFF),
            TaskTheme.MIDNIGHT to listOf(0xFF080C1B, 0xFF12182B, 0xFF1C2947, 0xFFA5C7FF, 0xFFEFF4FF, 0xFFB7C5E2, 0xFF8292B6, 0xFF12264A),
            TaskTheme.SEPIA to listOf(0xFFF7F1E5, 0xFFFFFBF1, 0xFFECE1ED, 0xFF68466D, 0xFF332C32, 0xFF665761, 0xFF927A82, 0xFFFFFFFF),
        )
        for (theme in TaskTheme.entries) {
            val p = theme.palette
            assertEquals(expected[theme], listOf(p.background, p.surface, p.primaryContainer, p.primary, p.onSurface, p.onSurfaceVariant, p.outline, p.onPrimary))
            for (background in listOf(p.background, p.surface, p.primaryContainer)) {
                for (foreground in listOf(p.onSurface, p.onSurfaceVariant, p.primary, p.due, p.success, p.error)) {
                    assertTrue(theme.id + ": foreground contrast", contrast(foreground, background) >= 4.5)
                }
                assertTrue(theme.id + ": interactive outline contrast", contrast(p.outline, background) >= 3.0)
            }
            assertTrue(theme.id + ": accent button contrast", contrast(p.onPrimary, p.primary) >= 7.0)
            assertTrue(theme.id + ": inverse action contrast", contrast(p.primaryContainer, p.onSurface) >= 4.5)
        }
    }
}
