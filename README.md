# KlimaPilot

Android-App zur Steuerung und Überwachung von Mitsubishi-Heavy-Klimaanlagen direkt über deren WF-RAC-WLAN-Modul, mit ioBroker als zusätzlichem Synchronisationsweg.

## Projekt

- Produktive Android-App mit Kotlin und Jetpack Compose
- Kommunikation mit ioBroker über WebSocket
- Direkte lokale Verbindung zum WF-RAC-Modul
- Synchronisation von Konten, Klimaprofilen, Räumen und Geräten zwischen gekoppelten Smartphones im lokalen WLAN (zusätzlich zum ioBroker-Weg)

Die produktive Quelle ist der Git-Branch `main`. Änderungen werden auf `test` durch die CI vorgeprüft und dann über `main` als Produktionsversion ausgeliefert.

## Technische Basis

- Kotlin, Jetpack Compose, Java 17
- minSdk 26, compileSdk/targetSdk 35
- Application-ID der Produktiv-App: `de.klimapilot.app`
- Application-ID der Debug-App: `de.klimapilot.app.debug`
- ioBroker-WebSocket über `ws.0`, Port 8084
- Die App gilt erst nach erfolgreicher Alive-Prüfung von `system.adapter.admin.0.alive` als verbunden

Zwei Klimaanlagen (SRK15ZS-WF) sind seit 19.11.2026 in Betrieb und werden mit KlimaPilot gesteuert. Welche Funktionen am realen Gerät bestätigt sind, steht in `PROJECT_STATUS.md`.

## Verbindliche Projektregeln

- `main` ist die alleinige Quelle der produktiven App.
- Änderungen zuerst auf `test` pushen und den CI-Lauf abwarten; nur bei grünem Ergebnis nach `main`. Ausgeliefert wird nur die Produktionsversion über den Updater.
- Updater und Installationsablauf dürfen nicht verändert werden (`ACTION_VIEW` + FileProvider + ClipData, mit `REQUEST_INSTALL_PACKAGES` in der Produktions-App; Details in `PROJECT_STATUS.md`, Abschnitt 2h).
- Vor Änderungen GitHub-Stand und betroffene Dateien prüfen; danach die maßgeblichen Status- und Fachunterlagen synchron halten.
- Nicht hardwarebestätigte Funktionen nicht als am realen Gerät getestet darstellen.
- Änderungen an ioBroker-Datenpunkten oder deren JSON-Aufbau immer im README-Abschnitt „ioBroker-Schnittstelle“ nachtragen und in `PROJECT_STATUS.md` als Schnittstellenänderung vermerken.

## Dokumentation

**Maßgeblicher aktueller Projektstatus:** [PROJECT_STATUS.md](PROJECT_STATUS.md)

Technische Fachkonzepte:
- [Direkte WF-RAC-Verbindung](DIRECT_WLAN_MIGRATION.md)
- [Lokale WLAN-Synchronisation](LOCAL_WIFI_SYNC_DESIGN.md)
- [Pairing- und Sicherheitsentscheidungen](PAIRING_PROTOCOL_DECISIONS.md)
- [Ausfallsichere Synchronisation](SYNC_RESILIENCE_PLAN.md)

Der aktuelle Branch-, PR-, Build- und Validierungsstand wird ausschließlich in `PROJECT_STATUS.md` gepflegt. Die Fachkonzepte beschreiben Architektur, Entscheidungen und technische Anforderungen und sollen keine konkurrierenden Statusübersichten führen.

## ioBroker-Skript: Energieaufzeichnung und Zeitpläne

Energieverlauf und Zeitpläne laufen über ein Skript im ioBroker-JavaScript-Adapter ([`scripts/iobroker/klimapilot.js`](scripts/iobroker/klimapilot.js)), damit sie auch funktionieren, wenn kein Smartphone zu Hause oder die App geschlossen ist. Das Skript wird mit der App ausgeliefert:

