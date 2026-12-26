package es.codeoverdose.taskify.client

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color

/** Finite decorative motion only. Compose animators honor the platform
 * MotionDurationScale (including zero); no effect holds an old data node. */
internal object GravityMotion {
    const val SELECT_MS = 170
    const val PRESS_MS = 120
    const val ACCENT_MS = 180

    @Composable
    fun selection(target: Color, label: String): State<Color> {
        val palette = MaterialTheme.colorScheme
        // Never interpolate the previous theme's background under the new
        // foreground: cross-palette frames could make labels unreadable.
        return key(palette.primary, palette.primaryContainer, palette.surface, palette.background, palette.outline) {
            animateColorAsState(target, tween(SELECT_MS, easing = FastOutSlowInEasing), label = label)
        }
    }

    // Apply only to the inner glyph/label, never the interactive bounds.
    @Composable
    fun pressed(source: InteractionSource, contraction: Float = 0.94f): State<Float> {
        val pressed by source.collectIsPressedAsState()
        return animateFloatAsState(if (pressed) contraction else 1f,
            tween(PRESS_MS, easing = FastOutSlowInEasing), label = "gravity-press")
    }

    // Per explicitly visible entrance/receipt. No repeating animation, delay,
    // publication, haptic callback, or async operation from an animation.
    @Composable
    fun accent(key: Any, visible: Boolean = true): State<Float> {
        val progress = remember(key, visible) { Animatable(if (visible) 0f else 1f) }
        LaunchedEffect(progress) {
            if (visible) progress.animateTo(1f, tween(ACCENT_MS, easing = FastOutSlowInEasing))
        }
        return progress.asState()
    }
}
