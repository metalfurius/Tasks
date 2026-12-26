package es.codeoverdose.taskify.client

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.codeoverdose.taskify.demo.TaskRecord

/** The selected E concept is built with vector silhouettes and bounded static
 * gradients. These tokens are native presentation, never task/account data. */
data class GravityPalette(
    val backgroundEnd: Long, val glow: Long, val heroStart: Long, val heroEnd: Long,
    val heroWave: Long, val onHero: Long, val rowStart: Long, val rowEnd: Long, val secondaryInk: Long, val dockStart: Long,
    val dockEnd: Long, val onDock: Long, val dueChip: Long, val onDueChip: Long,
)
fun TaskTheme.gravityPalette(): GravityPalette = when (this) {
    // Only the hero is luminous. Quiet tonal capsules and a darker dock retain
    // E's silhouette without giving every decorative surface equal priority.
    TaskTheme.DARK -> GravityPalette(0xFF1D1234, 0xFF34234E, 0xFF6344AB, 0xFF7954C0,
        0xFF4E327D, 0xFFFAF6FF, 0xFF21162F, 0xFF2D2040, 0xFFA89CBF, 0xFF3B285A, 0xFF241832,
        0xFFFAF6FF, 0xFF56354D, 0xFFFFAD9E)
    TaskTheme.MIDNIGHT -> GravityPalette(0xFF18112D, 0xFF251E3C, 0xFF453178, 0xFF624293,
        0xFF30204D, 0xFFFAF6FF, 0xFF101526, 0xFF1C1A30, 0xFF9CAACC, 0xFF2B2443, 0xFF191525,
        0xFFFAF6FF, 0xFF503349, 0xFFFFB6A7)
    TaskTheme.LIGHT -> GravityPalette(0xFFECE3FA, 0xFFE8DCF5, 0xFF6344AB, 0xFF7954C0,
        0xFF4E327D, 0xFFFAF6FF, 0xFFF7F3FC, 0xFFF1EAF9, 0xFF6B627E, 0xFFEBE4F4, 0xFFF2EDF8,
        0xFF35244F, 0xFF56354D, 0xFFFFAD9E)
    TaskTheme.SEPIA -> GravityPalette(0xFFF0E2EB, 0xFFEEDCE7, 0xFF654264, 0xFF795178,
        0xFF51334E, 0xFFFFF8F4, 0xFFFFF9F3, 0xFFF7EAF1, 0xFF735C69, 0xFFF0E1EA, 0xFFF5EBEF,
        0xFF442A43, 0xFF56354D, 0xFFFFB6A7)
}

/** No blur, bitmap, autonomous animation or data-bearing decoration. */
internal fun Modifier.gravityBackdrop(theme: TaskTheme): Modifier = drawBehind {
    val p = theme.gravityPalette()
    drawRect(Brush.verticalGradient(listOf(Color(theme.palette.background), Color(p.backgroundEnd))))
    drawRect(Brush.radialGradient(listOf(Color(p.glow), Color.Transparent),
        center = Offset(size.width * 1.03f, size.height * 0.05f), radius = size.width * 0.68f))
}

private fun gravityHeroShape(topDepth: Float) = GenericShape { size, _ ->
    val w = size.width; val h = size.height
    // The crown never sinks below the fixed safe label inset, including when
    // enlarged text grows the card. Bottom curves can still follow its height.
    val d = minOf(h * 0.24f, topDepth)
    moveTo(0f, d * 0.8f)
    cubicTo(0f, d * 0.08f, w * 0.12f, 0f, w * 0.29f, d * 0.29f)
    cubicTo(w * 0.48f, d * 0.625f, w * 0.49f, d, w * 0.70f, d * 0.33f)
    cubicTo(w * 0.89f, -d * 0.2f, w, d * 0.08f, w, d)
    lineTo(w, h * 0.76f)
    cubicTo(w, h * 1.01f, w * 0.90f, h * 1.02f, w * 0.76f, h * 0.92f)
    cubicTo(w * 0.60f, h * 0.82f, w * 0.54f, h * 1.02f, w * 0.30f, h * 0.98f)
    cubicTo(w * 0.12f, h * 0.96f, 0f, h * 1.03f, 0f, h * 0.76f)
    close()
}