- **Einrichten:** Einstellungen → Kachel „ioBroker-Skript“ aufklappen → „Skript in ioBroker einrichten / prüfen“ (nur Administrator). KlimaPilot legt `script.js.common.KlimaPilot` (`javascript.0`) an und startet es. Ältere Kopien werden angehalten, das frühere Energieskript `KlimaPilot_Energie` wird ersetzt.
- **Aktualisieren:** Beim Start prüft KlimaPilot, ob das eingerichtete Skript der mitgelieferten Fassung entspricht, und aktualisiert es bei Bedarf.
- **Energie:** KlimaPilot trägt Anlagen und Strompreis unter `0_userdata.0.KlimaPilot.energy.config` ein; das Skript liest alle 5 Minuten und schreibt nach `0_userdata.0.KlimaPilot.energy.units.<Geräte-ID>`. Aufgezeichnet wird ab der ersten Ablesung.
- **Zeitpläne:** KlimaPilot schreibt sie nach `0_userdata.0.KlimaPilot.schedules.config`; das Skript prüft jede Minute, schaltet fällige Anlagen direkt am WLAN-Modul und schreibt das Ergebnis nach `0_userdata.0.KlimaPilot.schedules.status`. Schlägt ein Termin fehl (z. B. beim stündlichen Neustart des Moduls), wird er bis zu 10 Minuten lang jede Minute wiederholt. Der Schalter „Zeitpläne verwenden“ in den Einstellungen hält alle Zeitpläne an und blendet sie in der App aus – über ioBroker und zusätzlich über die Handy-zu-Handy-Synchronisierung auf beiden Handys.
- **Diagnose:** Einstellungen → „Diagnose“ (nur Administrator). Eingeschaltet (`0_userdata.0.KlimaPilot.diagnostics.config`) wertet das Skript bei jeder 5-min-Abfrage die lokale Erreichbarkeit der Anlagen aus (seit 0.5.78 keine eigene Minutenabfrage mehr, um die WLAN-Module zu schonen) und protokolliert jeden Ausfall ab der zweiten fehlgeschlagenen Abfrage mit Beginn, Dauer und Fehler in `0_userdata.0.KlimaPilot.diagnostics.log` (14 Tage). Die App ergänzt, was das Handy sieht; das Protokoll lässt sich in der App ansehen, kopieren und leeren.
- **Raumtemperatur lernen:** Der Fühler im Innengerät misst je nach Lage zu warm. Auf der Hauptseite „Innen“ antippen und den Wert eines Thermometers im Raum eintragen; das Skript speichert ihn mit dem Zustand der Anlage und lernt je Anlage die Abweichung (Details unter `roomTemp.*`). Bis genug gelernt ist, gilt die feste Korrektur des Geräts. Mit eingeschalteter Diagnose beobachtet das Skript jede Minute, sonst alle 5 Minuten. Seit 0.5.108: Steht im Raum ein Shelly H&T (Shelly-Adapter), zeigt die App dessen Wert, solange er sich in den letzten gut 2 Stunden gemeldet hat, und das Skript lernt bei jeder 5-min-Abfrage automatisch aus ihm (Paar Fühler/Shelly, keine Zusatzabfragen). `roomTemp.model` enthält dann je Anlage zusätzlich `sensor` (`id`, `temp`, `at`, `battery`, `threshold`; seit 0.5.120 auch `humidity` in % und `humidityAt` aus `Humidity0.Relative` des Shellys, sonst `null`), `handSamples` und `sensorSamples`. Die App zeigt die Luftfeuchtigkeit unter „Innen“, solange sie in den letzten gut 2 Stunden gemeldet wurde.
- **Benachrichtigungen:** Die App prüft etwa alle 2 Stunden im Hintergrund (nur im WLAN) die Datenpunkte unten und meldet fällige Filter, endgültig fehlgeschlagene Zeitpläne und Anlagen, die seit über einer Stunde nicht erreichbar sind. Standardmäßig aus; einschalten unter Einstellungen → „Benachrichtigungen“.
- Manuell geht es auch: neues JavaScript-Skript anlegen und den Dateiinhalt einfügen (am PC).

## ioBroker-Schnittstelle

Alle Datenpunkte unter `0_userdata.0.KlimaPilot`, die andere Programme (z. B. eine spätere Desktop-Oberfläche) lesen oder schreiben dürfen. Andere Programme sollen **nur über diese Datenpunkte** arbeiten und nie selbst mit den WF-RAC-Modulen sprechen: Die Module vertragen kaum mehrere gleichzeitige Verbindungen, deshalb ist das ioBroker-Skript die einzige Stelle neben der App, die die Anlagen anspricht.

> Pflege: Jede Änderung an Datenpunkten oder JSON-Aufbau wird hier nachgetragen und in `PROJECT_STATUS.md` als Schnittstellenänderung vermerkt.

### Allgemeine Regeln

- Alle Datenpunkte sind Zustände vom Typ `string` mit Rolle `json`. Der Wert ist ein **JSON-Text**, nicht ein Objekt.
- Schreiben mit `setState(id, { val: "<JSON-Text>", ack: false })`. Das Skript schreibt seine eigenen Ergebnisse mit `ack: true`.
- Immer den **vollständigen** JSON-Text schreiben. **Unbekannte Felder unverändert übernehmen**, damit neuere Versionen nichts verlieren.
- Zeitstempel: `updatedAt` und `at` in Zeitplänen sind Epoch-Millisekunden. Texte wie `at` im Status oder `lastPollAt` sind ISO-8601 in UTC.
- `airconId` ist die Kennung des WF-RAC-Moduls (MAC-Adresse ohne Trennzeichen, z. B. `1cd1d717d1e2`).
- Kodierungen der Werte:
  - `mode`: `AUTO`, `COOL`, `HEAT`, `FAN`, `DRY`
  - `fanSpeed`: 0 Auto, 1 Leise, 2 Niedrig, 3 Mittel, 4 Hoch
  - `verticalSwing`: 0 Auto, 1 Ganz oben, 2 Mitte oben, 3 Mitte unten, 4 Ganz unten
  - `horizontalSwing`: 0 Auto, 1 Links außen, 2 Links, 3 Mitte links, 4 Mitte, 5 Mitte rechts, 6 Rechts, 7 Rechts außen
  - `threeDAuto`: true/false
  - `targetTemp`: 16–30 °C in 0,5er-Schritten
  - Wochentage nach ISO: 1 = Montag … 7 = Sonntag

