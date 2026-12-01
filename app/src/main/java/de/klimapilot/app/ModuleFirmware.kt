package de.klimapilot.app

import android.content.Context
import de.klimapilot.app.wfrac.RequestTrace
import de.klimapilot.app.wfrac.Scheme
import org.json.JSONObject

/**
 * Firmware der WLAN-Module (seit 0.5.99). Die Module nennen sie bei jeder Statusabfrage mit
 * (`firmType`, `wireless.firmVer`, `mcu.firmVer`); gespeichert wird, was die normale Abfrage liefert –
 * es gibt dafür keine zusätzliche Anfrage. Ändert sich die Firmware (Update in der Original-App),
 * vermerkt das Diagnoseprotokoll den alten und neuen Stand.
 */
internal object ModuleFirmware {
    private const val PREFS = "klimapilot_module_firmware"

    data class Info(
        val name: String,
        val firmType: String?,
        val wireless: String?,
        val mcu: String?,
        val scheme: String,
        val seenAt: Long,
    ) {
        fun versionText() = listOfNotNull(firmType, wireless?.let { "WLAN $it" }, mcu?.let { "Gerät $it" }).joinToString(" · ")
    }

    fun record(context: Context, airconId: String, name: String, module: RequestTrace.Module?, scheme: Scheme) {
        if (module == null) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = prefs.getString(airconId, null)?.let { runCatching { parse(JSONObject(it)) }.getOrNull() }
        val now = Info(name, module.firmType, module.wireless, module.mcu, scheme.name, System.currentTimeMillis())
        val changed = old != null && (old.firmType != now.firmType || old.wireless != now.wireless || old.mcu != now.mcu || old.scheme != now.scheme)
        if (changed) {
            AppDiagnostics.log(name, "Firmware geändert", "vorher ${old!!.versionText()} (${old.scheme}), jetzt ${now.versionText()} (${now.scheme})", force = true)
        }
        // Nur bei Änderung oder alle 6 h schreiben, damit nicht jede Abfrage speichert.
        if (old == null || changed || old.name != name || now.seenAt - old.seenAt > 6 * 3_600_000L) {
            prefs.edit().putString(airconId, JSONObject().put("name", now.name).put("firmType", now.firmType ?: JSONObject.NULL)
                .put("wireless", now.wireless ?: JSONObject.NULL).put("mcu", now.mcu ?: JSONObject.NULL)
                .put("scheme", now.scheme).put("seenAt", now.seenAt).toString()).apply()
        }
    }

    fun all(context: Context): List<Info> =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all.values
            .mapNotNull { raw -> (raw as? String)?.let { runCatching { parse(JSONObject(it)) }.getOrNull() } }
            .sortedBy { it.name.lowercase() }

    private fun parse(o: JSONObject) = Info(
        name = o.optString("name"),
        firmType = o.optString("firmType").takeIf { !o.isNull("firmType") && it.isNotBlank() },
        wireless = o.optString("wireless").takeIf { !o.isNull("wireless") && it.isNotBlank() },
        mcu = o.optString("mcu").takeIf { !o.isNull("mcu") && it.isNotBlank() },
        scheme = o.optString("scheme", "HTTP"),
        seenAt = o.optLong("seenAt"),
    )
}