@Composable
internal fun GravityHero(task: TaskRecord, due: String, theme: TaskTheme, onEdit: () -> Unit,
    enabled: Boolean, updating: Boolean, actions: @Composable () -> Unit) {
    val p = theme.gravityPalette()
    val density = LocalDensity.current
    val viewportWidth = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
    val expanded = density.fontScale >= 1.3f || viewportWidth < 360.dp
    val topDepth = with(density) { 24.dp.toPx() }
    val heroShape = remember(topDepth) { gravityHeroShape(topDepth) }
    val titleContent: @Composable () -> Unit = {
        Text(stringResource(if (updating) R.string.gravity_previous_feature else R.string.gravity_featured),
            color = Color(p.onHero), style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.7.sp), fontWeight = FontWeight.Medium)
        Text(task.text, Modifier.testTag("gravity-focus-title"), color = Color(p.onHero),
            fontSize = if (expanded) 24.sp else 28.sp, lineHeight = if (expanded) 29.sp else 33.sp,
            fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Box(Modifier.fillMaxWidth().testTag("gravity-focus")) {
        // Only decoration clips; the capped crown is below the safe text inset
        // for all font scales and the semantic controls retain rectangular bounds.
        Box(Modifier.matchParentSize().clip(heroShape)
            .background(Brush.linearGradient(listOf(Color(p.heroStart), Color(p.heroEnd))))) {
            Canvas(Modifier.matchParentSize()) {
                val w = size.width; val h = size.height
                drawPath(Path().apply {
                    moveTo(w * 0.48f, h)
                    cubicTo(w * 0.68f, h * 0.67f, w * 0.56f, h * 0.23f, w, h * 0.12f)
                    lineTo(w, h); close()
                }, Brush.linearGradient(listOf(Color(p.heroWave).copy(alpha = 0.12f), Color(p.heroWave))))
                drawPath(Path().apply {
                    moveTo(w * 0.31f, h)
                    cubicTo(w * 0.70f, h * 0.88f, w * 0.64f, h * 0.28f, w, h * 0.24f)
                }, Color(p.onHero).copy(alpha = 0.06f), style = Stroke(1.dp.toPx()))
            }
        }
        if (expanded) Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 4.dp, top = 28.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(end = 18.dp)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = stringResource(R.string.edit), onClick = onEdit),
                verticalArrangement = Arrangement.spacedBy(6.dp)) { titleContent() }
            // Give enlarged title its full width; date and real actions share a
            // separate row, so they never squeeze words or semantic targets.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(end = 4.dp)) { GravityDueChip(due, p) }
                actions()
            }
        } else Row(Modifier.fillMaxWidth().heightIn(min = 124.dp)
            .padding(start = 22.dp, end = 4.dp, top = 24.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).heightIn(min = 48.dp)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = stringResource(R.string.edit), onClick = onEdit),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                titleContent()
                GravityDueChip(due, p)
            }
            actions()
        }
    }
}