### Übersicht

| Datenpunkt | Geschrieben von | Andere Programme |
|---|---|---|
| `energy.config` | App | lesen; nur `priceEurPerKwh` ändern |
| `energy.units.<airconId>` | Skript | nur lesen |
| `schedules.config` | App | lesen und schreiben (Revisionsverfahren) |
| `schedules.status` | Skript | nur lesen |
| `filter.config` | App | lesen und schreiben |
| `diagnostics.config` | App | lesen und schreiben |
| `diagnostics.log` | Skript | lesen; leeren erlaubt |
| `events.log` | Skript | nur lesen |
| `roomTemp.input` | App | schreiben (Thermometerwert eintragen) |
| `roomTemp.samples` | Skript | nur lesen |
| `roomTemp.model` | Skript | nur lesen |
| `roomTemp.track` | Skript (intern) | nicht verwenden |
| `roomTemp.sensors` | Nutzer | schreiben (Raumthermometer je Anlage: `{ "<airconId>": "shelly.0.….Temperature0.Celsius" }`; leer = automatisch über den Raumnamen im Shelly-Gerätenamen, `"-"` = keines; seit 0.5.109 in der App unter Einstellungen → Raumthermometer) |
| `roomTemp.sensorSamples` | Skript (intern) | nur lesen (Shelly-Werte mit Anlagenzustand, bis 300 je Lage) |
| `schemes` | Skript (intern) | nicht verwenden (seit 0.5.117: zuletzt funktionierendes Verfahren HTTP/HTTPS je Anlage) |
| `roomTemp.accuracy` | Skript (intern) | nur lesen (seit 0.5.116: je Anlage Fehler des Gelernten gegen frische Shelly-Werte ≤ 10 min, 8 Tage; Zusammenfassung in `roomTemp.model.units.<id>.accuracy` mit `d1`, `d7`, `days` – je `n`, `mae`, `bias`) |
| `roomTemp.probe` | Nutzer | schreiben (beliebiger Wert startet die einmalige Betriebsdaten-Prüfung) |
| `roomTemp.probeResult` | Skript | nur lesen |
| `profileSync.*`, `accounts` | App (intern) | nicht verwenden |
| `script.owner` | Skript (intern) | nicht verwenden |
| `alexa.config` | App | nur lesen |
| `alexa.<airconId>.power` / `.setpoint` / `.mode` | App legt an, Skript meldet Zustand | schreiben (wie Alexa) |
| `alexa.scenes.*` | App legt an | schreiben (`true` löst aus) |

### `energy.config` – Anlagen und Strompreis

Die App schreibt alle gekoppelten Anlagen. Das Skript liest daraus, welche Anlagen es abfragt und steuert.

```json
{
  "priceEurPerKwh": 0.33,
  "units": [
    { "airconId": "1cd1d717d1e2", "host": "192.168.178.197", "name": "Klimaanlage Schlafzimmer", "room": "Schlafzimmer" },
    { "airconId": "1cd1d717ebe8", "host": "192.168.178.176", "name": "Klimaanlage Büro", "room": "Büro" }
  ]
}
```

- `units` wird von der App aus ihren gekoppelten Geräten neu geschrieben. Andere Programme ändern es nicht.
- `priceEurPerKwh` (Festpreis ohne Grundgebühr) darf geändert werden. Die App übernimmt den Preis aus ioBroker.

### `energy.units.<airconId>` – Verbrauch je Anlage (nur lesen)

```json
{
  "hourly": { "2026-11-21T10": 0.167, "2026-11-21T11": 0.167 },
  "daily": { "2026-11-20": 2.0, "2026-11-21": 1.5 },
  "totalKwh": 3.5,
  "lastRunKwh": 0.75,
  "runMinutes": 12840,
  "runDays": 52,
  "lastRunDay": "2026-11-21",
  "outdoorHourly": { "2026-11-21T10": 3.4, "2026-11-21T11": 3.9 },
  "outdoorDaily": { "2026-11-20": 1.8, "2026-11-21": 3.1 },
  "outdoorHourlyN": { "2026-11-21T11": 9 },
  "outdoorDailyN": { "2026-11-21": 130 },
  "indoorHourly": { "2026-11-21T10": 20.4, "2026-11-21T11": 20.9 },
  "indoorDaily": { "2026-11-21": 20.3 },
  "lastPollAt": "2026-11-21T10:45:00.000Z",
  "lastError": "2026-11-21T06:10:00.000Z connect ECONNREFUSED …",
  "pendingSlots": { "2026-11-21T11": 9 }
}
```

