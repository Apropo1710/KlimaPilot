package de.klimapilot.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.klimapilot.app.wfrac.AirconState
import de.klimapilot.app.wfrac.UnitUnreachableException
import de.klimapilot.app.wfrac.WfRacException
import java.io.IOException
import java.security.cert.CertificateException
import kotlinx.coroutines.delay

/**
 * Repeats a command whose connection broke (since 0.5.135). A command always carries target
 * values on top of a freshly read state, so sending it again never does anything twice.
 */
internal object CommandRetry {
    const val ATTEMPTS = 3
    private const val PAUSE_MS = 1_500L
    /** No further attempt after this time: a module that answers very slowly would block the controls for minutes. */
    private const val LAST_START_MS = 25_000L

    /** Only connection trouble. A lock, a refusal or a failed security check does not get better by repeating. */
    fun worthRetrying(error: Throwable): Boolean = when (error) {
        is WfRacException -> error.code == WfRacException.BAD_RESPONSE
        is IOException -> generateSequence<Throwable>(error) { it.cause }.none { it is CertificateException }
        else -> false
    }

    /** [onRetry] gets the number of the attempt about to start and what ended the one before. */
    suspend fun <T> run(
        onRetry: (Int, Exception) -> Unit = { _, _ -> },
        pauseMs: Long = PAUSE_MS,
        now: () -> Long = System::currentTimeMillis,
        block: suspend () -> T,
    ): T {
        val started = now()
        var attempt = 1
        while (true) {
            try {
                return block()
            } catch (error: Exception) {
                if (attempt >= ATTEMPTS || !worthRetrying(error) || now() - started > LAST_START_MS) throw error
                attempt++
                onRetry(attempt, error)
                delay(pauseMs)
            }
        }
    }
}

/** A command that finally failed; kept per unit until it is repeated, closed or no longer needed. */
internal class CommandFailure(
    val title: String,
    val reason: String,
    val source: String,
    val change: (AirconState) -> AirconState,
    val onComplete: ((Boolean, String?) -> Unit)?,
    val at: Long = System.currentTimeMillis(),
) {
    /** The unit has the wanted values after all (command went through, other phone, remote), or the hint is old. */
    fun settledBy(state: AirconState, now: Long = System.currentTimeMillis()): Boolean =
        now - at > KEEP_MS || runCatching { EventJournal.diff(state, change(state)).isEmpty() }.getOrDefault(false)

    companion object {
        private const val KEEP_MS = 10 * 60_000L

        /** Null if the command does not switch the unit on or off. */
        fun powerTarget(before: AirconState?, change: (AirconState) -> AirconState): Boolean? =
            before?.let { state -> runCatching { change(state).power }.getOrNull()?.takeIf { it != state.power } }

        fun title(powerTarget: Boolean?) = when (powerTarget) {
            true -> "Einschalten hat nicht geklappt"
            false -> "Ausschalten hat nicht geklappt"
            null -> "Änderung nicht übernommen"
        }

        fun reason(error: Throwable): String = when {
            error is WfRacException && error.code == WfRacException.UNIT_BUSY ->
                "Wird gerade von einem anderen Gerät gesteuert" + error.retryAfterS?.let { " (noch $it s)" }.orEmpty()
            error is WfRacException && error.code == WfRacException.UNIT_REFUSED -> "Die Anlage hat den Befehl abgelehnt"
            error is UnitUnreachableException -> "Klimaanlage nicht erreichbar"
            CommandRetry.worthRetrying(error) -> "Verbindung unterbrochen"
            else -> error.message ?: "Unbekannter Fehler"
        }
    }
}

/**
 * Small pill at the bottom edge of the main page: a running command, or the failed one with
 * "Erneut". It floats, so nothing moves and it shows wherever the page is scrolled to.
 */
@Composable
internal fun CommandHint(
    busy: Boolean,
    attempt: Int,
    failure: CommandFailure?,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!busy && failure == null) return
    Surface(
        modifier = modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(20.dp),
        color = androidx.compose.ui.graphics.Color.White,
        shadowElevation = 4.dp,
    ) {
        if (busy) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                CircularProgressIndicator(Modifier.size(14.dp), color = SBlue, strokeWidth = 2.dp)
                Text(
                    if (attempt > 1) "Wird übertragen … Versuch $attempt von ${CommandRetry.ATTEMPTS}" else "Wird übertragen …",
                    color = SMuted, fontSize = 12.sp
                )
            }
        } else if (failure != null) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f, fill = false).padding(vertical = 8.dp)) {
                    Text(failure.title, color = SText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(failure.reason, color = SMuted, fontSize = 11.sp)
                }
                Box(
                    Modifier.padding(start = 6.dp).clip(RoundedCornerShape(14.dp)).clickable(onClick = onRetry)
                        .padding(horizontal = 10.dp, vertical = 12.dp)
                ) { Text("Erneut", color = SBlue, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                Box(
                    Modifier.size(40.dp).clip(CircleShape).clickable(onClick = onDismiss)
                        .semantics { contentDescription = "Hinweis schließen" },
                    contentAlignment = Alignment.Center
                ) { Text("✕", color = SMuted, fontSize = 13.sp) }
            }
        }
    }
}
