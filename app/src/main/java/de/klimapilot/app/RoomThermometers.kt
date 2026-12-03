package de.klimapilot.app

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Admin-Einstellungen zu den Raumthermometern (seit 0.5.109). */
internal object RoomThermometerSettings {
    private const val PREFS = "klimapilot_settings"
    private const val COMPARE = "room_compare"

    /** Gelernten Wert neben dem Shelly-Wert zeigen – nur Admin, Standard aus. */
    fun compare(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(COMPARE, false)
    fun setCompare(context: Context, value: Boolean) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(COMPARE, value).apply()

    /** Auswahl im Menü: "" = automatisch (Raumname), "-" = keines, sonst Datenpunkt. */
    fun label(value: String, options: List<RoomSensorOption>): String = when (value) {
        "" -> "Automatisch (nach Raumname)"
        "-" -> "Keines"
        else -> options.firstOrNull { it.id == value }?.name ?: value.substringAfter("shelly.").substringBefore(".Temperature0")
    }
}

/** Einstellungskachel „Raumthermometer“: Zuordnung je Anlage und Vergleichsanzeige. Zugeklappt. */
@Composable
internal fun RoomThermometerSettingsCard(units: List<EnergyUnitData>, expanded: Boolean, onExpandedChange: (Boolean) -> Unit) {
    val context = LocalContext.current
    val address = context.getSharedPreferences("klimapilot_settings", Context.MODE_PRIVATE).getString("iobroker_server", null).orEmpty()
    var options by remember { mutableStateOf<List<RoomSensorOption>>(emptyList()) }
    var mapping by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var loaded by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var compare by remember { mutableStateOf(RoomThermometerSettings.compare(context)) }
    var showInfo by remember { mutableStateOf(false) }
    LaunchedEffect(expanded) {
        if (!expanded || loaded) return@LaunchedEffect
        status = "Lade Raumthermometer aus ioBroker …"
        RoomTempIoBroker().loadSensors(address) { result, error ->
            if (result != null) { options = result.first; mapping = result.second; loaded = true; status = null }
            else status = "✗ " + (error ?: "ioBroker nicht erreichbar.")
        }
    }
    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFE3EEF7))) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth().clickable { onExpandedChange(!expanded) }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Raumthermometer", color = SText, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text("Shelly je Klimaanlage" + if (compare) " · Vergleich an" else "", color = SMuted, fontSize = 11.sp)
                }
                if (expanded) Box(Modifier.padding(end = 8.dp).size(26.dp).clip(CircleShape).clickable { showInfo = true }, contentAlignment = Alignment.Center) {
                    Text("ⓘ", color = SMuted, fontSize = 15.sp)
                }
                Text(if (expanded) "⌃" else "⌄", color = SMuted, fontSize = 20.sp)
            }
            if (expanded) {
                units.forEach { unit ->
                    val room = unit.room.ifBlank { unit.name }.ifBlank { unit.airconId }
                    var open by remember { mutableStateOf(false) }
                    val current = mapping[unit.airconId].orEmpty()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(room, color = SText, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Box {
                            TextButton(onClick = { open = true }, enabled = loaded) {
                                Text(RoomThermometerSettings.label(current, options) + " ▾", fontSize = 13.sp)
                            }
                            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                                val choices = listOf("" to "Automatisch (nach Raumname)", "-" to "Keines") +
                                    options.map { it.id to (it.name + (it.temp?.let { t -> " · " + RoomTempModel.fmt(t) + " °C" } ?: "")) }
                                choices.forEach { (value, text) ->
                                    DropdownMenuItem(text = { Text(text) }, onClick = {
                                        open = false
                                        val next = mapping + (unit.airconId to value)
                                        status = "Speichere …"
                                        RoomTempIoBroker().saveSensors(address, next) { ok, error ->
                                            if (ok == true) { mapping = next; status = "✓ Gespeichert – gilt ab der nächsten Abfrage (bis 5 min)." }
                                            else status = "✗ " + (error ?: "Speichern fehlgeschlagen.")
                                        }
                                    })
                                }
                            }
                        }
                    }
                }
                if (loaded && options.isEmpty()) Text("In ioBroker wurde kein Shelly mit Temperatur gefunden (shelly.*.Temperature0.Celsius).", color = SMuted, fontSize = 12.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Gelernten Wert zum Vergleich zeigen", color = SText, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Switch(compare, { value -> RoomThermometerSettings.setCompare(context, value); compare = value }, colors = blueSwitchColors())
                }
                status?.let { Text(it, color = SMuted, fontSize = 12.sp) }
            }
        }
    }
    if (showInfo) KlimaPilotAlertDialog(
        onDismissRequest = { showInfo = false },
        title = { Text("Raumthermometer") },
        text = {
            Text(
                "Ist einer Klimaanlage ein Shelly zugeordnet, zeigt „Innen“ dessen Wert, solange er sich in den letzten gut 2 Stunden gemeldet hat. " +
                    "Das ioBroker-Skript lernt bei jeder 5-Minuten-Abfrage aus ihm, ohne die Anlage zusätzlich abzufragen. " +
                    "„Automatisch“ nimmt den Shelly, dessen Name den Raumnamen enthält.\n\n" +
                    "„Gelernten Wert zum Vergleich zeigen“ (nur hier sichtbar, nur für Administratoren) zeigt unter „Innen“ zusätzlich, was ohne Shelly angezeigt würde, und die Differenz – so sieht man, wie gut das Lernen trifft."
            )
        },
        confirmButton = { TextButton(onClick = { showInfo = false }) { Text("OK") } }
    )
}