- Schlüssel in Ortszeit von ioBroker: `hourly` als `JJJJ-MM-TTTHH` (31 Tage aufbewahrt), `daily` als `JJJJ-MM-TT` (unbegrenzt), Werte in kWh.
- Der Zähler der Anlage meldet nur 0,25-kWh-Schritte. Jeder Schritt wird anteilig auf die Stunden verteilt, in denen die Anlage seit dem letzten Schritt lief. `daily` ist genau, einzelne Stunden sind angenähert.
- `runMinutes`: Betriebsminuten der Anlage, gezählt in 5-Minuten-Schritten, solange sie eingeschaltet ist.
- `runDays`: Betriebstage, also Kalendertage, an denen die Anlage mindestens einmal lief. Grundlage der Filter-Erinnerung. `lastRunDay` (`JJJJ-MM-TT`) ist ein interner Zwischenstand dazu.
- `outdoorHourly` (31 Tage) und `outdoorDaily` (unbegrenzt): mittlere Außentemperatur in °C, gemessen vom Außenfühler der Anlage. Die Werte gibt es auch, wenn die Anlage aus ist.
- `indoorHourly` (31 Tage) und `indoorDaily` (unbegrenzt), seit 0.5.80: mittlere Raumtemperatur in °C, wie die App sie anzeigt (Fühler minus gelernte Abweichung aus `roomTemp.model`). Ohne gelernte Abweichung wird nichts aufgezeichnet. Die App zeigt sie in der Energieansicht unter „Temperatur“ als Linien zusammen mit der Außentemperatur.
- `lastRunKwh`, `pendingSlots`, `outdoorHourlyN`, `outdoorDailyN`, `indoorHourlyN` und `indoorDailyN` sind interne Zwischenstände des Skripts. `lastError` fehlt, wenn die letzte Ablesung geklappt hat.

### `schedules.config` – Zeitpläne (lesen und schreiben)

```json
{
  "enabled": true,
  "revision": 42,
  "season": "winter",
  "seasonUpdatedAt": 1795240000000,
  "items": [
    {
      "id": "0f3c…",
      "airconId": "1cd1d717ebe8",
      "enabled": true,
      "kind": "weekly",
      "days": [1, 2, 3, 4, 5],
      "time": "06:30",
      "action": "on",
      "profileId": "a1b2…",
      "profileName": "Grundtemperatur",
      "settings": { "mode": "HEAT", "targetTemp": 21.0, "fanSpeed": 0, "verticalSwing": 2, "horizontalSwing": 2, "threeDAuto": false },
      "updatedAt": 1795250000000,
      "seasons": ["winter", "transition"]
    },
    { "id": "9d1e…", "airconId": "1cd1d717d1e2", "enabled": true, "kind": "once", "days": [], "time": "", "at": 1795300000000, "action": "off", "updatedAt": 1795250100000, "seasons": ["summer"] }
  ]
}
```

- `enabled`: globaler Schalter „Zeitpläne verwenden“. Bei `false` führt das Skript nichts aus.
- `season` (seit 0.5.72): Jahreszeit des Haushalts – `winter`, `transition` (Übergangszeit) oder `summer`; vom Admin in den Einstellungen gewählt, `seasonUpdatedAt` = Zeitpunkt der Wahl (die neuere Wahl gewinnt, auch gegenüber der Handy-zu-Handy-Synchronisierung). Fehlt das Feld, gilt der Kalender: Mai–September Sommer, sonst Winter.
- `seasons` (je Eintrag, seit 0.5.72): Jahreszeiten, in denen der Zeitplan angezeigt und ausgeführt wird (eine oder mehrere). Läuft nur, wenn `season` darin enthalten ist. Fehlt das Feld, gilt `["winter"]` (alle Zeitpläne von vor 0.5.72). Schnell-Timer (`quick`) laufen unabhängig davon und tragen das Feld nicht.
- `kind`: `weekly` (mit `days` und `time` im Format `HH:MM`) oder `once` (mit `at`).
- `action`: `on` schaltet ein und setzt die Werte aus `settings`. `off` schaltet aus, `settings` wird dann nicht verwendet.
- `settings`: Nur enthaltene Felder werden gesetzt, fehlende bleiben an der Anlage unverändert.
- Mit Profil (`profileId`, `profileName`) ist `settings` eine Kopie der Profilwerte. Das Skript verwendet **nur `settings`**. Die App aktualisiert die Kopie, wenn sich das Profil ändert.
- `everyWeeks` und `weekAnchor` (nur `weekly`, optional): Der Termin läuft nur jede `everyWeeks`-te Woche (2–4), gezählt ab der Woche, die mit dem Montag `weekAnchor` (`JJJJ-MM-TT`) beginnt; z. B. `"everyWeeks": 3, "weekAnchor": "2026-11-30"` → KW 49, 52, 3 … Fehlen die Felder oder ist `everyWeeks` 1, läuft er jede Woche.
- `quick: true` kennzeichnet einen Schnell-Timer „Aus in …“: `kind` `once`, `action` `off`. Er wird in der App nicht in der Liste geführt, es gibt höchstens einen je Anlage, und die App entfernt ihn, sobald er ausgeführt oder älter als 7 h ist. Fehlt das Feld, gilt `false`.
- Die Reihenfolge von `items` ist die Anzeigereihenfolge in der App, die Nutzer selbst festlegen. Neue Zeitpläne kommen ans Ende.
- Ausgeführte einmalige Zeitpläne (`once`) setzt die App danach auf `enabled: false`.
- Ausführung: Wöchentliche Termine werden bis 10 min nach der Zeit jede Minute wiederholt, falls die Anlage nicht erreichbar ist. Einmalige werden bis 6 h nach `at` nachgeholt.