@Composable
private fun GravityDueChip(due: String, palette: GravityPalette) {
    Surface(shape = RoundedCornerShape(50), color = Color(palette.dueChip)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Canvas(Modifier.padding(top = 2.dp).size(13.dp)) {
                val w = size.width; val ink = Color(palette.onDueChip); val line = 1.3.dp.toPx()
                drawRoundRect(ink, Offset(w * 0.12f, w * 0.2f), Size(w * 0.76f, w * 0.68f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.08f), style = Stroke(line))
                drawLine(ink, Offset(w * 0.12f, w * 0.41f), Offset(w * 0.88f, w * 0.41f), line)
                for (x in listOf(0.3f, 0.7f)) drawLine(ink, Offset(w * x, w * 0.07f), Offset(w * x, w * 0.28f), line, StrokeCap.Round)
            }
            Text(due, Modifier.testTag("gravity-focus-date"), color = Color(palette.onDueChip), fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** One canonical task item has a native checkbox role and a circular vector
 * visual. Only the graphic changes, not its 48dp input bounds or checked state. */
@Composable
internal fun GravityCompletion(completed: Boolean, label: String, enabled: Boolean,
    color: Color, checkedColor: Color, onChecked: (Boolean) -> Unit) {
    Box(Modifier.size(48.dp).toggleable(value = completed, enabled = enabled, role = Role.Checkbox,
        onValueChange = onChecked).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(23.dp)) {
            val w = size.width; val stroke = 1.8.dp.toPx()
            val tint = if (enabled) color else color.copy(alpha = 0.6f)
            if (completed) {
                drawCircle(tint, w * 0.46f)
                drawLine(checkedColor, Offset(w * 0.25f, w * 0.49f), Offset(w * 0.43f, w * 0.67f), stroke, StrokeCap.Round)
                drawLine(checkedColor, Offset(w * 0.43f, w * 0.67f), Offset(w * 0.76f, w * 0.31f), stroke, StrokeCap.Round)
            } else drawCircle(tint, w * 0.46f, style = Stroke(stroke))
        }
    }
}

@Composable
internal fun GravityTaskPill(task: TaskRecord, date: String?, theme: TaskTheme, first: Boolean, last: Boolean,
    enabled: Boolean, onEdit: () -> Unit, actions: @Composable () -> Unit) {
    val p = theme.gravityPalette()
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        val rail = Color(p.secondaryInk)
        Box(Modifier.width(20.dp).fillMaxHeight().testTag("gravity-timeline")) {
            Canvas(Modifier.fillMaxSize()) {
                val x = size.width * 0.43f
                drawLine(rail.copy(alpha = 0.35f), Offset(x, if (first) size.height / 2 else -2.5.dp.toPx()),
                    Offset(x, if (last) size.height / 2 else size.height + 2.5.dp.toPx()), 1.dp.toPx())
                drawCircle(rail.copy(alpha = 0.7f), 3.dp.toPx(), Offset(x, size.height / 2))
            }
        }
        Row(Modifier.weight(1f)
            .background(Brush.horizontalGradient(listOf(Color(p.rowStart), Color(p.rowEnd))), shape = RoundedCornerShape(50))
            .border(0.5.dp, Color(theme.palette.primary).copy(alpha = 0.06f), RoundedCornerShape(50))
            .heightIn(min = 50.dp).padding(start = 16.dp, end = 1.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).heightIn(min = 48.dp).clickable(enabled = enabled,
                role = Role.Button, onClickLabel = stringResource(R.string.edit), onClick = onEdit)
                .padding(vertical = if (date == null) 10.dp else 5.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(task.text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 21.sp),
                    fontWeight = FontWeight.Normal, color = MaterialTheme.colorScheme.onSurface,
                    maxLines = if (LocalDensity.current.fontScale >= 1.3f) 2 else 1, overflow = TextOverflow.Ellipsis,
                    textDecoration = if (task.completed) TextDecoration.LineThrough else null)
                if (date != null) Text(date, color = if (task.completed) MaterialTheme.colorScheme.onSurfaceVariant else Color(theme.palette.due),
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            actions()
        }
    }
}

/** Quiet board card. Unlike the timeline pill, its text receives the full
 * available lane width; date and unchanged 48dp controls never squeeze it. */
@Composable
internal fun GravityKanbanCard(task: TaskRecord, date: String?, theme: TaskTheme,
    enabled: Boolean, onEdit: () -> Unit, actions: @Composable () -> Unit) {
    val lane = if (task.completed) "completed" else "pending"
    Surface(Modifier.fillMaxWidth().testTag("kanban-card-$lane-" + task.id),
        shape = RoundedCornerShape(16.dp), color = Color(theme.gravityPalette().rowStart),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 4.dp)) {
            Column(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = stringResource(R.string.edit), onClick = onEdit)
                .padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(task.text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 17.sp, lineHeight = 21.sp),
                    color = MaterialTheme.colorScheme.onSurface, maxLines = if (LocalDensity.current.fontScale >= 1.3f) 4 else 3,
                    overflow = TextOverflow.Ellipsis, textDecoration = if (task.completed) TextDecoration.LineThrough else null)
                if (date != null) Text(date, color = if (task.completed) MaterialTheme.colorScheme.onSurfaceVariant else Color(theme.palette.due),
                    style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) { actions() }
        }
    }
}

