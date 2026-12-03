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
 * Reihenfolge verschiebbarer Kacheln einer Gruppe, je Smartphone gespeichert (seit 0.5.101,
 * Unterkacheln seit 0.5.102). Unbekannte Einträge fallen weg, neue Kacheln kommen an ihrer Standardstelle dazu.
 */
internal class TileOrder(private val key: String, val default: List<String>) {
    fun load(context: Context): List<String> {
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(key, null)
        return merge(saved?.split(',').orEmpty())
    }

    fun save(context: Context, order: List<String>) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(key, merge(order).joinToString(",")).apply()
    }

    /** Gespeicherte Reihenfolge bereinigen; fehlende Kacheln hinter ihrem Vorgänger aus [default] einfügen. */
    fun merge(saved: List<String>): List<String> {
        val result = saved.filter { it in default }.distinct().toMutableList()
        default.forEachIndexed { index, tile ->
            if (tile in result) return@forEachIndexed
            val before = default.take(index).lastOrNull { it in result }
            result.add(if (before == null) 0 else result.indexOf(before) + 1, tile)
        }
        return result
    }

    private companion object { const val PREFS = "klimapilot_settings_order" }
}

/** Hauptkacheln der Einstellungen. */
internal val SettingsTileOrder = TileOrder("order", listOf("account", "rooms", "profiles", "font", "schedules", "filter", "notifications", "thermometers", "system", "update", "changelog"))

/** Kacheln in „Systemeinstellungen“. */
internal val SystemTileOrder = TileOrder("system", listOf("iobroker", "script", "diagnostics", "pairing"))

/** Kacheln in „Diagnose“. */
internal val DiagnosticsTileOrder = TileOrder("diagnostics", listOf("firmware", "connections", "journal"))

/**
 * Eine verschiebbare Gruppe: Reihenfolge laden, beim Loslassen speichern. [content] zeichnet jede Kachel
 * über [ReorderableTile].
 */
@Composable
internal fun rememberTileGroup(order: TileOrder): Pair<androidx.compose.runtime.snapshots.SnapshotStateList<String>, SettingsReorderState> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val list = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateListOf<String>().apply { addAll(order.load(context)) } }
    val state = androidx.compose.runtime.remember { SettingsReorderState() }
    return list to state
}

/** Tauscht zwei Kacheln in [order]. */
internal fun swapTiles(order: MutableList<String>, from: String, to: String) {
    val a = order.indexOf(from); val b = order.indexOf(to)
    if (a >= 0 && b >= 0) { order[a] = to; order[b] = from }
}

/**
 * Kacheln liegen ineinander (Systemeinstellungen → Diagnose → Firmware). Ein langes Drücken erreicht
 * alle darüberliegenden Kacheln gleichzeitig; die innerste meldet sich zuerst und hält die Sperre,
 * die äußeren ignorieren diesen Zug.
 */
private object TileDragLock { var owner: Owner? = null }

private class Owner(val depth: Int, val release: () -> Unit)

/** Wie tief eine Kachel in anderen verschiebbaren Kacheln steckt; die innerste gewinnt. */
private val LocalTileDepth = androidx.compose.runtime.compositionLocalOf { 0 }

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
    gap: androidx.compose.ui.unit.Dp = 12.dp,
    content: @Composable () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val gapPx = with(LocalDensity.current) { gap.toPx() }
    val currentVisible by rememberUpdatedState(visible)
    val currentMove by rememberUpdatedState(onMove)
    val currentDone by rememberUpdatedState(onDone)
    val isDragging = state.dragging == tile
    val depth = LocalTileDepth.current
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
                lateinit var me: Owner
                me = Owner(depth) {
                    // Eine innere Kachel hat übernommen: diesen Zug ohne Speichern beenden.
                    if (state.dragging == tile) { state.dragging = null; state.offset = 0f }
                }
                fun finish() {
                    if (TileDragLock.owner === me) TileDragLock.owner = null
                    if (state.dragging == tile) {
                        state.dragging = null
                        state.offset = 0f
                        currentDone()
                    }
                }
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        val current = TileDragLock.owner
                        if (current == null || current.depth < me.depth) {
                            current?.release?.invoke()
                            TileDragLock.owner = me
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            state.dragging = tile
                            state.offset = 0f
                        }
                    },
                    onDragEnd = { finish() },
                    onDragCancel = { finish() },
                    onDrag = { change, amount ->
                        if (TileDragLock.owner !== me) return@detectDragGesturesAfterLongPress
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
    ) { androidx.compose.runtime.CompositionLocalProvider(LocalTileDepth provides depth + 1) { content() } }
}