**Revisionsverfahren – Pflicht für jedes Programm, das `schedules.config` schreibt:**

1. Lesen und `revision` merken (fehlt das Feld, gilt 0).
2. Nur die gewünschten Einträge ändern, alles andere unverändert lassen, einschließlich unbekannter Felder und Reihenfolge. Bei jedem neuen oder geänderten Eintrag `updatedAt` auf die aktuelle Zeit setzen.
3. **Unmittelbar vor dem Schreiben erneut lesen.** Hat sich `revision` geändert, hat jemand anders dazwischen geschrieben: zurück zu Schritt 1 und die Änderung auf den neuen Stand anwenden. Die App versucht das bis zu 3-mal.
4. Mit `revision` = gelesene Revision + 1 schreiben.
5. Bearbeitungsmasken: `updatedAt` des Eintrags beim Öffnen merken. Ist der Eintrag beim Speichern (Schritt 3) inzwischen ein anderer (anderes `updatedAt`) oder gelöscht, **nicht stillschweigend überschreiben**, sondern nachfragen („Überschreiben“ oder „Verwerfen“).

### `schedules.status` – Ergebnisse der Zeitpläne (nur lesen)

```json
{
  "0f3c…": { "key": "2026-11-21T06:30", "at": "2026-11-21T05:30:12.000Z", "done": true, "attempts": 1, "result": "ok" },
  "9d1e…": { "key": "once:1795300000000", "at": "2026-11-22T10:01:00.000Z", "done": false, "attempts": 3, "result": "connect ETIMEDOUT …" }
}
```

- Ein Eintrag je Zeitplan-`id`, jeweils für den letzten fälligen Termin (`key`).
- `done: true` heißt ausgeführt. Bei `false` steht in `result` der letzte Fehler.
- Einträge gelöschter Zeitpläne entfernt das Skript.

### `filter.config` – Filter-Erinnerung (lesen und schreiben)

```json
{
  "airIntervalWeeks": 2,
  "cleanAirIntervalMonths": 3,
  "units": { "1cd1d717ebe8": { "airCleanedRunDays": 40, "cleanAirCleanedRunDays": 12 } },
  "updatedAt": 1795260000000
}
```

- Zwei Filterarten mit eigenem Abstand, angegeben wie im Handbuch:
  - **Luftfilter** in Wochen (`airIntervalWeeks`, 0–4, Vorgabe 2)
  - **Allergen- und Geruchsfilter** zusammen in Monaten (`cleanAirIntervalMonths`, 0–6, Vorgabe 3)
  - `0` heißt aus.
- Gezählt werden **Betriebstage**: `runDays` aus `energy.units.<airconId>`, also nur Kalendertage, an denen die Anlage lief. Eine Woche entspricht 7, ein Monat 30 Betriebstagen.
- `airCleanedRunDays` bzw. `cleanAirCleanedRunDays`: Stand von `runDays` bei der letzten Reinigung der jeweiligen Filterart. Betriebstage seit der Reinigung = `runDays` − Stand. Fehlt der Stand, wird ab Aufzeichnungsbeginn gezählt.
- „Gereinigt“ bzw. „Erledigt“ setzt den Stand auf den aktuellen `runDays`-Wert der Anlage. Schreiben immer als Lesen – Ändern – Schreiben, andere Anlagen und Felder unverändert lassen.

### `diagnostics.config` – Diagnose an/aus (lesen und schreiben)

```json
{ "enabled": true, "events": true, "updatedAt": 1795251000000 }
```

`raw` (seit 0.5.113, fehlt = `false`): „Befehle im Detail mitschreiben“ – das Skript trägt jeden Schreibbefehl und jeden Fehler (gesendetes JSON, Verfahren, Dauer, HTTP-Status, Antwort roh, gekürzt auf 600 Zeichen) als Ereignis „Rohdaten“ in `diagnostics.log` ein; keine zusätzlichen Anfragen. `events` (seit 0.5.105, fehlt = `true`): Ereignisprotokoll an/aus – ist es `false`, schreibt das Skript nichts mehr nach `events.log` und die Smartphones nichts mehr in ihr eigenes Ereignisprotokoll. Ist die Diagnose an, wertet das Skript bei jeder 5-min-Abfrage die Erreichbarkeit aller Anlagen aus `energy.config` aus (seit 0.5.78; vorher eigene Minutenabfrage). Die App übernimmt den Schalter beim Start.

### `diagnostics.log` – Diagnoseprotokoll (lesen; leeren erlaubt)

```json
{
  "entries": [
    { "at": "2026-11-21T06:10:00.000Z", "source": "ioBroker", "subject": "Klimaanlage Schlafzimmer", "event": "nicht erreichbar", "detail": "seit 07:07 – connect ECONNREFUSED 192.168.178.197:51443" },
    { "at": "2026-11-21T11:20:00.000Z", "source": "ioBroker", "subject": "Klimaanlage Schlafzimmer", "event": "wieder erreichbar", "detail": "nach 310 min" }
  ]
}
```

