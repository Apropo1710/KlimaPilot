package de.klimapilot.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin

/*
 * Lüfter und Lamellen als Bildchen mit ‹ › zum Durchschalten (seit 0.5.103). Eigene Zeichnungen,
 * keine Grafiken aus der Original-App. Mehrere Tipps hintereinander werden wie bei der Temperatur
 * gesammelt und erst nach einer kurzen Pause als ein Befehl geschickt.
 */

private val IconOn = Color(0xFF1565C0)
private val IconOff = Color(0xFFC6D5E4)
private val IconBody = Color(0xFF5B7A99)
private val StepMuted = Color(0xFF63748A)
private val StepText = Color(0xFF172334)

/** Lüfterstufe: 0 Auto, 1 Leise … 4 Hoch – vier Balken, die gewählten blau. */
@Composable
internal fun FanLevelIcon(level: Int, modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = 46.dp, height = 30.dp)) {
        val bars = 4
        val gap = size.width * 0.06f
        val w = (size.width - gap * (bars - 1)) / bars
        for (i in 0 until bars) {
            val h = size.height * (0.3f + 0.7f * (i + 1) / bars)
            val on = level in 1..4 && i < level
            drawRoundRect(
                color = if (on) IconOn else IconOff,
                topLeft = Offset(i * (w + gap), size.height - h),
                size = Size(w, h),
                cornerRadius = CornerRadius(3.dp.toPx()),
            )
        }
        if (level == 0) drawAutoBadge()
    }
}

/** Vertikale Lamelle: 0 Auto (Schwenken), 1 ganz oben … 4 ganz unten – Gerät von der Seite mit Luftstrahl. */
@Composable
internal fun VerticalVaneIcon(position: Int, modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = 46.dp, height = 30.dp)) {
        // Innengerät als flacher Kasten oben links, Luft tritt unten rechts aus.
        drawRoundRect(IconBody, Offset(0f, 0f), Size(size.width * 0.42f, size.height * 0.28f), CornerRadius(3.dp.toPx()))
        val origin = Offset(size.width * 0.36f, size.height * 0.28f)
        val length = size.width * 0.6f
        // Winkel unter der Waagerechten: oben flach, unten steil.
        val angles = listOf(12f, 30f, 48f, 66f)
        if (position in 1..4) {
            drawJet(origin, angles[position - 1], length, IconOn, 3.5f)
        } else {
            angles.forEach { drawJet(origin, it, length, IconOff, 2.5f) }
            drawAutoBadge()
        }
    }
}

/** Horizontale Lamelle: 0 Auto, 1 links außen … 7 rechts außen – Gerät von vorn mit Luftstrahl. */
@Composable
internal fun HorizontalVaneIcon(position: Int, modifier: Modifier = Modifier) {
    Canvas(modifier.size(width = 46.dp, height = 30.dp)) {
        drawRoundRect(IconBody, Offset(size.width * 0.2f, 0f), Size(size.width * 0.6f, size.height * 0.24f), CornerRadius(3.dp.toPx()))
        val origin = Offset(size.width / 2f, size.height * 0.24f)
        val length = size.height * 0.72f
        // Abweichung von senkrecht nach unten; negativ = nach links.
        val angles = listOf(-60f, -40f, -20f, 0f, 20f, 40f, 60f)
        if (position in 1..7) {
            drawJet(origin, 90f - angles[position - 1], length, IconOn, 3.5f)
        } else {
            listOf(-50f, -25f, 0f, 25f, 50f).forEach { drawJet(origin, 90f - it, length, IconOff, 2.5f) }
            drawAutoBadge()
        }
    }
}

/** Ein Luftstrahl als Linie; [angleDeg] unter der Waagerechten nach rechts. */
private fun DrawScope.drawJet(origin: Offset, angleDeg: Float, length: Float, color: Color, widthDp: Float) {
    val rad = Math.toRadians(angleDeg.toDouble())
    val dx = (cos(rad) * length).toFloat()
    val dy = (sin(rad) * length).toFloat()
    drawLine(color, origin, Offset(origin.x + dx, origin.y + dy), strokeWidth = widthDp.dp.toPx(), cap = StrokeCap.Round)
}

/** Kleines „A“ unten rechts für Automatik. */
private fun DrawScope.drawAutoBadge() {
    val r = size.height * 0.26f
    val c = Offset(size.width - r, size.height - r)
    drawCircle(IconOn, r, c)
    val s = r * 0.55f
    val stroke = 1.6.dp.toPx()
    drawLine(Color.White, Offset(c.x - s * 0.7f, c.y + s * 0.8f), Offset(c.x, c.y - s * 0.9f), stroke, StrokeCap.Round)
    drawLine(Color.White, Offset(c.x + s * 0.7f, c.y + s * 0.8f), Offset(c.x, c.y - s * 0.9f), stroke, StrokeCap.Round)
    drawLine(Color.White, Offset(c.x - s * 0.35f, c.y + s * 0.15f), Offset(c.x + s * 0.35f, c.y + s * 0.15f), stroke, StrokeCap.Round)
}

/**
 * ‹ Bildchen + Bezeichnung ›. Tippen auf die Pfeile wählt die Nachbarstufe (ringsum); gesendet wird
 * erst, wenn 1 s lang nicht mehr getippt wurde – so wird aus mehreren Tipps ein Befehl.
 */
@Composable
internal fun StepperControl(
    title: String,
    labels: List<String>,
    selected: Int?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    icon: @Composable (Int) -> Unit,
    onSelect: (Int) -> Unit,
) {
    var draft by remember { mutableStateOf<Int?>(null) }
    var seq by remember { mutableIntStateOf(0) }
    val currentOnSelect by rememberUpdatedState(onSelect)
    val shown = draft ?: selected
    LaunchedEffect(seq) {
        if (seq == 0) return@LaunchedEffect
        delay(1_000)
        draft?.let { if (it != selected) currentOnSelect(it) }
        delay(2_500)
        draft = null
    }
    fun step(delta: Int) {
        val start = shown ?: 0
        draft = (start + delta + labels.size) % labels.size
        seq++
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, color = StepMuted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp)
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Arrow("‹", enabled) { step(-1) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Box(Modifier.height(30.dp), contentAlignment = Alignment.Center) { if (shown != null) icon(shown) }
                Text(shown?.let { labels.getOrNull(it) } ?: "—", color = StepText, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            Arrow("›", enabled) { step(1) }
        }
    }
}

@Composable
private fun Arrow(symbol: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(width = 38.dp, height = 48.dp).clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(symbol, color = if (enabled) IconOn else IconOff, fontSize = 26.sp, fontWeight = FontWeight.Medium)
    }
}
