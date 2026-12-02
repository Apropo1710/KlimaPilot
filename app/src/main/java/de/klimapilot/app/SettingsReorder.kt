package de.klimapilot.app

import android.content.Context
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

/**
 * Reihenfolge der Kacheln in den Einstellungen (seit 0.5.101), je Smartphone gespeichert.
 * Unbekannte Einträge fallen weg, neue Kacheln kommen an ihrer Standardstelle dazu.
 */
internal object SettingsTileOrder {
    private const val PREFS = "klimapilot_settings_order"
    private const val KEY = "order"
    val DEFAULT = listOf("account", "rooms", "profiles", "font", "schedules", "filter", "notifications", "system", "update")

    fun load(context: Context): List<String> {
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        return merge(saved?.split(',').orEmpty())
    }

    fun save(context: Context, order: List<String>) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, merge(order).joinToString(",")).apply()
    }

    /** Gespeicherte Reihenfolge bereinigen; fehlende Kacheln hinter ihrem Vorgänger aus [DEFAULT] einfügen. */
    fun merge(saved: List<String>): List<String> {
        val result = saved.filter { it in DEFAULT }.distinct().toMutableList()
        DEFAULT.forEachIndexed { index, tile ->
            if (tile in result) return@forEachIndexed
            val before = DEFAULT.take(index).lastOrNull { it in result }
            result.add(if (before == null) 0 else result.indexOf(before) + 1, tile)
        }
        return result
    }
}

internal class SettingsReorderState {
    var dragging by mutableStateOf<String?>(null)
    var offset by mutableFloatStateOf(0f)
    val heights = mutableStateMapOf<String, Int>()
}

/**
 * Eine Kachel, die sich nach langem Drücken ziehen lässt. Beim Ziehen über die halbe Höhe der
 * Nachbarkachel tauschen beide die Plätze; die gezogene Kachel bleibt dabei unter dem Finger.
 */
@Composable
internal fun ReorderableTile(
    tile: String,
    state: SettingsReorderState,
    visible: List<String>,
    onMove: (from: String, to: String) -> Unit,
    onDone: () -> Unit,
    onPlaced: (Int) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val gapPx = with(LocalDensity.current) { 12.dp.toPx() }
    val currentVisible by rememberUpdatedState(visible)
    val currentMove by rememberUpdatedState(onMove)
    val currentDone by rememberUpdatedState(onDone)
    val isDragging = state.dragging == tile
    Box(
        Modifier.fillMaxWidth()
            .onGloballyPositioned {
                state.heights[tile] = it.size.height
                onPlaced(it.positionInParent().y.toInt())
            }
            .zIndex(if (isDragging) 1f else 0f)
            .graphicsLayer {
                if (isDragging) {
                    translationY = state.offset
                    scaleX = 1.02f
                    scaleY = 1.02f
                    shadowElevation = 12.dp.toPx()
                    shape = RoundedCornerShape(18.dp)
                }
            }
            .pointerInput(tile) {
                fun finish() {
                    if (state.dragging == tile) {
                        state.dragging = null
                        state.offset = 0f
                        currentDone()
                    }
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        state.dragging = tile
                        state.offset = 0f
                    },
                    onDragEnd = { finish() },
                    onDragCancel = { finish() },
                    onDrag = { change, amount ->
                        change.consume()
                        state.offset += amount.y
                        val list = currentVisible
                        val i = list.indexOf(tile)
                        if (i < 0) return@detectDragGesturesAfterLongPress
                        if (state.offset > 0 && i < list.lastIndex) {
                            val step = (state.heights[list[i + 1]] ?: 0) + gapPx
                            if (state.offset > step / 2f) { currentMove(tile, list[i + 1]); state.offset -= step }
                        } else if (state.offset < 0 && i > 0) {
                            val step = (state.heights[list[i - 1]] ?: 0) + gapPx
                            if (-state.offset > step / 2f) { currentMove(tile, list[i - 1]); state.offset += step }
                        }
                    },
                )
            }
    ) { content() }
}