- `event`: `nicht erreichbar`, `wieder erreichbar`, `Skript gestartet`, `Diagnose eingeschaltet`, `Diagnose ausgeschaltet`, `doppelte Kopie pausiert`.
- Ausfälle stehen erst ab 3 min Dauer im Protokoll (`detail` beginnt mit `seit HH:MM – `), das Ende nur zu eingetragenen Ausfällen. Die stündlichen Neustarts des WLAN-Moduls (rund 1 min) erscheinen deshalb nicht. Gleiche Einträge binnen 3 min werden nur einmal geschrieben.
- Höchstens 400 Einträge, älter als 14 Tage wird entfernt.
- Leeren: `{"entries":[]}` schreiben.
- Die Einträge der Handys (`source: "Handy"`) liegen nur auf dem jeweiligen Handy, nicht in ioBroker.

### `events.log` – Ereignisprotokoll des Skripts (nur lesen, seit 0.5.76)

```json
{
  "entries": [
    { "at": "2026-11-26T05:00:12.000Z", "subject": "Klimaanlage Büro", "text": "Zeitplan 06:00: einschalten mit Profil „Standart“ – ausgeführt" },
    { "at": "2026-11-26T15:55:03.000Z", "subject": "Klimaanlage Schlafzimmer", "text": "geändert seit 16:50 – nicht vom Skript (Handy, Fernbedienung oder anderes Gerät): Soll 20,0 → 21,0 °C" }
  ]
}
```

- Immer aktiv (unabhängig von der Diagnose), 48 h, höchstens 1500 Einträge.
- Enthält: Skriptstart, jede Änderung der einstellbaren Werte (Ein/Aus, Modus, Soll, Lüfter, Lamellen, 3D-Auto) zwischen zwei Abfragen (alle 5 min) mit Hinweis, ob das Skript dazwischen geschaltet hat, jedes Schalten durch Zeitpläne/Schnell-Timer mit Ergebnis, Wartezeiten wegen Sperre durch ein anderes Gerät und die Betriebsdaten-Prüfung.
- `text` ist für Menschen gedacht; das Format kann sich ändern. Die App zeigt die Einträge in der Diagnose zusammen mit dem Ereignisprotokoll des Handys.

### `roomTemp.input` – Thermometerwert eintragen (schreiben)

```json
{ "id": "1795251000000-4711", "airconId": "1cd1d717d1e2", "thermometer": 18.2, "raw": 21.5 }
```

- `thermometer`: Wert eines Thermometers im Raum (5–40 °C); `raw`: Fühlerwert der Anlage zum selben Zeitpunkt (fehlt er, nimmt das Skript seinen letzten Wert).
- Löschen eines gespeicherten Messwerts: `{ "id": "…", "airconId": "…", "delete": "<id des Messwerts>" }`.
- Löschen aller eingetragenen Messwerte einer Anlage (seit 0.5.111, App: nur Admin, nur wenn ein Raumthermometer mitlernt): `{ "id": "…", "airconId": "…", "deleteAllHand": true }`. Das Skript merkt sich den Zeitpunkt in `roomTemp.samples` unter `cleared`; ältere Werte aus Handy-Sicherungen werden danach nicht mehr wiederhergestellt. Die Shelly-Paare in `roomTemp.sensorSamples` bleiben.
- Wiederherstellen (seit 0.5.77, von der App aus ihrer Sicherung): `{ "id": "…", "airconId": "…", "restore": [ <Messwerte wie in roomTemp.samples> ] }` – wird nur übernommen, wenn für die Anlage keine Messwerte mehr vorhanden sind.
- Raumthermometer-Werte wiederherstellen (seit 0.5.123): `{ "id": "…", "airconId": "…", "restoreSensor": [ <Paare wie in roomTemp.sensorSamples> ] }` – nur, wenn `roomTemp.sensorSamples` für die Anlage leer ist; Ergebnis im Ereignisprotokoll, nicht in `input`.
- Das Skript übernimmt den Wert nur, wenn es Daten der Anlage aus den letzten 10 min hat und die Abweichung zwischen −5 und +12 °C liegt; das Ergebnis steht danach in `roomTemp.model` → `units.<airconId>.input`.

### `roomTemp.samples` – gespeicherte Messwerte (nur lesen)

```json
{ "units": { "1cd1d717d1e2": [
  { "id": "…", "at": "2026-11-24T06:44:00.000Z", "thermo": 18.2, "raw": 21.5, "offset": 3.3, "scenario": "Heizen, aktiv länger",
    "f": { "on": 1, "heat": 1, "comp": 1, "runFresh": 0.264, "restFresh": 0, "offFresh": 0, "trend": -1.5, "outdoor": -3, "fan": 2, "setDiff": -3.5, "other": 0, "otherOff": 0 },
    "ctx": { "power": true, "mode": "HEAT", "preset": 20.5, "fan": 0, "outdoor": -3, "comp": true, "compMin": 22, "powerMin": 104,
             "others": { "c0e2d1a9b8f7": { "power": false, "mode": "HEAT", "comp": false, "raw": 24.1 } } } }
] } }
```

