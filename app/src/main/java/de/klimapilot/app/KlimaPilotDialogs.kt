package de.klimapilot.app

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties

private val DialogBlue = Color(0xFF1769AA)
private val DialogBlueDark = Color(0xFF12558C)
private val DialogTitle = Color(0xFF172B45)
private val DialogText = Color(0xFF52657B)

/**
 * Uniform frame for every dialog in the app: white card with a fine blue border, a blue accent
 * strip at the top and rounded, tinted buttons. Same slots as Material's AlertDialog, so the
 * dialogs' own logic stays unchanged.
 */
@Composable
internal fun KlimaPilotAlertDialog(
    onDismissRequest: () -> Unit,
    containerColor: Color = Color.White,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    confirmButton: (@Composable () -> Unit)? = null,
    dismissButton: (@Composable () -> Unit)? = null
) {
    val shape = RoundedCornerShape(28.dp)
    val bars = rememberActivityBars()
    ScaledDialog(onDismissRequest = onDismissRequest, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val clearance = rememberBarClearance(bars)
        val density = androidx.compose.ui.platform.LocalDensity.current
        Surface(
            // Clear of status and navigation bar, also with long texts. systemBarsPadding is not enough:
            // the dialog window gets no usable insets on some devices (Android 15, 3-button navigation;
            // user 03.12.: "Schließen" lay behind the navigation bar), so the overlap is measured.
            modifier = Modifier.fillMaxWidth()
                .padding(top = with(density) { clearance.first.toDp() }, bottom = with(density) { clearance.second.toDp() })
                .padding(horizontal = 16.dp, vertical = 12.dp),
            shape = shape,
            color = containerColor,
            border = BorderStroke(1.5.dp, DialogBlue.copy(alpha = 0.35f)),
            shadowElevation = 16.dp
        ) {
            Column {
                // Accent strip: the blue of the app, as on the main cards.
                Box(Modifier.fillMaxWidth().height(6.dp).background(Brush.horizontalGradient(listOf(DialogBlue, DialogBlueDark, DialogBlue.copy(alpha = 0.6f)))))
                Column(
                    modifier = Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    title?.let {
                        ProvideTextStyle(MaterialTheme.typography.titleLarge.copy(color = DialogTitle, fontWeight = FontWeight.SemiBold, fontSize = 21.sp)) {
                            CompositionLocalProvider(LocalContentColor provides DialogTitle) { it() }
                        }
                    }
                    text?.let {
                        // Long texts scroll inside the dialog; title and buttons stay visible.
                        Box(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                            ProvideTextStyle(MaterialTheme.typography.bodyLarge.copy(color = DialogText, fontSize = 15.sp, lineHeight = 22.sp)) {
                                CompositionLocalProvider(LocalContentColor provides DialogText) { it() }
                            }
                        }
                    }
                    if (confirmButton != null || dismissButton != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            dismissButton?.let {
                                Box(
                                    Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                                        .background(Color(0xFFF0F4F8), RoundedCornerShape(50)),
                                    contentAlignment = Alignment.Center
                                ) { it() }
                            }
                            confirmButton?.let {
                                Box(
                                    Modifier.weight(1f).defaultMinSize(minHeight = 46.dp)
                                        .background(DialogBlue.copy(alpha = 0.12f), RoundedCornerShape(50)),
                                    contentAlignment = Alignment.Center
                                ) { it() }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Status bar top and navigation bar bottom of the activity window, in px (read outside the dialog). */
private class ActivityBars(val view: android.view.View, val statusTop: Int, val navBottom: Int)

@Composable
private fun rememberActivityBars(): ActivityBars {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val view = androidx.compose.ui.platform.LocalView.current
    // The activity's own decor view, also when this dialog is opened from inside a full-screen dialog.
    var ctx = view.context
    while (ctx is android.content.ContextWrapper && ctx !is android.app.Activity) ctx = ctx.baseContext
    val root = (ctx as? android.app.Activity)?.window?.decorView ?: view.rootView
    val insets = androidx.core.view.ViewCompat.getRootWindowInsets(root)
        ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
    val statusTop = maxOf(insets?.top ?: 0, WindowInsets.statusBars.getTop(density))
    val navBottom = maxOf(insets?.bottom ?: 0, WindowInsets.navigationBars.getBottom(density))
    return ActivityBars(root, statusTop, navBottom)
}

/**
 * How far the dialog window reaches into the status bar (first) and navigation bar (second), in px,
 * measured from the window's bounds on the screen. Only grows while the dialog is open, so padding that
 * makes a centred window taller cannot make it bounce (same lesson as FullScreenDialog, 0.5.84).
 */
@Composable
private fun rememberBarClearance(bars: ActivityBars): Pair<Int, Int> {
    val view = androidx.compose.ui.platform.LocalView.current
    val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
    var clearance by remember { mutableStateOf(0 to 0) }
    androidx.compose.runtime.DisposableEffect(window) {
        if (window == null) return@DisposableEffect onDispose { }
        val decor = window.decorView
        val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            if (decor.height == 0 || bars.view.height == 0) return@OnGlobalLayoutListener
            val screen = IntArray(2).also { bars.view.getLocationOnScreen(it) }
            val own = IntArray(2).also { decor.getLocationOnScreen(it) }
            val t = (screen[1] + bars.statusTop - own[1]).coerceAtLeast(0)
            val b = (own[1] + decor.height - (screen[1] + bars.view.height - bars.navBottom)).coerceAtLeast(0)
            val next = maxOf(clearance.first, t) to maxOf(clearance.second, b)
            if (next != clearance) clearance = next
        }
        decor.viewTreeObserver.addOnGlobalLayoutListener(listener)
        onDispose { decor.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
    }
    return clearance
}

/**
 * A dialog window gets its own density from the system, which drops the font size chosen in the
 * app. This wrapper hands the app's density (including that font size) on to the dialog content.
 */
@Composable
internal fun ScaledDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit
) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density) { content() }
    }
}

/**
 * Full-screen page in a dialog window (energy, schedule and profile editor), looking like the main
 * screen: page colour behind both system bars, dark icons, content kept clear of the bars.
 * The dialog window does not get usable insets on every device (seen on Android 15: content ran under
 * the navigation buttons although navigationBarsPadding was set), so the clearance is measured: the
 * activity's bar sizes against where the dialog content actually sits on the screen.
 */
@Composable
internal fun FullScreenDialog(onDismissRequest: () -> Unit, color: androidx.compose.ui.graphics.Color, content: @Composable () -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val activityView = androidx.compose.ui.platform.LocalView.current
    val statusTop = WindowInsets.statusBars.getTop(density)
    val navBottom = WindowInsets.navigationBars.getBottom(density)
    ScaledDialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val view = androidx.compose.ui.platform.LocalView.current
        val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        var clearance by remember { mutableStateOf(0 to 0) }
        // Window setup once per dialog, not on every recomposition: re-applying it made the window
        // re-layout, the measured clearance changed and the page jumped up and down (0.5.84).
        androidx.compose.runtime.DisposableEffect(window) {
            if (window == null) return@DisposableEffect onDispose { }
            window.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(color.toArgb()))
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
            @Suppress("DEPRECATION") run {
                window.statusBarColor = android.graphics.Color.TRANSPARENT
                window.navigationBarColor = android.graphics.Color.TRANSPARENT
            }
            if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            androidx.core.view.WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = true
                isAppearanceLightNavigationBars = true
            }
            // Clearance from the window's own bounds, which the padding inside cannot move, so there
            // is no feedback loop. As a further guard it is frozen after a few changes.
            val decor = window.decorView
            var changes = 0
            val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener {
                if (decor.height == 0 || changes >= 6) return@OnGlobalLayoutListener
                val screen = IntArray(2).also { activityView.rootView.getLocationOnScreen(it) }
                val own = IntArray(2).also { decor.getLocationOnScreen(it) }
                val t = (screen[1] + statusTop - own[1]).coerceAtLeast(0)
                val b = (own[1] + decor.height - (screen[1] + activityView.rootView.height - navBottom)).coerceAtLeast(0)
                if (clearance != t to b) { clearance = t to b; changes++ }
            }
            decor.viewTreeObserver.addOnGlobalLayoutListener(listener)
            onDispose { decor.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
        }
        Box(
            Modifier.fillMaxSize().background(color)
                .padding(top = with(density) { clearance.first.toDp() }, bottom = with(density) { clearance.second.toDp() })
        ) { content() }
    }
}