@Composable
internal fun KanbanLaneHeader(completed: Boolean, count: Int, active: Boolean) {
    val lane = if (completed) "completed" else "pending"
    Row(Modifier.fillMaxWidth().padding(top = 9.dp, bottom = 3.dp)
        .testTag("kanban-lane-$lane").semantics { heading(); selected = active },
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(if (completed) R.string.completed else R.string.pending), Modifier.weight(1f),
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surfaceVariant) {
            Text(count.toString(), Modifier.padding(horizontal = 11.dp, vertical = 4.dp).testTag("kanban-count-$lane"),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
internal fun GravitySummary(title: String, theme: TaskTheme) {
    Surface(Modifier.fillMaxWidth().testTag("gravity-summary"), shape = RoundedCornerShape(22.dp),
        color = Color(theme.gravityPalette().rowStart)) {
        Text(title, Modifier.padding(horizontal = 18.dp, vertical = 14.dp).testTag("gravity-focus-title"),
            fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun GravityPersonality(text: String, theme: TaskTheme, receipt: TaskFeedback? = null, onDismiss: (() -> Unit)? = null) {
    val p = theme.gravityPalette()
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
        .background(Brush.horizontalGradient(listOf(Color(p.rowStart), Color(p.rowEnd))))
        .padding(horizontal = 14.dp, vertical = 10.dp).testTag("personality-workload"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        if (receipt != null) GravityReceiptMark(receipt, Color(theme.palette.success)) else Canvas(Modifier.size(16.dp)) {
            val w = size.width
            val star = Path().apply {
                moveTo(w * 0.42f, 0f); quadraticTo(w * 0.45f, w * 0.36f, w * 0.8f, w * 0.44f)
                quadraticTo(w * 0.46f, w * 0.46f, w * 0.42f, w * 0.9f)
                quadraticTo(w * 0.37f, w * 0.48f, 0f, w * 0.44f)
                quadraticTo(w * 0.36f, w * 0.37f, w * 0.42f, 0f); close()
            }
            drawPath(star, Color(p.secondaryInk))
            drawCircle(Color(p.secondaryInk), w * 0.055f, Offset(w * 0.89f, w * 0.12f))
        }
        Text(text, color = if (receipt == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            fontSize = 13.sp, lineHeight = 18.sp,
            fontWeight = if (receipt == null) FontWeight.Normal else FontWeight.Medium, fontStyle = if (receipt == null) FontStyle.Italic else FontStyle.Normal,
            modifier = Modifier.weight(1f), maxLines = if (receipt == null) 3 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
        if (receipt != null && onDismiss != null) {
            val dismissLabel = stringResource(R.string.dismiss_feedback)
            val ink = MaterialTheme.colorScheme.onSurface
            IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp).testTag("dismiss-feedback")
                .semantics { contentDescription = dismissLabel }) {
                Canvas(Modifier.size(18.dp)) {
                    val w = size.width; val stroke = 1.8.dp.toPx()
                    drawLine(ink, Offset(w * 0.2f, w * 0.2f), Offset(w * 0.8f, w * 0.8f), stroke, StrokeCap.Round)
                    drawLine(ink, Offset(w * 0.8f, w * 0.2f), Offset(w * 0.2f, w * 0.8f), stroke, StrokeCap.Round)
                }
            }
        }
    }
}

/** Only the confirmed applied receipt gets this bounded decorative accent. */
@Composable
internal fun GravityMark(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    Canvas(modifier.size(26.dp)) {
        val w = size.width; val stroke = 2.dp.toPx()
        drawOval(color, topLeft = Offset(w * 0.18f, w * 0.1f), size = Size(w * 0.64f, w * 0.80f), style = Stroke(stroke))
        drawLine(color, Offset(w * 0.28f, w * 0.52f), Offset(w * 0.44f, w * 0.68f), stroke, StrokeCap.Round)
        drawLine(color, Offset(w * 0.44f, w * 0.68f), Offset(w * 0.76f, w * 0.32f), stroke, StrokeCap.Round)
    }
}
@Composable
internal fun GravityReceiptMark(receipt: TaskFeedback, color: Color) {
    val progress = GravityMotion.accent(receipt.lease to receipt.operationId)
    GravityMark(Modifier.graphicsLayer { val value = progress.value; scaleX = 0.82f + 0.18f * value; scaleY = scaleX; rotationZ = -12f * (1f - value) }, color)
}

private enum class DockIcon { TASKS, COMPLETED, HISTORY, ADD }
@Composable
private fun GravityDockIcon(icon: DockIcon, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(22.dp)) {
        val w = size.width; val stroke = 1.8.dp.toPx()
        fun line(a: Offset, b: Offset) = drawLine(color, a, b, stroke, StrokeCap.Round)
        when (icon) {
            DockIcon.TASKS -> {
                val house = Path().apply { moveTo(w * 0.14f, w * 0.44f); lineTo(w * 0.5f, w * 0.13f); lineTo(w * 0.86f, w * 0.44f); lineTo(w * 0.86f, w * 0.86f); lineTo(w * 0.58f, w * 0.86f); lineTo(w * 0.58f, w * 0.60f); lineTo(w * 0.42f, w * 0.60f); lineTo(w * 0.42f, w * 0.86f); lineTo(w * 0.14f, w * 0.86f); close() }
                drawPath(house, color)
            }
            DockIcon.COMPLETED -> {
                drawCircle(color, w * 0.4f, style = Stroke(stroke))
                line(Offset(w * 0.29f, w * 0.49f), Offset(w * 0.45f, w * 0.65f)); line(Offset(w * 0.45f, w * 0.65f), Offset(w * 0.73f, w * 0.32f))
            }
            DockIcon.HISTORY -> {
                drawCircle(color, w * 0.4f, style = Stroke(stroke)); line(Offset(w * 0.5f, w * 0.25f), Offset(w * 0.5f, w * 0.52f)); line(Offset(w * 0.5f, w * 0.52f), Offset(w * 0.69f, w * 0.63f))
            }
            DockIcon.ADD -> { line(Offset(w * 0.2f, w * 0.5f), Offset(w * 0.8f, w * 0.5f)); line(Offset(w * 0.5f, w * 0.2f), Offset(w * 0.5f, w * 0.8f)) }
        }
    }
}

@Composable
internal fun GravityDock(tab: String, theme: TaskTheme, canNavigate: Boolean, canAdd: Boolean,
    onPending: () -> Unit, onCompleted: () -> Unit, onAdd: () -> Unit, onHistory: () -> Unit) {
    val p = theme.gravityPalette()
    Box(Modifier.fillMaxWidth().testTag("gravity-dock").imePadding()) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width; val h = size.height
            val path = Path().apply {
                moveTo(0f, h * 0.34f)
                cubicTo(w * 0.10f, -h * 0.04f, w * 0.20f, h * 0.03f, w * 0.31f, h * 0.17f)
                cubicTo(w * 0.42f, h * 0.33f, w * 0.45f, h * 0.08f, w * 0.68f, h * 0.10f)
                cubicTo(w * 0.85f, h * 0.04f, w * 0.96f, h * 0.14f, w, h * 0.26f)
                lineTo(w, h); lineTo(0f, h); close()
            }
            drawPath(path, Brush.linearGradient(listOf(Color(p.dockStart), Color(p.dockEnd))))
        }
        Row(Modifier.fillMaxWidth().navigationBarsPadding().selectableGroup().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.Bottom) {
            DockTab(stringResource(R.string.pending), "pending", DockIcon.TASKS, tab == "pending", canNavigate, Modifier.weight(1.2f), theme, onPending)
            Box(Modifier.weight(0.8f).heightIn(min = 82.dp).padding(bottom = 16.dp), contentAlignment = Alignment.TopCenter) {
                val addSource = remember { MutableInteractionSource() }; val addScale = GravityMotion.pressed(addSource)
                val addLabel = stringResource(R.string.draft_label)
                Surface(onClick = onAdd, enabled = canAdd, interactionSource = addSource,
                    modifier = Modifier.size(56.dp).testTag("add-task").semantics { contentDescription = addLabel },
                    shape = CircleShape, color = if (canAdd) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = if (canAdd) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant) {
                    Box(Modifier.fillMaxSize().background(if (canAdd)
                        Brush.linearGradient(listOf(lerp(MaterialTheme.colorScheme.primary, Color.White, 0.06f), MaterialTheme.colorScheme.primary))
                        else Brush.linearGradient(listOf(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.surfaceVariant))),
                        contentAlignment = Alignment.Center) {
                        GravityDockIcon(DockIcon.ADD, if (canAdd) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            Modifier.graphicsLayer { scaleX = addScale.value; scaleY = addScale.value })
                    }
                }
            }
            DockTab(stringResource(R.string.completed), "completed", DockIcon.COMPLETED, tab == "completed", canNavigate, Modifier.weight(1.12f), theme, onCompleted)
            DockTab(stringResource(R.string.history), "history", DockIcon.HISTORY, tab == "history", canNavigate, Modifier.weight(1f), theme, onHistory)
        }
    }
}

@Composable
private fun DockTab(label: String, tag: String, icon: DockIcon, selected: Boolean, enabled: Boolean,
    modifier: Modifier, theme: TaskTheme, onClick: () -> Unit) {
    val tint by GravityMotion.selection(if (selected) Color(theme.gravityPalette().onDock) else Color(theme.gravityPalette().secondaryInk), "gravity-dock-background")
    val foreground = if (enabled) tint else MaterialTheme.colorScheme.outline
    val viewportWidth = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val compact = LocalDensity.current.fontScale >= 1.3f || viewportWidth < 360.dp
    val visibleLabel = if (!compact) label else stringResource(when (tag) {
        "pending" -> R.string.gravity_pending_short
        "completed" -> R.string.gravity_completed_short
        else -> R.string.gravity_history_short
    })
    Column(modifier.heightIn(min = 76.dp)
        .testTag(tag).selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick)
        .semantics { contentDescription = label }
        .padding(horizontal = 2.dp, vertical = 10.dp), verticalArrangement = Arrangement.Bottom,
        horizontalAlignment = Alignment.CenterHorizontally) {
        // Stable layout bounds for the decorative Canvas; accessibility belongs
        // to this whole selectable tab, not to an independent icon action.
        Box(Modifier.size(22.dp).testTag("dock-icon-" + tag), contentAlignment = Alignment.Center) {
            GravityDockIcon(icon, foreground)
        }
        Spacer(Modifier.height(4.dp))
        Text(visibleLabel, Modifier.clearAndSetSemantics {},
            color = if (enabled) Color(if (selected) theme.gravityPalette().onDock else theme.gravityPalette().secondaryInk) else MaterialTheme.colorScheme.outline,
            fontSize = 11.5.sp, lineHeight = 15.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
    }
}