Lagen „aktiv seit kurzem/länger“ heißen bis 0.5.73 „Verdichter startet/läuft“; das Skript benennt gespeicherte Werte beim Lesen um („aktiv“ = dieser Raum fordert an, Statusbit je Innengerät). Werte verfallen nicht mit der Zeit; je Anlage und Lage (`scenario`) höchstens 100 – darüber ersetzt ein neuer Wert den ältesten derselben Lage, Werte anderer Lagen (z. B. Heizen im Winter, Kühlen im Sommer) bleiben unberührt. Merkmale `f`: eingeschaltet, Modus Heizen, aktiv länger, `runFresh`/`restFresh` = e^(−Minuten seit Verdichter-Start bzw. -Stopp / 15), `offFresh` = e^(−Minuten seit Ausschalten / 30), `trend` = Fühleränderung der letzten ~10 min, Außentemperatur, Lüfterstufe (Auto = 2), Soll minus Fühler, seit 0.5.77 `other` = eine andere Anlage am gemeinsamen Außengerät fordert an, `otherOff` = dasselbe, während diese Anlage aus ist (ältere Werte ohne diese Merkmale zählen als 0). `ctx` (seit 0.5.77) ist der Rohzustand zum Messwert, damit spätere Merkmale auch für ältere Werte berechnet werden können. Seit 0.5.123 tragen auch die Aus-Lagen den zuletzt eingestellten Modus („Aus (nach Heizen)“, „Aus, kürzlich abgeschaltet (nach Kühlen)“); ältere Werte benennt das Skript beim Lesen um (Modus aus `ctx.mode`, ohne `ctx` aus `f.heat` bzw. der Außentemperatur). Jedes Handy mit KlimaPilot hält eine Kopie der Messwerte (höchstens alle 6 h aktualisiert) und schickt sie zurück, falls ioBroker für eine Anlage keine Werte mehr hat; seit 0.5.123 ebenso eine Kopie von `roomTemp.sensorSamples`.

### `roomTemp.model` – gelernte Abweichung (nur lesen)

```json
{ "updatedAt": "2026-11-24T06:45:00.000Z", "units": { "1cd1d717d1e2": {
  "season": "heat", "using": "model", "samples": 14, "offset": 3.4, "scenario": "Heizen, aktiv länger",
  "scenarios": ["Aus (nach Heizen)", "Aus, kürzlich abgeschaltet (nach Heizen)", "Heizen, aktiv seit kurzem", "Heizen, aktiv länger", "Heizen, Pause kurz", "Heizen, Pause lang"],
  "coverage": { "Heizen, aktiv länger": 5, "Heizen, Pause lang": 4 },
  "errorModel": 0.31, "errorMean": 0.62, "minForModel": 8, "weights": { "comp": -1.2 },
  "last": { "id": "…", "at": "…", "thermo": 18.2, "raw": 21.5 },
  "input": { "id": "…", "at": "…", "ok": true, "message": "Messwert 18,2 °C übernommen (5 gesamt)." }
} } }
```

- `season` (seit 0.5.123): Lernmodell, in dem die Anlage gerade ist – `heat` oder `cool`. Das Skript lernt je Anlage getrennt fürs Heizen und fürs Kühlen, weil sich der Fühler beim Kühlen anders verhält; ein gemeinsames Modell würde beide verschlechtern. Zuordnung über den eingestellten Modus (auch bei ausgeschalteter Anlage): Kühlen/Trocknen → `cool`, Heizen → `heat`, Auto/Lüfter nach Außentemperatur (ab 18 °C `cool`). `using`, `samples`, `offset`, `scenarios`, `coverage`, `errorModel`/`errorMean`, `weights`, `extras`, `handSamples` und `sensorSamples` gelten nur für dieses Modell; `handSamplesTotal`/`sensorSamplesTotal` zählen alle Werte der Anlage.
- `offset`: aktuelle Abweichung (Raum = Fühler − offset), `null` ohne aktuelle Daten. Wird alle 5 min neu geschrieben; beim Eintragen eines Thermometerwerts fragt das Skript die Anlage einmal frisch ab.
- `using`: `none` (unter 3 Werten), `mean` (Mittelwert), `model` (Ridge-Regression über die Merkmale; nur wenn sie in der Kreuzprüfung um mehr als 0,05 °C besser trifft als der Mittelwert, ab 8 Werten). Vorhersagen bleiben höchstens 1 °C außerhalb der gemessenen Abweichungen.
- `errorModel`/`errorMean`: mittlerer Fehler in der Kreuzprüfung (°C). `weights`: Einfluss je Merkmalseinheit (nur zur Ansicht).
- `extras` (seit 0.5.120): Zusatzmerkmale, die das Skript verwendet – `fanRest` (Lüfter × Pause), `trendRun`/`trendRest` (Fühlertrend beim Anfordern bzw. in der Pause), `outdoorOn` (Außentemperatur im Betrieb). Jedes wird nur genommen, wenn es in der Kreuzprüfung mit den echten Messwerten um mindestens 0,02 °C besser trifft; die Auswahl wird höchstens alle 6 h neu geprüft. `errorBase`: Fehler ohne Zusatzmerkmale zum Vergleich.

### `roomTemp.probe` / `roomTemp.probeResult` – Betriebsdaten einmal prüfen

