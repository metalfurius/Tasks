package es.codeoverdose.taskify.client

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Worst-case overlap of all translucent ornaments keeps functional text contrast
// above 4.5:1 even in a narrow viewport. Shared with the exact palette test.
internal val gravityOrbitAlphas = listOf(0.015f, 0.02f, 0.02f)

/** Static, vector-only Gravity mark. No animation, raster effects or repeated redraw loop. */
@Composable
internal fun GravityMark(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    Canvas(modifier.size(26.dp)) {
        val w = size.width
        val stroke = 2.dp.toPx()
        drawOval(color, topLeft = Offset(w * 0.18f, w * 0.1f), size = Size(w * 0.64f, w * 0.80f), style = Stroke(stroke))
        drawLine(color, Offset(w * 0.28f, w * 0.52f), Offset(w * 0.44f, w * 0.68f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.44f, w * 0.68f), Offset(w * 0.76f, w * 0.32f), stroke, StrokeCap.Round)
        drawArc(color.copy(alpha = 0.55f), -20f, 68f, false,
            topLeft = Offset(w * 0.06f, w * 0.21f), size = Size(w * 0.88f, w * 0.58f), style = Stroke(1.dp.toPx()))
    }
}

@Composable
internal fun GravityFocusCard(focus: GravityFocus, dueSummary: String?, pendingCount: Int, theme: TaskTheme, entrance: State<Float>, onOpen: (String) -> Unit) {
    val next = focus.next
    val expandedText = LocalDensity.current.fontScale >= 1.3f
    val jumpLabel = stringResource(R.string.gravity_open_due)
    val modifier = if (next == null) Modifier else Modifier.clickable(
        onClickLabel = jumpLabel, role = Role.Button, onClick = { onOpen(next.id) },
    )
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("gravity-focus").then(modifier),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Box {
            // Organic orbit stays on the right and never becomes an interactive or
            // animated layer. Foreground text uses the high-contrast approved tokens.
            val orbit = MaterialTheme.colorScheme.primary
            Canvas(Modifier.matchParentSize()) {
                val w = size.width
                val h = size.height
                val diameter = h * 1.8f
                val origin = Offset(w - diameter * 0.69f, -h * 0.35f)
                drawCircle(orbit.copy(alpha = gravityOrbitAlphas[0]), diameter * 0.5f, origin + Offset(diameter * 0.5f, diameter * 0.5f))
                drawArc(orbit.copy(alpha = gravityOrbitAlphas[1]), 36f, 248f, false,
                    topLeft = origin, size = Size(diameter, diameter), style = Stroke(1.5.dp.toPx()))
                drawArc(orbit.copy(alpha = gravityOrbitAlphas[2]), 205f, 218f, false,
                    topLeft = origin + Offset(diameter * 0.19f, diameter * 0.17f),
                    size = Size(diameter * 0.73f, diameter * 0.68f), style = Stroke(1.dp.toPx()))
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.gravity_next_due), Modifier.weight(1f),
                        style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.7.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (next != null) Canvas(Modifier.size(16.dp).graphicsLayer {
                        val progress = entrance.value
                        translationX = (1f - progress) * (-3.dp.toPx())
                        rotationZ = -12f * (1f - progress)
                    }) {
                        val w = size.width
                        val stroke = 1.6.dp.toPx()
                        drawLine(orbit, Offset(w * 0.2f, w * 0.8f), Offset(w * 0.78f, w * 0.2f), stroke, StrokeCap.Round)
                        drawLine(orbit, Offset(w * 0.42f, w * 0.2f), Offset(w * 0.78f, w * 0.2f), stroke, StrokeCap.Round)
                        drawLine(orbit, Offset(w * 0.78f, w * 0.2f), Offset(w * 0.78f, w * 0.56f), stroke, StrokeCap.Round)
                    }
                }
                val title = when {
                    next != null -> next.text
                    focus.overdue > 0 -> pluralStringResource(R.plurals.gravity_overdue_count, focus.overdue, focus.overdue)
                    else -> stringResource(R.string.gravity_no_due)
                }
                Text(title, Modifier.fillMaxWidth().testTag("gravity-focus-title"),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = if (next == null && expandedText) 2 else 1, overflow = TextOverflow.Ellipsis,
                    color = if (next == null && focus.overdue > 0) Color(theme.palette.due)
                    else MaterialTheme.colorScheme.onPrimaryContainer)
                if (next != null && dueSummary != null && expandedText) {
                    Text(dueSummary, Modifier.fillMaxWidth().testTag("gravity-focus-date"),
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = Color(theme.palette.due))
                    if (focus.overdue > 0) Text(pluralStringResource(R.plurals.gravity_overdue_count, focus.overdue, focus.overdue),
                        color = Color(theme.palette.due), style = MaterialTheme.typography.labelSmall)
                } else if (next != null && dueSummary != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(dueSummary, Modifier.weight(1f, fill = false).testTag("gravity-focus-date"),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = Color(theme.palette.due), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (focus.overdue > 0) Text(pluralStringResource(R.plurals.gravity_overdue_count, focus.overdue, focus.overdue),
                            color = Color(theme.palette.due), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else if (focus.overdue > 0) Text(stringResource(R.string.gravity_no_due), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(TaskPersonality.workload(pendingCount)), Modifier.testTag("personality-workload"),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expandedText) 2 else 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The selection is immediately truthful; only the decorative surface tint eases. */
@Composable
internal fun GravityFilter(label: String, tag: String, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val background by GravityMotion.selection(
        if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.background, "gravity-filter-background")
    // Keep the 3:1 control boundary opaque in every frame, even before the
    // newly selected tint arrives. Only the decorative fill transitions.
    Surface(modifier.heightIn(min = 48.dp).testTag(tag)
        .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        shape = RoundedCornerShape(16.dp), color = background, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 4.dp),
            contentAlignment = Alignment.CenterStart) {
            Text(label, color = when {
                !enabled -> MaterialTheme.colorScheme.outline
                selected -> MaterialTheme.colorScheme.onPrimaryContainer
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
                style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The real applied acknowledgment gets one decorative checkmark; no delayed text. */
@Composable
internal fun GravityReceiptMark(receipt: TaskFeedback, color: Color) {
    val progress = GravityMotion.accent(receipt.lease to receipt.operationId)
    GravityMark(Modifier.graphicsLayer {
        val value = progress.value
        scaleX = 0.82f + 0.18f * value
        scaleY = scaleX
        rotationZ = -12f * (1f - value)
    }, color)
}

private enum class DockIcon { TASKS, HISTORY, ADD }

@Composable
private fun GravityDockIcon(icon: DockIcon, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(22.dp)) {
        val w = size.width
        val stroke = 2.dp.toPx()
        fun line(a: Offset, b: Offset) = drawLine(color, a, b, stroke, StrokeCap.Round)
        when (icon) {
            DockIcon.TASKS -> {
                for (fraction in listOf(0.25f, 0.5f, 0.75f)) {
                    line(Offset(w * 0.39f, w * fraction), Offset(w * 0.84f, w * fraction))
                    line(Offset(w * 0.12f, w * (fraction - 0.02f)), Offset(w * 0.18f, w * (fraction + 0.04f)))
                    line(Offset(w * 0.18f, w * (fraction + 0.04f)), Offset(w * 0.28f, w * (fraction - 0.07f)))
                }
            }
            DockIcon.HISTORY -> {
                drawArc(color, -90f, 298f, false, topLeft = Offset(w * 0.12f, w * 0.12f),
                    size = Size(w * 0.76f, w * 0.76f), style = Stroke(stroke, cap = StrokeCap.Round))
                line(Offset(w * 0.12f, w * 0.37f), Offset(w * 0.12f, w * 0.12f))
                line(Offset(w * 0.12f, w * 0.12f), Offset(w * 0.36f, w * 0.12f))
                line(Offset(w * 0.5f, w * 0.27f), Offset(w * 0.5f, w * 0.52f))
                line(Offset(w * 0.5f, w * 0.52f), Offset(w * 0.69f, w * 0.63f))
            }
            DockIcon.ADD -> {
                line(Offset(w * 0.2f, w * 0.5f), Offset(w * 0.8f, w * 0.5f))
                line(Offset(w * 0.5f, w * 0.2f), Offset(w * 0.5f, w * 0.8f))
            }
        }
    }
}

@Composable
internal fun GravityDock(history: Boolean, canNavigate: Boolean, canAdd: Boolean, onTasks: () -> Unit, onAdd: () -> Unit, onHistory: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxWidth().testTag("gravity-dock")) {
        Box(Modifier.navigationBarsPadding().imePadding().padding(start = 10.dp, end = 10.dp, top = 3.dp, bottom = 5.dp)) {
            Surface(
                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.32f)),
            ) {
                Row(Modifier.fillMaxWidth().selectableGroup().padding(horizontal = 7.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DockTab(stringResource(R.string.gravity_tasks), "dock-tasks", DockIcon.TASKS, !history, canNavigate, Modifier.weight(1f), onTasks)
                    val add = stringResource(R.string.draft_label)
                    val addSource = remember { MutableInteractionSource() }
                    val addScale = GravityMotion.pressed(addSource)
                    Surface(
                        onClick = onAdd, enabled = canAdd, interactionSource = addSource,
                        modifier = Modifier.size(54.dp).testTag("add-task").semantics { contentDescription = add },
                        shape = CircleShape,
                        color = if (canAdd) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor = if (canAdd) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            GravityDockIcon(DockIcon.ADD, if (canAdd) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                Modifier.graphicsLayer { scaleX = addScale.value; scaleY = addScale.value })
                        }
                    }
                    DockTab(stringResource(R.string.history), "history", DockIcon.HISTORY, history, canNavigate, Modifier.weight(1f), onHistory)
                }
            }
        }
    }
}

@Composable
private fun DockTab(label: String, tag: String, icon: DockIcon, selected: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val background by GravityMotion.selection(
        if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface, "gravity-dock-background")
    Surface(
        modifier = modifier.heightIn(min = 54.dp).testTag(tag)
            .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick),
        color = background,
        shape = RoundedCornerShape(18.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            val tint = when {
                !enabled -> MaterialTheme.colorScheme.outline
                selected -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            GravityDockIcon(icon, tint)
            Text(label, style = MaterialTheme.typography.labelMedium, color = tint,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 2)
        }
    }
}