Gestartet in der App (Systemeinstellungen → Diagnose → „Betriebsdaten der Anlagen prüfen“, zeigt das Ergebnis an) oder indem man `roomTemp.probe` in ioBroker auf einen beliebigen Wert setzt. Das Skript fragt jede Anlage einmal nach Verdichterfrequenz (`0x11`), Betriebsstrom (`0x90`), Wärmetauscher-Temperatur innen (`0x81`, `0x87`) und intern verwendetem Sollwert (`0x05`) – per `setAirconStat` mit leerem Befehlsblock, der nichts verändert. Ergebnis in `roomTemp.probeResult` (Rohbytes und umgerechnete Werte, Ein/Aus vorher und nachher). Schaltet sich eine Anlage dabei aus, schaltet das Skript sie sofort wieder ein und vermerkt das im Diagnoseprotokoll. Jede solche Anfrage gibt dem Skript 60 s lang das alleinige Schreibrecht am Modul; Handys können in dieser Zeit nicht steuern. Protokoll nach der WF-RAC-Referenz der Home-Assistant-Integration [jeatheak/Mitsubishi-WF-RAC-Integration](https://github.com/jeatheak/Mitsubishi-WF-RAC-Integration) (`docs/wf-rac-module-reference.md`).

### `alexa.*` – Steuerung mit Alexa über den iot-Adapter (seit 0.5.98)

Die App legt die Objekte an (bei jedem 5-min-Abgleich der Hauptseite, nur wenn sich etwas ändert) und führt ihre Liste in `alexa.config`. Das Skript löscht alles unter `alexa`, was nicht in der Liste steht. Diese Datenpunkte sind – anders als die übrigen – keine JSON-Texte, sondern einfache Werte, weil der iot-Adapter sie so erwartet.

- `alexa.<airconId>` – Kanal „Klima <Raum>“ mit `smartName` (smartType `airCondition`); erscheint im iot-Adapter als Klimagerät.
  - `power` (boolean, `switch.power`): Ein/Aus.
  - `setpoint` (number, `level.temperature`, 16–30 °C, auf 0,5 gerundet): Solltemperatur.
  - `mode` (number, `level.mode.airconditioner`): 0 AUTO, 3 COOL, 4 DRY, 6 FAN_ONLY, 7 HEAT.
- `alexa.scenes.<airconId>_fan<0–4>` – Szene „<Raum> Lüfter Auto/Leise/Niedrig/Mittel/Hoch“ (boolean, Rolle `button`).
- `alexa.scenes.<airconId>_p_<Profil-ID>` – Szene „<Raum> <Profilname>“; Sonderzeichen der Profil-ID werden zu `_`.
- `alexa.config` (JSON): `{ "items": [ { "id", "kind", "name", "profile"? } ] }`; bei Profilszenen stehen unter `profile` die Werte wie im Profil (`power`, `mode`, `targetTemp`, `fanSpeed`, `verticalSwing`, `horizontalSwing`, `threeDAuto`; `null` = unverändert).

Ablauf: Schreiben mit `ack: false` (so schreibt der iot-Adapter). Das Skript sammelt alles, was innerhalb von 2 s zur selben Anlage kommt, und schickt genau einen Befehl: erst das Profil, dann die einzeln gesetzten Werte. Nur Gesagtes ändert sich; die Lüfterstufe geht nur mit, wenn sie sich dadurch ändert (sonst endet Eco). Ein/Aus ändert sich nur über `power` oder ein Profil mit eigenem Ein/Aus. Den Zustand schreibt das Skript mit `ack: true` aus der 5-min-Abfrage und nach jedem eigenen Befehl.

### Interne Datenpunkte (nicht verwenden)

- `profileSync.*`: Ereignisprotokoll der Klimaprofil-Synchronisierung zwischen den Handys. Das Format ist intern und kann sich ändern. Profilwerte, die Zeitpläne brauchen, stehen als Kopie in `schedules.config` → `settings`.
- `accounts`: früherer Kontodatenpunkt der App, nur noch zur Übernahme alter Daten.
- `roomTemp.track`: letzte Wechsel von Ein/Aus und Verdichter je Anlage, damit die Dauer einen Skript-Neustart übersteht.
- `script.owner`: welche Kopie des Skripts gerade arbeitet (`{id, script, startedAt}`). Läuft das Skript versehentlich doppelt, arbeitet nur die zuletzt gestartete Kopie, die andere pausiert und meldet sich im ioBroker-Log bzw. im Diagnoseprotokoll.
- Nicht in ioBroker, sondern nur auf den Handys (per Handy-zu-Handy-Synchronisierung): die Jahreszeit-Auswahl der Profile und das Ausblenden der Zeitpläne in der App.

## GitHub

- [Repository](https://github.com/Apropo1710/KlimaPilot)
- [GitHub Actions](https://github.com/Apropo1710/KlimaPilot/actions)
- Der Workflow „KlimaPilot WLAN Branch Validation“ prüft jeden Push auf `test` (Unit-Tests, Kompilierung, Paket, Version, Signatur).
- [Produktions-APK](https://github.com/Apropo1710/KlimaPilot/releases/download/latest/KlimaPilot.apk)
