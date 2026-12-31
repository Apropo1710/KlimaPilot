/*
 * KlimaPilot – ioBroker-Skript (JavaScript-Adapter)
 *
 * Wird von KlimaPilot eingerichtet und aktualisiert (Einstellungen → ioBroker-Skript).
 * Es erledigt folgende Dinge, auch wenn kein Smartphone zu Hause oder die App geschlossen ist:
 *
 * 1. Energieaufzeichnung: liest alle 5 Minuten den Energiezähler jeder Klimaanlage und schreibt
 *    Stunden- und Tageswerte nach 0_userdata.0.KlimaPilot.energy.units.<Geräte-ID>.
 *    Der Zähler meldet den Verbrauch des aktuellen Laufs in 0,25-kWh-Schritten (Segment 0x94/0x10)
 *    und beginnt beim Einschalten wieder bei 0; fällt der Wert, hat ein neuer Lauf begonnen.
 *    Weil ein Schritt oft über eine Stunde dauert, wird jeder Schritt auf die Ablesungen verteilt,
 *    bei denen die Anlage seit dem letzten Schritt eingeschaltet war (gleichmäßige Stundenwerte).
 *
 * 2. Zeitpläne: prüft jede Minute die Zeitpläne aus 0_userdata.0.KlimaPilot.schedules.config
 *    und schaltet fällige Anlagen. Ergebnisse stehen in 0_userdata.0.KlimaPilot.schedules.status.
 *    Es laufen nur Zeitpläne der gewählten Jahreszeit (Winter, Übergangszeit, Sommer).
 *
 * 3. Diagnose (nur wenn in KlimaPilot eingeschaltet): wertet bei jeder 5-min-Abfrage die lokale Erreichbarkeit
 *    und protokolliert Ausfälle in 0_userdata.0.KlimaPilot.diagnostics.log.
 *
 * 4. Raumtemperatur lernen: Der Fühler im Innengerät misst je nach Lage zu viel. Zu jedem in der App
 *    eingetragenen Thermometerwert merkt sich das Skript den Zustand der Anlage (Modus, Verdichter
 *    und wie lange er schon läuft bzw. steht, Fühlertrend, Lüfter, Außentemperatur …) und lernt
 *    daraus je Anlage die Abweichung. Nutzt nur die ohnehin laufenden Abfragen.
 *
 * 5. Ereignisprotokoll (immer aktiv, 48 h, 0_userdata.0.KlimaPilot.events.log): jede Änderung an einer
 *    Anlage zwischen zwei Abfragen (alle 5 min), jedes Schalten durch das Skript (Zeitplan,
 *    Betriebsdaten-Prüfung) und Wartezeiten wegen einer Sperre durch ein anderes Gerät. Zeigt auch,
 *    was passiert, während keine App offen ist. KlimaPilot zeigt es in der Diagnose zusammen mit dem
 *    Protokoll des Handys.
 *
 * Anlagen (IP, Geräte-ID), Strompreis und Zeitpläne schreibt KlimaPilot selbst.
 * Anfragen an dieselbe Anlage laufen nacheinander, weil das WLAN-Modul nur eine Verbindung
 * gleichzeitig verträgt.
 */

const http = require('http');
const https = require('https');

const ENERGY_ROOT = '0_userdata.0.KlimaPilot.energy';
const ENERGY_CONFIG_ID = `${ENERGY_ROOT}.config`;
const SCHEDULE_ROOT = '0_userdata.0.KlimaPilot.schedules';
const SCHEDULE_CONFIG_ID = `${SCHEDULE_ROOT}.config`;
const SCHEDULE_STATUS_ID = `${SCHEDULE_ROOT}.status`;
const DIAG_ROOT = '0_userdata.0.KlimaPilot.diagnostics';
const DIAG_CONFIG_ID = `${DIAG_ROOT}.config`;
const DIAG_LOG_ID = `${DIAG_ROOT}.log`;
const DIAG_MAX_ENTRIES = 400;
const DIAG_KEEP_DAYS = 14;
const OWNER_ID = '0_userdata.0.KlimaPilot.script.owner';
const EVENTS_ID = '0_userdata.0.KlimaPilot.events.log';
const EVENTS_KEEP_MS = 48 * 3600 * 1000;
const EVENTS_MAX = 1500;
const POLL_MINUTES = 5;
const HOURLY_DAYS = 31;          // Stundenwerte werden 31 Tage aufbewahrt, Tageswerte unbegrenzt.
const SPREAD_MAX_SLOTS = 12 * 60 / 5; // Ein Zählerschritt wird auf höchstens 12 h Laufzeit verteilt.
const ONCE_GRACE_MS = 6 * 3600 * 1000; // Einmalige Timer werden bis 6 h nach ihrem Termin nachgeholt.
const RETRY_FAST_MS = 10 * 60 * 1000;   // Fehlgeschlagene Termine: erst 10 min lang jede Minute (die Module starten stündlich kurz neu),
const RETRY_SLOW_MS = 5 * 60 * 1000;    // danach alle 5 min (seit 0.5.136; nach so einem Neustart fehlt ein Modul manchmal rund 1 h),
const RETRY_WINDOW_MS = 90 * 60 * 1000; // wöchentliche insgesamt 90 min lang.
const PORT = 51443;
const TIMEOUT_MS = 10000;
const OPERATOR_ID = '98c7ec9c-1dac-4e5f-8d16-a145f58a38db';
const DEVICE_ID = 'klimapilot-iobroker';

// ---------------------------------------------------------------------------------------------
// Verbindung zum WF-RAC-Modul
// ---------------------------------------------------------------------------------------------

// Firmware ab November 2026 (WF-RAC 010/142, WF-RAC-HTTPS 033/222, WCBN4612L 054) verlangt
// „Account management V2“: Schreibbefehle mit apiVer 2.0 und der MAC der Anlage (= airconId) als
// operatorId, setAirconStat zusätzlich mit opemode 0; Lesen bleibt wie bisher. Entschieden je Anlage
// aus der Firmware, die jede Statusabfrage mitliefert – dieselbe Regel wie die Original-App und
// KlimaPilot (AccountFormat in WfRacClient.kt). Referenz: blues-sechseck/Mitsubishi-WF-RAC-Integration,
// docs/wf-rac-module-reference.md §2.5.
const V2_COMMANDS = ['setAirconStat', 'updateAccountInfo', 'deleteAccountInfo'];
const accountV2 = {}; // airconId → true, wenn die Firmware V2 verlangt
const forcedV2 = {}; // airconId → true, wenn die Anlage die alte Form mit result 20 abgelehnt hat
const registeredV2 = {}; // airconId → true, sobald dieses Skript sich seit dem Start in V2-Form angemeldet hat

function firmwareIsV2(modelNrRaw, wireless, mcu) {
    const num = v => (v === undefined || v === null || !/^\s*\d+\s*$/.test(String(v))) ? null : Number(v);
    if (modelNrRaw === 3) { const w = num(wireless); return w !== null && w >= 40; }
    const m = num(mcu);
    return m !== null && ((m >= 140 && m <= 199) || (m >= 220 && m <= 299));
}

function post(scheme, host, command, contents, v2Id, trace) {
    const envelope = {
        apiVer: v2Id ? '2.0' : '1.0',
        command,
        deviceId: DEVICE_ID,
        operatorId: v2Id || OPERATOR_ID,
        timestamp: Math.floor(Date.now() / 1000),
    };
    if (v2Id && command === 'setAirconStat') envelope.opemode = 0;
    envelope.contents = contents;
    const body = JSON.stringify(envelope);
    if (trace) { trace.body = body; trace.start = Date.now(); trace.data = ''; trace.status = null; }
    const lib = scheme === 'HTTPS' ? https : http;
    return new Promise((resolve, reject) => {
        const req = lib.request({
            host, port: PORT, method: 'POST', path: `/beaver/command/${command}`,
            headers: { 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(body), Connection: 'close' },
            timeout: TIMEOUT_MS,
            rejectUnauthorized: false, // Das Modul hat ein selbst ausgestelltes Zertifikat.
        }, res => {
            let data = '';
            if (trace) trace.status = res.statusCode;
            res.on('data', chunk => { data += chunk; if (trace) trace.data = data; });
            res.on('end', () => {
                let json;
                try { json = JSON.parse(data); } catch (e) {
                    // Das Modul hat geantwortet, nur unbrauchbar (033/222: nach ~3 s „HTTP 200, 0 Bytes“) – das
                    // Verfahren stimmt also, ein Wechsel auf das andere wäre nur eine sinnlose Zusatzanfrage.
                    const err = new Error(data.length ? `Ungültige Antwort: ${e.message}` : 'Leere Antwort vom Modul');
                    err.answered = true;
                    err.empty = data.length === 0;
                    reject(err);
                    return;
                }
                if (json.result !== 0) {
                    const err = new Error(`Modul antwortet mit result ${json.result}`);
                    err.refused = true;
                    err.result = json.result;
                    reject(err);
                } else resolve(json.contents || {});
            });
        });
        req.on('timeout', () => req.destroy(new Error('Zeitüberschreitung')));
        req.on('error', reject);
        req.end(body);
    });
}

const schemes = {}; // zuletzt funktionierendes Verfahren je Anlage
// Seit 0.5.117 dauerhaft gemerkt: nach einem Skriptstart sonst immer zuerst HTTP – bei 033/222 eine sinnlose
// Anfrage mit „socket hang up“, weil die Module nur noch HTTPS beantworten.
const SCHEMES_ID = '0_userdata.0.KlimaPilot.schemes';
let schemesLoaded = false;
async function loadSchemes() {
    if (schemesLoaded) return;
    schemesLoaded = true;
    try {
        await ensureJsonState(SCHEMES_ID, 'KlimaPilot – zuletzt funktionierendes Verfahren (HTTP/HTTPS) je Anlage (intern)', {});
        const saved = await readJson(SCHEMES_ID) || {};
        for (const [id, scheme] of Object.entries(saved)) if (!schemes[id] && (scheme === 'HTTP' || scheme === 'HTTPS')) schemes[id] = scheme;
    } catch (e) { log(`KlimaPilot Verfahren: ${e.message}`, 'warn'); }
}
async function rememberScheme(airconId, scheme) {
    if (schemes[airconId] === scheme) return;
    schemes[airconId] = scheme;
    try { await setStateAsync(SCHEMES_ID, JSON.stringify(schemes), true); } catch (e) { /* nur Komfort */ }
}

// Referenz §2.6: je Anlage eine Verbindung zur Zeit und mindestens 1 s zwischen zwei Anfragen, sonst
// bricht das Modul Verbindungen ab („socket hang up“). Lesen direkt vor dem Schreiben war bisher ohne Pause.
const MIN_GAP_MS = 1200;
const lastRequestAt = {};

async function request(unit, command, contents) {
    const wait = (lastRequestAt[unit.airconId] || 0) + MIN_GAP_MS - Date.now();
    if (wait > 0) await sleep(wait);
    try { return await requestNow(unit, command, contents); } finally { lastRequestAt[unit.airconId] = Date.now(); }
}

/**
 * „Befehle im Detail mitschreiben“ (seit 0.5.113, Schalter in der App, diagnostics.config.raw): jeder
 * Schreibbefehl und jeder Fehler mit gesendetem JSON, Verfahren, Dauer bis Antwort/Abbruch, HTTP-Status und
 * Antwort roh ins Diagnoseprotokoll. Nur Mitschrift – keine zusätzliche Anfrage an die Anlage.
 */
let rawConfig = { at: 0, on: false };
async function rawLogOn() {
    if (Date.now() - rawConfig.at < 60000) return rawConfig.on;
    let on = false;
    try { on = existsObject(DIAG_CONFIG_ID) && (await readJson(DIAG_CONFIG_ID) || {}).raw === true; } catch (e) { on = false; }
    rawConfig = { at: Date.now(), on };
    return on;
}

function rawLog(unit, command, scheme, trace, error) {
    (async () => {
        if (!(await rawLogOn())) return;
        const ms = trace.start ? Date.now() - trace.start : null;
        const shorten = (text, max) => { const t = String(text || ''); return t.length > max ? `${t.slice(0, max)}… (${t.length} Zeichen)` : t; };
        const parts = [
            `${command} über ${scheme}`,
            ms !== null ? `${ms} ms` : '',
            trace.status !== null && trace.status !== undefined ? `HTTP ${trace.status}` : 'keine HTTP-Antwort',
            error ? `Fehler: ${error.message}${error.code ? ` [${error.code}]` : ''}` : 'ok',
            `gesendet: ${shorten(trace.body, 600)}`,
            `empfangen: ${trace.data ? shorten(trace.data, 600) : '(nichts)'}`,
        ].filter(Boolean);
        await diagLog(unit.name || unit.airconId, 'Rohdaten', parts.join(' · '));
    })().catch(() => {});
}

async function requestNow(unit, command, contents) {
    // Unter V2 vor dem ersten Schreibbefehl einmal in V2-Form anmelden (Referenz: „register once in that
    // format“) – 033/222 hat am 02.12. Schreibbefehle ohne Anmeldung mit „socket hang up“ abgebrochen.
    if (command === 'setAirconStat' && accountV2[unit.airconId] && !registeredV2[unit.airconId]) {
        try { await registerAccount(unit); } catch (e) { log(`KlimaPilot: V2-Anmeldung ${unit.airconId} fehlgeschlagen: ${e.message}`, 'warn'); }
    }
    const v2Id = V2_COMMANDS.includes(command) && accountV2[unit.airconId] ? unit.airconId : null;
    if (v2Id && command === 'updateAccountInfo') contents = Object.assign({}, contents, { accountId: unit.airconId });
    if (command === 'deleteAccountInfo' && v2Id) throw new Error('deleteAccountInfo unter V2 würde das gemeinsame Konto aller Geräte löschen');
    await loadSchemes();
    const first = schemes[unit.airconId] || unit.scheme || 'HTTP';
    const order = first === 'HTTPS' ? ['HTTPS', 'HTTP'] : ['HTTP', 'HTTPS'];
    let lastError;
    const writing = command !== 'getAirconStat';
    for (const scheme of order) {
        const trace = {};
        try {
            const result = await post(scheme, unit.host, command, contents, v2Id, trace);
            await rememberScheme(unit.airconId, scheme);
            if (writing) rawLog(unit, command, scheme, trace, null);
            return result;
        } catch (e) {
            rawLog(unit, command, scheme, trace, e);
            // Verfahren stimmt, das Modul lehnt ab oder antwortet unbrauchbar: kein Versuch über das andere.
            if (e.refused || e.answered) { await rememberScheme(unit.airconId, scheme); throw e; }
            lastError = e;
        }
    }
    throw lastError;
}

// Anfragen je Anlage nacheinander ausführen.
const queues = {};
function serial(unit, task) {
    const key = unit.host;
    const run = (queues[key] || Promise.resolve()).catch(() => {}).then(task);
    queues[key] = run.catch(() => {});
    return run;
}

const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

async function readStat(unit) {
    const contents = await request(unit, 'getAirconStat', { airconId: unit.airconId });
    if (contents.airconId && contents.airconId !== unit.airconId) {
        throw new Error(`An ${unit.host} antwortet eine andere Anlage (${contents.airconId})`);
    }
    let modelNrRaw = null;
    try { modelNrRaw = decodeStat(contents.airconStat).modelNrRaw; } catch (e) { /* Modell egal, wenn unlesbar */ }
    const v2 = !!forcedV2[unit.airconId] || firmwareIsV2(modelNrRaw,
        contents.wireless && contents.wireless.firmVer, contents.mcu && contents.mcu.firmVer);
    if (v2 && !accountV2[unit.airconId]) eventLog(unit.name || unit.airconId, 'Firmware verlangt Account management V2 – Befehle gehen ab jetzt im neuen Format raus');
    accountV2[unit.airconId] = v2;
    return contents;
}

/** Anmeldung am Modul im Format, das die Firmware verlangt; result 20 = alte Form abgelehnt → einmal V2. */
async function registerAccount(unit) {
    const contents = { accountId: OPERATOR_ID, airconId: unit.airconId, remote: 0, timezone: 'Europe/Berlin' };
    try {
        await request(unit, 'updateAccountInfo', contents);
        if (accountV2[unit.airconId]) registeredV2[unit.airconId] = true;
    } catch (e) {
        if (!(e.refused && e.result === 20 && !accountV2[unit.airconId])) throw e;
        forcedV2[unit.airconId] = true;
        accountV2[unit.airconId] = true;
        eventLog(unit.name || unit.airconId, 'Anmeldung in alter Form abgelehnt (result 20) – wechsle auf Account management V2');
        await request(unit, 'updateAccountInfo', contents);
        registeredV2[unit.airconId] = true;
    }
}

// ---------------------------------------------------------------------------------------------
// airconStat: Lesen und Schreiben (Übertragung von Codec.kt aus KlimaPilot)
// ---------------------------------------------------------------------------------------------

const MODES = { AUTO: [0x20, 0x00], COOL: [0x28, 0x08], HEAT: [0x30, 0x10], FAN: [0x2c, 0x0c], DRY: [0x24, 0x04] };
const CMD_AIRFLOW = [0x0f, 0x08, 0x09, 0x0a, 0x0e];
const RCV_AIRFLOW = [0x07, 0x00, 0x01, 0x02, 0x06];
const CMD_WIND_UD = [[192, 128], [128, 128], [128, 144], [128, 160], [128, 176]];
const CMD_WIND_LR = [[3, 16], [2, 16], [2, 17], [2, 18], [2, 19], [2, 20], [2, 21], [2, 22]];
const NO_SEGMENTS = [1, 255, 255, 255, 255];
// Thermistortabellen Innen- und Außentemperatur des WF-RAC-Moduls (Index = Rohwert, aus pywfrac, MIT; wie TempTables.kt).
const INDOOR_TEMPS = [
    -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0, -30.0,
    -29.0, -28.0, -27.0, -26.0, -25.0, -24.0, -23.0, -22.5, -22.0, -21.0, -20.0, -19.5, -19.0, -18.0, -17.5, -17.0,
    -16.5, -16.0, -15.0, -14.5, -14.0, -13.5, -13.0, -12.5, -12.0, -11.5, -11.0, -10.5, -10.0, -9.5, -9.0, -8.6,
    -8.3, -8.0, -7.5, -7.0, -6.5, -6.0, -5.6, -5.3, -5.0, -4.5, -4.0, -3.6, -3.3, -3.0, -2.6, -2.3,
    -2.0, -1.6, -1.3, -1.0, -0.5, 0.0, 0.3, 0.6, 1.0, 1.3, 1.6, 2.0, 2.3, 2.6, 3.0, 3.2,
    3.5, 3.7, 4.0, 4.3, 4.6, 5.0, 5.3, 5.6, 6.0, 6.3, 6.6, 7.0, 7.2, 7.5, 7.7, 8.0,
    8.3, 8.6, 9.0, 9.2, 9.5, 9.7, 10.0, 10.3, 10.6, 11.0, 11.2, 11.5, 11.7, 12.0, 12.3, 12.6,
    13.0, 13.2, 13.5, 13.7, 14.0, 14.2, 14.5, 14.7, 15.0, 15.3, 15.6, 16.0, 16.2, 16.5, 16.7, 17.0,
    17.2, 17.5, 17.7, 18.0, 18.2, 18.5, 18.7, 19.0, 19.2, 19.5, 19.7, 20.0, 20.2, 20.5, 20.7, 21.0,
    21.2, 21.5, 21.7, 22.0, 22.2, 22.5, 22.7, 23.0, 23.2, 23.5, 23.7, 24.0, 24.2, 24.5, 24.7, 25.0,
    25.2, 25.5, 25.7, 26.0, 26.2, 26.5, 26.7, 27.0, 27.2, 27.5, 27.7, 28.0, 28.2, 28.5, 28.7, 29.0,
    29.2, 29.5, 29.7, 30.0, 30.2, 30.5, 30.7, 31.0, 31.3, 31.6, 32.0, 32.2, 32.5, 32.7, 33.0, 33.2,
    33.5, 33.7, 34.0, 34.2, 34.5, 34.7, 35.0, 35.3, 35.6, 36.0, 36.2, 36.5, 36.7, 37.0, 37.2, 37.5,
    37.7, 38.0, 38.3, 38.6, 39.0, 39.2, 39.5, 39.7, 40.0, 40.3, 40.6, 41.0, 41.2, 41.5, 41.7, 42.0,
    42.3, 42.6, 43.0, 43.2, 43.5, 43.7, 44.0, 44.3, 44.6, 45.0, 45.3, 45.6, 46.0, 46.2, 46.5, 46.7,
    47.0, 47.3, 47.6, 48.0, 48.3, 48.6, 49.0, 49.3, 49.6, 50.0, 50.3, 50.6, 51.0, 51.3, 51.6, 52.0
];

const OUTDOOR_TEMPS = [
    -50.0, -50.0, -50.0, -50.0, -50.0, -48.9, -46.0, -44.0, -42.0, -41.0, -39.0, -38.0, -37.0, -36.0, -35.0, -34.0,
    -33.0, -32.0, -31.0, -30.0, -29.0, -28.5, -28.0, -27.0, -26.0, -25.5, -25.0, -24.0, -23.5, -23.0, -22.5, -22.0,
    -21.5, -21.0, -20.5, -20.0, -19.5, -19.0, -18.5, -18.0, -17.5, -17.0, -16.5, -16.0, -15.5, -15.0, -14.6, -14.3,
    -14.0, -13.5, -13.0, -12.6, -12.3, -12.0, -11.5, -11.0, -10.6, -10.3, -10.0, -9.6, -9.3, -9.0, -8.6, -8.3,
    -8.0, -7.6, -7.3, -7.0, -6.6, -6.3, -6.0, -5.6, -5.3, -5.0, -4.6, -4.3, -4.0, -3.7, -3.5, -3.2,
    -3.0, -2.6, -2.3, -2.0, -1.7, -1.5, -1.2, -1.0, -0.6, -0.3, 0.0, 0.2, 0.5, 0.7, 1.0, 1.3,
    1.6, 2.0, 2.2, 2.5, 2.7, 3.0, 3.2, 3.5, 3.7, 4.0, 4.2, 4.5, 4.7, 5.0, 5.2, 5.5,
    5.7, 6.0, 6.2, 6.5, 6.7, 7.0, 7.2, 7.5, 7.7, 8.0, 8.2, 8.5, 8.7, 9.0, 9.2, 9.5,
    9.7, 10.0, 10.2, 10.5, 10.7, 11.0, 11.2, 11.5, 11.7, 12.0, 12.2, 12.5, 12.7, 13.0, 13.2, 13.5,
    13.7, 14.0, 14.2, 14.4, 14.6, 14.8, 15.0, 15.2, 15.5, 15.7, 16.0, 16.2, 16.5, 16.7, 17.0, 17.2,
    17.5, 17.7, 18.0, 18.2, 18.5, 18.7, 19.0, 19.2, 19.4, 19.6, 19.8, 20.0, 20.2, 20.5, 20.7, 21.0,
    21.2, 21.5, 21.7, 22.0, 22.2, 22.5, 22.7, 23.0, 23.2, 23.5, 23.7, 24.0, 24.2, 24.5, 24.7, 25.0,
    25.2, 25.5, 25.7, 26.0, 26.2, 26.5, 26.7, 27.0, 27.2, 27.5, 27.7, 28.0, 28.2, 28.5, 28.7, 29.0,
    29.2, 29.5, 29.7, 30.0, 30.2, 30.5, 30.7, 31.0, 31.3, 31.6, 32.0, 32.2, 32.5, 32.7, 33.0, 33.2,
    33.5, 33.7, 34.0, 34.3, 34.6, 35.0, 35.2, 35.5, 35.7, 36.0, 36.3, 36.6, 37.0, 37.2, 37.5, 37.7,
    38.0, 38.3, 38.6, 39.0, 39.3, 39.6, 40.0, 40.3, 40.6, 41.0, 41.3, 41.6, 42.0, 42.3, 42.6, 43.0,
];
const emptyBlock = () => [0, 0, 0, 0, 0, 0xff, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];

function crc16(bytes) {
    let crc = 0xffff;
    for (const b of bytes) {
        crc ^= (b << 8);
        for (let i = 0; i < 8; i++) crc = (crc & 0x8000) ? ((crc << 1) ^ 0x1021) & 0xffff : (crc << 1) & 0xffff;
    }
    return crc;
}
const withCrc = bytes => { const crc = crc16(bytes); return bytes.concat([crc & 0xff, crc >> 8]); };

function decodeStat(base64) {
    const d = [...Buffer.from(base64, 'base64')];
    const start = d[18] * 4 + 21;
    const c = d.slice(start, start + 18);
    const segments = d.slice(start + 19, d.length - 2);
    let energy = null;
    let outdoor = null;
    let indoor = null;
    for (let i = 0; i + 3 < segments.length; i += 4) {
        if (segments[i] === 0x80 && segments[i + 1] === 0x20 && segments[i + 2] < INDOOR_TEMPS.length) indoor = INDOOR_TEMPS[segments[i + 2]];
        if (segments[i] === 0x94 && segments[i + 1] === 0x10) energy = ((segments[i + 3] << 8) | segments[i + 2]) * 0.25;
        if (segments[i] === 0x80 && segments[i + 1] === 0x10 && segments[i + 2] < OUTDOOR_TEMPS.length) outdoor = OUTDOOR_TEMPS[segments[i + 2]];
    }
    const modelNrRaw = c[0] & 0x7f;
    const modelNr = modelNrRaw === 3 ? 2 : [0, 1, 2].indexOf(modelNrRaw);
    const mode = Object.keys(MODES).find(m => MODES[m][1] === (c[2] & 0x3c)) || null;
    return {
        power: (c[2] & 0x03) === 1,
        mode,
        presetTemp: c[4] / 2,
        airFlow: RCV_AIRFLOW.indexOf(c[3] & 0x0f),
        windUD: (c[2] & 0xc0) === 0x40 ? 0 : [0, 16, 32, 48].indexOf(c[3] & 0xf0) + 1,
        windLR: (c[12] & 0x03) === 1 ? 0 : [0, 1, 2, 3, 4, 5, 6].indexOf(c[11] & 0x1f) + 1,
        entrust: (c[12] & 0x0c) === 4,
        coolHotJudge: (c[8] & 0x08) === 0,
        modelNr,
        modelNrRaw,
        vacant: (c[10] & 1) !== 0,
        selfClean: (modelNr === 1 || modelNr === 2) ? (c[15] & 1) !== 0 : false,
        runEnergyKwh: energy,
        outdoorTemp: outdoor,
        indoorTemp: indoor,
        compressorRunning: (c[9] & 0x02) !== 0,
        // Abtauen beim Heizen (Status-Bit 0x01, wie in der App seit 0.5.70; am Gerät bestätigt 28.11.2026).
        defrosting: (c[2] & 0x03) === 1 && (c[9] & 0x01) !== 0 &&
            (mode === 'HEAT' || (mode === 'AUTO' && (c[8] & 0x08) === 0)),
    };
}

function commandBlock(s, keepFan) {
    const b = emptyBlock();
    b[2] |= (s.power ? 3 : 2) | MODES[s.mode][0];
    // Ohne Lüfterbits behält die Anlage ihren Lüfter – und damit ECONOMY von der Fernbedienung (Test 29.11.2026).
    if (!keepFan) b[3] |= CMD_AIRFLOW[s.airFlow];
    const ud = CMD_WIND_UD[s.windUD]; if (ud) { b[2] |= ud[0]; b[3] |= ud[1]; }
    const lr = CMD_WIND_LR[s.windLR]; if (lr) { b[12] |= lr[0]; b[11] |= lr[1]; }
    b[4] |= Math.trunc(s.presetTemp / 0.5) + 128;
    b[12] |= s.entrust ? 12 : 8;
    if (!s.coolHotJudge) b[8] |= 8;
    if (s.modelNr === 1 && s.vacant) b[10] |= 1;
    if (s.modelNr === 1 || s.modelNr === 2) b[12] |= s.selfClean ? 144 : 128;
    return b;
}

function receiveBlock(s) {
    const b = emptyBlock();
    if (s.power) b[2] |= 1;
    b[2] |= MODES[s.mode][1];
    b[3] |= RCV_AIRFLOW[s.airFlow];
    if (s.windUD === 0) b[2] |= 64; else if (s.windUD >= 2 && s.windUD <= 4) b[3] |= (s.windUD - 1) * 16;
    if (s.windLR === 0) b[12] |= 1; else if (s.windLR >= 1 && s.windLR <= 7) b[11] |= s.windLR - 1;
    b[4] |= Math.trunc(s.presetTemp / 0.5);
    if (s.entrust) b[12] |= 4;
    if (!s.coolHotJudge) b[8] |= 8;
    b[0] |= s.modelNrRaw;
    if (s.modelNr === 1 && s.vacant) b[10] |= 1;
    if (s.modelNr === 1 || s.modelNr === 2) b[12] |= s.selfClean ? 144 : 128;
    return b;
}

function encodeStat(s, keepFan = false) {
    if (!MODES[s.mode]) throw new Error('Unbekannter Betriebsmodus der Anlage');
    if (!(s.airFlow >= 0 && s.airFlow < CMD_AIRFLOW.length)) throw new Error(`Unbekannte Lüfterstufe ${s.airFlow}`);
    const bytes = withCrc(commandBlock(s, keepFan).concat(NO_SEGMENTS)).concat(withCrc(receiveBlock(s).concat(NO_SEGMENTS)));
    return Buffer.from(bytes).toString('base64');
}

const modelHasVaneLR = raw => [0, 1, 2, 3].includes(raw);

// ---------------------------------------------------------------------------------------------
// Hilfsfunktionen für Datenpunkte
// ---------------------------------------------------------------------------------------------

const pad = n => String(n).padStart(2, '0');
const dayKey = d => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const hourKey = d => `${dayKey(d)}T${pad(d.getHours())}`;
const round = v => Math.round(v * 1000) / 1000;

async function ensureJsonState(id, name, initial) {
    if (!(await existsStateAsync(id))) {
        await createStateAsync(id, JSON.stringify(initial), { name, type: 'string', role: 'json', read: true, write: true });
    }
}

async function readJson(id) {
    const state = await getStateAsync(id);
    if (!state || !state.val) return null;
    try { return JSON.parse(state.val); } catch (e) { return null; }
}

async function units() {
    await ensureJsonState(ENERGY_CONFIG_ID, 'KlimaPilot – Anlagen und Strompreis (wird von KlimaPilot geschrieben)', { units: [] });
    const config = await readJson(ENERGY_CONFIG_ID) || {};
    return (config.units || []).filter(u => u.airconId && u.host);
}

// ---------------------------------------------------------------------------------------------
// 1. Energieaufzeichnung
// ---------------------------------------------------------------------------------------------

// Aufräumen: Datenpunkt der wieder entfernten Heiz-Korrektur-Lernfunktion (0.5.53–0.5.55).
try { if (existsObject('0_userdata.0.KlimaPilot.heatOffset')) deleteState('0_userdata.0.KlimaPilot.heatOffset'); } catch (e) { /* nichts zu tun */ }

async function pollEnergy(unit) {
    const id = `${ENERGY_ROOT}.units.${unit.airconId}`;
    await ensureJsonState(id, `KlimaPilot Energie ${unit.name || unit.airconId}`, {});
    const data = Object.assign({ hourly: {}, daily: {}, totalKwh: 0 }, await readJson(id) || {});
    data.airconId = unit.airconId;
    data.name = unit.name || data.name || '';
    data.room = unit.room || data.room || '';
    const now = new Date();
    try {
        const contents = await serial(unit, () => readStat(unit));
        const stat = decodeStat(contents.airconStat);
        roomObserve(unit, stat, now);
        eventObserve(unit, stat, now);
        try { await roomSensorObserve(unit, stat, now); } catch (e) { log(`KlimaPilot Raumthermometer: ${e.message}`, 'warn'); }
        const value = stat.runEnergyKwh;
        if (value === null) throw new Error('Anlage meldet keinen Energiezähler');
        // Betriebszeit (Betriebstage für die Filter-Erinnerung in der App) und Außentemperatur (Mittel je Stunde und Tag).
        if (stat.power) {
            data.runMinutes = (data.runMinutes || 0) + POLL_MINUTES;
            // Betriebstage: jeder Kalendertag, an dem die Anlage mindestens einmal lief, zählt einmal.
            if (data.lastRunDay !== dayKey(now)) {
                data.runDays = (data.runDays || 0) + 1;
                data.lastRunDay = dayKey(now);
            }
        }
        if (typeof stat.outdoorTemp === 'number') averageInto(data, 'outdoor', stat.outdoorTemp, now);
        // Raumtemperatur für den Temperaturverlauf (seit 0.5.80): der in der App angezeigte Wert, also
        // Fühler minus gelernte Abweichung. Ohne gelernte Abweichung wird nichts aufgezeichnet.
        const indoor = roomShownTemp(unit.airconId, now.getTime());
        if (indoor !== null) averageInto(data, 'indoor', indoor, now);
        // Laufzeit seit dem letzten Zählerschritt, als Anzahl eingeschalteter Ablesungen je Stunde.
        const slots = data.pendingSlots && typeof data.pendingSlots === 'object' ? data.pendingSlots : {};
        // Neuer Lauf: Laufzeit des vorigen Laufs gehört zu keinem kommenden Schritt mehr.
        if (typeof data.lastRunKwh === 'number' && value < data.lastRunKwh) for (const key of Object.keys(slots)) delete slots[key];
        if (stat.power) slots[hourKey(now)] = (slots[hourKey(now)] || 0) + 1;
        if (typeof data.lastRunKwh === 'number') {
            // Fällt der Zähler, hat ein neuer Lauf begonnen: dann zählt der neue Wert ganz.
            const delta = value >= data.lastRunKwh ? value - data.lastRunKwh : value;
            if (delta > 0) {
                book(data, delta, slots, now);
                for (const key of Object.keys(slots)) delete slots[key];
            }
        } else {
            // Erste Ablesung: Ausgangswert merken. Was davor verbraucht wurde, ist zeitlich nicht zuzuordnen.
            data.recordingSince = now.toISOString();
        }
        // Nur die jüngste Laufzeit behalten, damit ein Schritt nicht über Tage verschmiert wird.
        const keys = Object.keys(slots).sort();
        let total = keys.reduce((sum, key) => sum + slots[key], 0);
        for (const key of keys) {
            if (total <= SPREAD_MAX_SLOTS) break;
            const drop = Math.min(slots[key], total - SPREAD_MAX_SLOTS);
            slots[key] -= drop; total -= drop;
            if (slots[key] <= 0) delete slots[key];
        }
        data.pendingSlots = slots;
        data.lastRunKwh = value;
        data.lastPollAt = now.toISOString();
        delete data.lastError;
        await diagReach(unit, true);
    } catch (e) {
        if (e.empty) {
            // Leere Antwort (033/222, einige Male am Tag): Die Anlage ist erreichbar, liefert nur diesmal nichts.
            // Kein Ausfall – die nächste Abfrage in 5 min holt den Stand.
            await diagReach(unit, true);
        } else {
            data.lastError = `${now.toISOString()} ${e.message}`;
            await diagReach(unit, !!e.refused, e.message);
        }
    }
    const oldest = hourKey(new Date(now.getTime() - HOURLY_DAYS * 24 * 3600 * 1000));
    for (const key of Object.keys(data.hourly)) if (key < oldest) delete data.hourly[key];
    for (const map of ['outdoorHourly', 'indoorHourly']) if (data[map]) for (const key of Object.keys(data[map])) if (key < oldest) delete data[map][key];
    await setStateAsync(id, JSON.stringify(data), true);
}

const round1 = value => Math.round(value * 10) / 10;

/**
 * Mittelwert je Stunde (`<name>Hourly`) und Tag (`<name>Daily`). Die Stunde wird aus Summe und Anzahl der
 * Abfragen gerechnet, nicht aus dem gerundeten Mittel: Bis 0.5.133 ging dabei jede kleine Änderung beim
 * Runden verloren, das Tagesmittel blieb auf dem Stand vom frühen Morgen stehen.
 */
function averageInto(data, name, value, now) {
    const hourly = data[`${name}Hourly`] = data[`${name}Hourly`] || {};
    const counts = data[`${name}HourlyN`] || {}, sums = data[`${name}HourlySum`] || {};
    const key = hourKey(now);
    const n = counts[key] || 0;
    // Ohne gespeicherte Summe (Stunde noch vom alten Skript begonnen) zählt das bisherige Mittel.
    const sum = (typeof sums[key] === 'number' ? sums[key] : (hourly[key] || 0) * n) + value;
    hourly[key] = round1(sum / (n + 1));
    // Summe und Anzahl werden nur für die laufende Stunde gebraucht.
    data[`${name}HourlyN`] = { [key]: n + 1 };
    data[`${name}HourlySum`] = { [key]: Math.round(sum * 1000) / 1000 };
    delete data[`${name}DailyN`];
    dailyFromHourly(data, name, now);
}

/**
 * Tagesmittel = Mittel der Stundenwerte, für jeden Tag, dessen Stundenwerte noch vollständig da sind. Das
 * berichtigt auch die falschen Tageswerte bis 0.5.133; ältere Tage bleiben unverändert.
 */
function dailyFromHourly(data, name, now) {
    const partial = dayKey(new Date(now.getTime() - HOURLY_DAYS * 24 * 3600 * 1000)); // wird gerade stundenweise gelöscht
    const days = {};
    for (const [hour, value] of Object.entries(data[`${name}Hourly`])) {
        const day = hour.slice(0, 10);
        if (day > partial && typeof value === 'number') (days[day] = days[day] || []).push(value);
    }
    const daily = data[`${name}Daily`] = data[`${name}Daily`] || {};
    for (const [day, values] of Object.entries(days)) daily[day] = round1(values.reduce((a, b) => a + b, 0) / values.length);
}

/** Verteilt einen Zählerschritt anteilig auf die Stunden, in denen die Anlage lief. */
function book(data, delta, slots, now) {
    const entries = Object.entries(slots).filter(([, count]) => count > 0);
    const total = entries.reduce((sum, [, count]) => sum + count, 0);
    const parts = total > 0 ? entries.map(([hour, count]) => [hour, delta * count / total]) : [[hourKey(now), delta]];
    for (const [hour, kwh] of parts) {
        const day = hour.slice(0, 10);
        data.hourly[hour] = round((data.hourly[hour] || 0) + kwh);
        data.daily[day] = round((data.daily[day] || 0) + kwh);
    }
    data.totalKwh = round((data.totalKwh || 0) + delta);
}

let energyRunning = false;
async function pollAllEnergy() {
    if (energyRunning) return;
    energyRunning = true;
    try {
        for (const unit of await units()) await pollEnergy(unit);
        await roomPublish();
    } catch (e) {
        log(`KlimaPilot Energie: ${e.message}`, 'warn');
    } finally {
        energyRunning = false;
    }
}

// ---------------------------------------------------------------------------------------------
// 5. Ereignisprotokoll (immer aktiv, 48 h)
// ---------------------------------------------------------------------------------------------

let eventsQueue = Promise.resolve();
const lastSeen = {};  // airconId → { stat, at } der letzten Abfrage
const foreignChange = {}; // airconId → letzte Änderung von Hand { from, at (zwischen diesen Abfragen), power }
const ownWrite = {};  // airconId → Zeitpunkt, zu dem das Skript zuletzt geschaltet hat

/** Hängt einen Eintrag an; Schreibvorgänge laufen nacheinander, damit keiner verloren geht. */
function eventLog(subject, text) {
    eventsQueue = eventsQueue.then(async () => {
        // Abschaltbar in KlimaPilot (Diagnose → Ereignisprotokoll), gespeichert in der Diagnose-Konfiguration.
        const diag = existsObject(DIAG_CONFIG_ID) ? (await readJson(DIAG_CONFIG_ID) || {}) : {};
        if (diag.events === false) return;
        await ensureJsonState(EVENTS_ID, 'KlimaPilot – Ereignisprotokoll des Skripts (48 h)', { entries: [] });
        const data = await readJson(EVENTS_ID) || {};
        const oldest = Date.now() - EVENTS_KEEP_MS;
        const entries = (Array.isArray(data.entries) ? data.entries : []).filter(e => Date.parse(e.at) >= oldest);
        entries.push({ at: new Date().toISOString(), subject: subject || '', text });
        await setStateAsync(EVENTS_ID, JSON.stringify({ entries: entries.slice(-EVENTS_MAX) }), true);
    }).catch(e => log(`KlimaPilot Ereignisprotokoll: ${e.message}`, 'warn'));
    return eventsQueue;
}

const MODE_LABEL = { HEAT: 'Heizen', COOL: 'Kühlen', DRY: 'Trocknen', FAN: 'Lüfter', AUTO: 'Auto' };
const FAN_LABEL = ['Auto', 'Leise', 'Niedrig', 'Mittel', 'Hoch'];
const fmtTemp = v => typeof v === 'number' ? v.toFixed(1).replace('.', ',') : '?';

/** Lesbarer Unterschied der einstellbaren Werte, z. B. „Soll 20,5 → 21,0 °C, Lüfter Auto → Hoch“. */
function statDiff(a, b) {
    const parts = [];
    if (a.power !== b.power) parts.push(b.power ? 'eingeschaltet' : 'ausgeschaltet');
    if (a.mode !== b.mode) parts.push(`Modus ${MODE_LABEL[a.mode] || a.mode} → ${MODE_LABEL[b.mode] || b.mode}`);
    if (a.presetTemp !== b.presetTemp) parts.push(`Soll ${fmtTemp(a.presetTemp)} → ${fmtTemp(b.presetTemp)} °C`);
    if (a.airFlow !== b.airFlow) parts.push(`Lüfter ${FAN_LABEL[a.airFlow] || a.airFlow} → ${FAN_LABEL[b.airFlow] || b.airFlow}`);
    if (a.windUD !== b.windUD) parts.push(`Lamelle oben/unten ${a.windUD} → ${b.windUD}`);
    if (a.windLR !== b.windLR) parts.push(`Lamelle links/rechts ${a.windLR} → ${b.windLR}`);
    if (a.entrust !== b.entrust) parts.push(`3D-Auto ${b.entrust ? 'an' : 'aus'}`);
    return parts.join(', ');
}

/** Vergleicht mit der vorigen Abfrage und protokolliert Änderungen samt möglicher Quelle. */
function eventObserve(unit, stat, now) {
    const id = unit.airconId;
    const prev = lastSeen[id];
    lastSeen[id] = { stat, at: now.getTime() };
    if (!prev) return;
    const diff = statDiff(prev.stat, stat);
    if (!diff) return;
    const byScript = ownWrite[id] && ownWrite[id] > prev.at;
    if (!byScript) foreignChange[id] = { from: prev.at, at: now.getTime(), power: prev.stat.power !== stat.power };
    eventLog(unit.name || id, byScript
        ? `geändert seit ${new Date(prev.at).toTimeString().slice(0, 5)} (das Skript hat dazwischen geschaltet): ${diff}`
        : `geändert seit ${new Date(prev.at).toTimeString().slice(0, 5)} – nicht vom Skript (Handy, Fernbedienung oder anderes Gerät): ${diff}`);
}

// ---------------------------------------------------------------------------------------------
// 3. Diagnose (in KlimaPilot unter Einstellungen → Diagnose ein- und ausschaltbar)
// ---------------------------------------------------------------------------------------------
// Bei eingeschalteter Diagnose wertet das Skript bei jeder 5-min-Abfrage aus, ob die Anlagen lokal erreichbar sind,
// und schreibt jeden Wechsel (nicht erreichbar / wieder erreichbar, mit Dauer und Fehler) ins Protokoll.

const reach = {}; // airconId → { ok, since, error }

async function diagEnabled() {
    await ensureJsonState(DIAG_CONFIG_ID, 'KlimaPilot – Diagnose an/aus (wird von KlimaPilot geschrieben)', { enabled: false });
    const config = await readJson(DIAG_CONFIG_ID) || {};
    return config.enabled === true;
}

async function diagLog(subject, event, detail) {
    await ensureJsonState(DIAG_LOG_ID, 'KlimaPilot – Diagnoseprotokoll', { entries: [] });
    const logData = await readJson(DIAG_LOG_ID) || {};
    const oldest = Date.now() - DIAG_KEEP_DAYS * 24 * 3600 * 1000;
    const entries = (Array.isArray(logData.entries) ? logData.entries : []).filter(e => Date.parse(e.at) >= oldest);
    // Gleicher Eintrag binnen 3 min (z. B. Energieablesung und Minutenprüfung oder Neustart-Überlappung)
    // nur einmal aufnehmen.
    const recent = entries.slice(-10).some(e => e.source === 'ioBroker' && e.subject === subject && e.event === event &&
        (e.detail || '') === (detail || '') && Date.now() - Date.parse(e.at) < 3 * 60000);
    if (recent) return;
    entries.push({ at: new Date().toISOString(), source: 'ioBroker', subject, event, detail: detail || '' });
    await setStateAsync(DIAG_LOG_ID, JSON.stringify({ entries: entries.slice(-DIAG_MAX_ENTRIES) }), true);
}

const minutesSince = since => Math.max(1, Math.round((Date.now() - since) / 60000));

/**
 * Merkt sich die Erreichbarkeit einer Anlage und protokolliert Ausfälle, wenn die Diagnose an ist.
 * Erst ab DIAG_MIN_OUTAGE_MS Dauer wird ein Ausfall eingetragen (die stündlichen Neustarts des
 * WLAN-Moduls dauern rund 1 min und gehören nicht ins Protokoll); das Ende nur, wenn der Ausfall
 * eingetragen wurde.
 */
const DIAG_MIN_OUTAGE_MS = 3 * 60000;
async function diagReach(unit, ok, error) {
    const previous = reach[unit.airconId];
    const now = Date.now();
    if (ok) {
        reach[unit.airconId] = { ok: true, since: now };
        if (!previous || previous.ok || !previous.logged) return;
        await diagWrite(unit, 'wieder erreichbar', `nach ${minutesSince(previous.since)} min`);
        return;
    }
    const down = previous && !previous.ok ? previous : { ok: false, since: now, logged: false };
    down.error = error;
    reach[unit.airconId] = down;
    if (down.logged || now - down.since < DIAG_MIN_OUTAGE_MS) return;
    down.logged = true;
    const since = new Date(down.since).toLocaleTimeString('de-DE', { hour: '2-digit', minute: '2-digit' });
    await diagWrite(unit, 'nicht erreichbar', `seit ${since} – ${error || ''}`);
}

async function diagWrite(unit, event, detail) {
    try {
        if (await diagEnabled()) await diagLog(unit.name || unit.airconId, event, detail);
    } catch (e) {
        log(`KlimaPilot Diagnose: ${e.message}`, 'warn');
    }
}

let diagWasEnabled = null;
let watching = false;
async function watchDiagnostics() {
    if (watching) return; // Start- und Minutenaufruf dürfen sich nicht überschneiden.
    watching = true;
    try {
        const enabled = await diagEnabled();
        if (diagWasEnabled !== null && enabled !== diagWasEnabled) {
            await diagLog('ioBroker-Skript', enabled ? 'Diagnose eingeschaltet' : 'Diagnose ausgeschaltet');
            if (enabled) for (const key of Object.keys(reach)) delete reach[key]; // Ausgangslage neu erfassen
        } else if (diagWasEnabled === null && enabled) {
            await diagLog('ioBroker-Skript', 'Skript gestartet');
        }
        diagWasEnabled = enabled;
    } catch (e) {
        log(`KlimaPilot Diagnose: ${e.message}`, 'warn');
    } finally {
        watching = false;
    }
}

// ---------------------------------------------------------------------------------------------
// 4. Raumtemperatur lernen
// ---------------------------------------------------------------------------------------------
// Die App schreibt einen Thermometerwert nach roomTemp.input. Das Skript speichert ihn mit dem
// Zustand der Anlage in roomTemp.samples und lernt je Anlage, wie weit der Fühler vom Raum abweicht:
// Ridge-Regression über standardisierte Merkmale, Stärke der Glättung per Kreuzprüfung gewählt.
// Das Modell gilt nur, wenn es in der Kreuzprüfung besser trifft als der einfache Mittelwert.
// Ergebnis (aktuelle Abweichung je Anlage) steht in roomTemp.model; die App zieht sie vom Fühler ab.

const ROOM_ROOT = '0_userdata.0.KlimaPilot.roomTemp';
const ROOM_INPUT_ID = `${ROOM_ROOT}.input`;
const ROOM_SAMPLES_ID = `${ROOM_ROOT}.samples`;
const ROOM_MODEL_ID = `${ROOM_ROOT}.model`;
const ROOM_TRACK_ID = `${ROOM_ROOT}.track`;
// Messwerte verfallen nie mit der Zeit. Nur wenn eine Lage (z. B. „Heizen, Pause lang“) mehr als
// ROOM_MAX_PER_SCENARIO Werte hat, ersetzt ein neuer Wert den ältesten derselben Lage – so verdrängen
// Sommerwerte (Kühlen) nie die Winterwerte (Heizen) und umgekehrt. Seit 0.5.123 tragen auch die Aus-Lagen
// den zuletzt eingestellten Modus („Aus (nach Heizen)“), und Heizen und Kühlen haben je ein eigenes Modell
// (roomSeason): Der Fühler verhält sich beim Kühlen anders, ein gemeinsames Modell würde beide verwässern.
const ROOM_MAX_PER_SCENARIO = 100;
const ROOM_MIN_MEAN = 3;    // ab 3 Messwerten: Mittelwert
const ROOM_MIN_MODEL = 8;   // ab 8 Messwerten: Modell, wenn es in der Kreuzprüfung besser trifft
// other/otherOff seit 0.5.77: eine andere Anlage am gemeinsamen Außengerät fordert an (Multisplit) – wärmt das
// eigene Innengerät mit, besonders wenn es selbst aus ist. Ältere Messwerte haben die Merkmale nicht (zählen als 0).
const ROOM_THAW_MS = 10 * 60000; // Abtauen + Nachlauf, in dem der Fühler nicht zählt
// onFresh seit 0.5.128: Anlage seit kurzem eingeschaltet (Fühler oben wird schneller warm als der Raum).
// Ausgewertet an den echten Lerndaten vom 13.12.2026 (Export „Lerndaten teilen“): Fehler gegen frische
// Shelly-Werte −0,03 bis −0,04 °C. Alte Werte ohne das Merkmal: aus ctx.powerMin nachgerechnet (roomSampleFeatures).
const ROOM_FEATURES = ['on', 'heat', 'comp', 'runFresh', 'restFresh', 'offFresh', 'trend', 'outdoor', 'fan', 'setDiff', 'other', 'otherOff', 'onFresh'];
/**
 * Neuere Messwerte zählen mehr (seit 0.5.128): Gewicht halbiert sich je ROOM_RECENCY_HALF_LIFE_MS Abstand zum
 * NEUESTEN Messwert der Jahreszeit (nicht zu „jetzt“) – fällt der Shelly aus oder ruht das Modell über den
 * Sommer, bleibt das zuletzt Gelernte voll wirksam, und nichts wird gelöscht. Grund: In den Lerndaten driftet die
 * Abweichung über Tage (das alte Modell lag am Folgetag im Mittel +0,2 °C daneben); mit 1 Tag Halbwertszeit fiel
 * der Fehler gegen frische Shelly-Werte von 0,38/0,54 auf 0,33/0,45 °C (Schlafzimmer/Büro, Nachrechnung 13.12.).
 */
const ROOM_RECENCY_HALF_LIFE_MS = 86400000;
const ROOM_RECENCY_MIN_WEIGHT = 0.01;

/** Merkmale eines gespeicherten Werts, um neuere Merkmale ergänzt, die sich aus dem Rohzustand nachrechnen lassen. */
function roomSampleFeatures(s) {
    if (s.f.onFresh !== undefined) return s.f;
    const pm = s.ctx && typeof s.ctx.powerMin === 'number' ? s.ctx.powerMin : null;
    return Object.assign({}, s.f, { onFresh: Number(s.f.on) && pm !== null ? Math.exp(-pm / 240) : 0 });
}
const ROOM_LAMBDAS = [0.3, 1, 3, 10, 30];
/**
 * Zusatzmerkmale (seit 0.5.120), alle aus den gespeicherten Merkmalen `f` berechnet – gelten damit auch
 * für alle alten Messwerte. Sie werden nicht einfach eingeschaltet: Das Skript nimmt ein Zusatzmerkmal nur,
 * wenn es in der Kreuzprüfung mit den echten Messwerten der Anlage um mindestens ROOM_EXTRA_GAIN °C
 * besser trifft (schrittweise Auswahl). Ohne Gewinn bleibt das Modell wie bisher.
 */
const ROOM_EXTRA_FEATURES = {
    fanRest: f => (Number(f.fan) || 0) * (Number(f.on) || 0) * (1 - (Number(f.comp) || 0)),   // Lüfter × Pause
    trendRun: f => (Number(f.trend) || 0) * (Number(f.comp) || 0),                          // Fühlertrend, während der Raum anfordert
    trendRest: f => (Number(f.trend) || 0) * (Number(f.on) || 0) * (1 - (Number(f.comp) || 0)), // Fühlertrend in der Pause
    outdoorOn: f => (Number(f.outdoor) || 0) * (Number(f.on) || 0),                         // Außentemperatur wirkt im Betrieb anders
    // Seit 0.5.128: Fühler minus sein Mittel der letzten 60 min – glättet das Springen mit Verdichter an/aus.
    // In der Nachrechnung half das im Büro deutlich (0,46 → 0,38 °C), im Schlafzimmer nicht; die Kreuzprüfung
    // entscheidet je Anlage. Ältere Werte haben es nicht (zählen als 0), dank Gewichtung nach Aktualität unschädlich.
    smooth: f => Number(f.dev60) || 0,
};
const ROOM_EXTRA_GAIN = 0.02;
const ROOM_EXTRA_RECHECK_MS = 6 * 3600 * 1000; // Auswahl höchstens alle 6 h neu (Rechenzeit), sonst die gemerkte
const roomExtraChoice = {}; // "airconId|heat" bzw. "airconId|cool" → { extras, at, n }
const roomVector = (f, extras) => ROOM_FEATURES.map(name => Number(f[name]) || 0).concat((extras || []).map(name => ROOM_EXTRA_FEATURES[name](f)));
const MODE_NAMES = { HEAT: 'Heizen', COOL: 'Kühlen', DRY: 'Trocknen', FAN: 'Lüfter', AUTO: 'Auto' };
const SEASON_NAMES = { heat: 'Heizen', cool: 'Kühlen' };
// Auto/Lüfter (und alte Werte ohne Modus) ordnet die Außentemperatur zu: ab 18 °C Kühlen, sonst Heizen.
const ROOM_COOL_OUTDOOR = 18;

/**
 * Lernmodell eines Zustands (seit 0.5.123): „cool“ bei Kühlen/Trocknen, „heat“ bei Heizen, sonst nach
 * Außentemperatur. Gilt auch bei ausgeschalteter Anlage – sie behält den eingestellten Modus.
 */
function roomSeasonOf(mode, outdoor) {
    if (mode === 'COOL' || mode === 'DRY') return 'cool';
    if (mode === 'HEAT') return 'heat';
    return typeof outdoor === 'number' && outdoor >= ROOM_COOL_OUTDOOR ? 'cool' : 'heat';
}

/** Lernmodell eines gespeicherten Messwerts – aus dem Rohzustand `ctx` (seit 0.5.77), sonst aus den Merkmalen. */
function roomSampleSeason(s) {
    const ctx = s && s.ctx;
    const mode = ctx && ctx.mode ? ctx.mode : (s && s.f && Number(s.f.heat) ? 'HEAT' : null);
    const outdoor = ctx && typeof ctx.outdoor === 'number' ? ctx.outdoor : (s && s.f && typeof s.f.outdoor === 'number' ? s.f.outdoor : null);
    return roomSeasonOf(mode, outdoor);
}

const roomTrackSeason = tr => tr && tr.stat ? roomSeasonOf(tr.stat.mode, tr.stat.outdoorTemp) : 'heat';

const roomTrack = {};   // airconId → { power, comp, powerSince, compSince, raws, raw, stat, at }
const roomFits = {};    // airconId → { heat, cool } gelernte Modelle
const roomResults = {}; // airconId → Ergebnis der letzten Eingabe
let roomTrackLoaded = false;

const clamp = (v, lo, hi) => Math.min(hi, Math.max(lo, v));
const roomMinutes = (since, t) => since == null ? 240 : Math.min(240, Math.max(0, (t - since) / 60000));

/** Merkt sich je Minute (bzw. 5 min ohne Diagnose) den Zustand; Wechsel von Ein/Aus und Verdichter mit Zeitpunkt. */
function roomObserve(unit, stat, now) {
    if (typeof stat.indoorTemp !== 'number') return;
    const t = now.getTime();
    const tr = roomTrack[unit.airconId] = roomTrack[unit.airconId] || { raws: [] };
    const comp = !!(stat.power && stat.compressorRunning);
    let changed = false;
    // Unbekannter Vorzustand (erster Lauf): Dauer unbekannt, gilt als „lange“.
    if (tr.power !== stat.power) { tr.powerSince = tr.power === undefined ? null : t; tr.power = stat.power; changed = true; }
    if (tr.comp !== comp) { tr.compSince = tr.comp === undefined ? null : t; tr.comp = comp; changed = true; }
    tr.raws = (tr.raws || []).filter(([at]) => t - at <= 60 * 60000); // 60 min für dev60 (seit 0.5.128, vorher 20)
    // Abtauen und die 10 min danach ausklammern: der Fühler springt dabei, das ist keine Raumtemperatur.
    // Angezeigt und gelernt wird mit dem letzten Fühlerwert davor; Messwerte werden in der Zeit abgelehnt.
    if (stat.defrosting) tr.defrostAt = t;
    tr.thawing = !!tr.defrostAt && t - tr.defrostAt <= ROOM_THAW_MS;
    if (!tr.thawing || typeof tr.raw !== 'number') {
        tr.raws.push([t, stat.indoorTemp]);
        tr.raw = stat.indoorTemp;
    }
    tr.stat = { power: stat.power, mode: stat.mode, airFlow: stat.airFlow, presetTemp: stat.presetTemp, outdoorTemp: stat.outdoorTemp };
    tr.at = t;
    roomLearned(unit.airconId, t); // vor dem Lernen aus dieser Abfrage, damit die Treffsicherheit ehrlich bleibt
    if (changed) roomSaveTrack();
}

function roomSaveTrack() {
    const data = {};
    for (const [id, tr] of Object.entries(roomTrack)) data[id] = { power: tr.power, comp: tr.comp, powerSince: tr.powerSince, compSince: tr.compSince };
    ensureJsonState(ROOM_TRACK_ID, 'KlimaPilot – Raumtemperatur: Zustandswechsel (intern)', {})
        .then(() => setStateAsync(ROOM_TRACK_ID, JSON.stringify(data), true))
        .catch(e => log(`KlimaPilot Raumtemperatur: ${e.message}`, 'warn'));
}

async function roomLoadTrack() {
    if (roomTrackLoaded) return;
    roomTrackLoaded = true;
    await ensureJsonState(ROOM_TRACK_ID, 'KlimaPilot – Raumtemperatur: Zustandswechsel (intern)', {});
    const data = await readJson(ROOM_TRACK_ID) || {};
    for (const [id, saved] of Object.entries(data)) {
        if (!roomTrack[id]) roomTrack[id] = Object.assign({ raws: [] }, saved);
    }
}

/** Fordert gerade eine andere Anlage Wärme/Kälte an (Statusbit, aktuelle Abfrage)? */
function roomOtherActive(tr, t) {
    return Object.values(roomTrack).some(o => o !== tr && o.stat && o.stat.power && o.comp && t - o.at <= 10 * 60000) ? 1 : 0;
}

/**
 * Rohzustand zum Messwert (seit 0.5.77): eigene Anlage und alle anderen. Damit lassen sich später neue
 * Merkmale auch für alte Messwerte berechnen – eingetragene Werte bleiben so dauerhaft nutzbar.
 */
function roomContext(tr, t) {
    const s = tr.stat;
    const others = {};
    for (const [id, o] of Object.entries(roomTrack)) {
        if (o === tr || !o.stat || t - o.at > 10 * 60000) continue;
        others[id] = { power: !!o.stat.power, mode: o.stat.mode, comp: !!o.comp, raw: o.raw };
    }
    return {
        power: !!s.power, mode: s.mode, preset: s.presetTemp, fan: s.airFlow, outdoor: s.outdoorTemp,
        comp: !!tr.comp, compMin: Math.round(roomMinutes(tr.compSince, t)), powerMin: Math.round(roomMinutes(tr.powerSince, t)),
        others,
    };
}

function roomFeatures(tr, t) {
    const s = tr.stat;
    const on = s.power ? 1 : 0;
    const comp = tr.comp ? 1 : 0;
    const other = roomOtherActive(tr, t);
    const old = tr.raws.find(([at]) => t - at <= 12 * 60000) || tr.raws[0];
    return {
        on,
        heat: on && s.mode === 'HEAT' ? 1 : 0,
        comp,
        runFresh: comp ? Math.exp(-roomMinutes(tr.compSince, t) / 15) : 0,      // 1 = Verdichter gerade gestartet
        restFresh: on && !comp ? Math.exp(-roomMinutes(tr.compSince, t) / 15) : 0, // 1 = Verdichter gerade gestoppt
        offFresh: !on ? Math.exp(-roomMinutes(tr.powerSince, t) / 30) : 0,        // 1 = Anlage gerade ausgeschaltet
        trend: old ? clamp(tr.raw - old[1], -3, 3) : 0,                            // Fühleränderung der letzten ~10 min
        outdoor: typeof s.outdoorTemp === 'number' ? s.outdoorTemp : 5,
        fan: on ? (s.airFlow > 0 ? s.airFlow : 2) : 0,                             // Auto zählt als mittlere Stufe
        setDiff: on && typeof s.presetTemp === 'number' ? clamp(s.presetTemp - tr.raw, -10, 10) : 0,
        other,
        otherOff: !on && other ? 1 : 0,
        onFresh: on ? Math.exp(-roomMinutes(tr.powerSince, t) / 240) : 0,          // 1 = gerade eingeschaltet (seit 0.5.128)
        dev60: roomDev60(tr, t),
    };
}

/** Fühler minus Mittel der letzten 60 min (mind. 3 Werte über ≥ 30 min, sonst 0) – seit 0.5.128. */
function roomDev60(tr, t) {
    const recent = (tr.raws || []).filter(([at]) => t - at <= 60 * 60000);
    if (recent.length < 3 || t - recent[0][0] < 30 * 60000) return 0;
    return Math.round(clamp(tr.raw - recent.reduce((a, [, v]) => a + v, 0) / recent.length, -3, 3) * 100) / 100;
}

/**
 * „aktiv“ = dieser Raum fordert Wärme/Kälte an (Statusbit je Innengerät). Am gemeinsamen
 * Außengerät kann der Verdichter auch für den anderen Raum laufen, daher nicht „Verdichter“.
 */
/** Alte Lage-Namen umbenennen: bis 0.5.74 „Verdichter …“, bis 0.5.122 Aus-Lagen ohne Modus. */
function roomScenarioRename(label, sample) {
    const renamed = label.replace(', Verdichter startet', ', aktiv seit kurzem').replace(', Verdichter läuft', ', aktiv länger');
    if (renamed === 'Aus' || renamed === 'Aus, kürzlich abgeschaltet') return `${renamed} (nach ${SEASON_NAMES[roomSampleSeason(sample)]})`;
    return renamed;
}

function roomScenario(tr, t) {
    const s = tr.stat;
    if (!s.power) return `${roomMinutes(tr.powerSince, t) < 30 ? 'Aus, kürzlich abgeschaltet' : 'Aus'} (nach ${SEASON_NAMES[roomTrackSeason(tr)]})`;
    const mode = MODE_NAMES[s.mode] || 'An';
    if (s.mode === 'FAN') return mode;
    if (tr.comp) return `${mode}, aktiv ${roomMinutes(tr.compSince, t) < 10 ? 'seit kurzem' : 'länger'}`;
    return `${mode}, Pause ${roomMinutes(tr.compSince, t) < 10 ? 'kurz' : 'lang'}`;
}

function roomScenarioList(tr) {
    const season = SEASON_NAMES[roomTrackSeason(tr)];
    const mode = tr && tr.stat && tr.stat.power && MODE_NAMES[tr.stat.mode] && tr.stat.mode !== 'FAN' ? MODE_NAMES[tr.stat.mode] : season;
    return [`Aus (nach ${season})`, `Aus, kürzlich abgeschaltet (nach ${season})`, `${mode}, aktiv seit kurzem`, `${mode}, aktiv länger`, `${mode}, Pause kurz`, `${mode}, Pause lang`];
}

/** Löst A·x = b (A symmetrisch positiv definit) per Gauß-Elimination mit Pivotsuche. */
function solve(A, b) {
    const n = b.length;
    const M = A.map((row, i) => [...row, b[i]]);
    for (let c = 0; c < n; c++) {
        let p = c;
        for (let r = c + 1; r < n; r++) if (Math.abs(M[r][c]) > Math.abs(M[p][c])) p = r;
        [M[c], M[p]] = [M[p], M[c]];
        const d = M[c][c] || 1e-9;
        for (let r = 0; r < n; r++) {
            if (r === c) continue;
            const f = M[r][c] / d;
            if (f) for (let k = c; k <= n; k++) M[r][k] -= f * M[c][k];
        }
    }
    return M.map((row, i) => row[n] / (row[i] || 1e-9));
}

/** Gewichtete Ridge-Regression (W fehlt = alle Gewichte 1). */
function ridgeFit(X, y, lambda, W) {
    const n = X.length, k = X[0].length;
    const w = W || Array(n).fill(1);
    const total = w.reduce((a, v) => a + v, 0) || 1;
    const mean = Array(k).fill(0), sd = Array(k).fill(0);
    X.forEach((x, r) => x.forEach((v, j) => { mean[j] += w[r] * v / total; }));
    X.forEach((x, r) => x.forEach((v, j) => { sd[j] += w[r] * (v - mean[j]) ** 2 / total; }));
    for (let j = 0; j < k; j++) sd[j] = Math.sqrt(sd[j]) > 1e-6 ? Math.sqrt(sd[j]) : 1;
    const ym = y.reduce((a, v, r) => a + w[r] * v, 0) / total;
    const Z = X.map(x => x.map((v, j) => (v - mean[j]) / sd[j]));
    const A = Array.from({ length: k }, (_, i) => Array.from({ length: k }, (_, j) => (i === j ? lambda : 0)));
    const b = Array(k).fill(0);
    Z.forEach((z, r) => {
        for (let i = 0; i < k; i++) {
            b[i] += w[r] * z[i] * (y[r] - ym);
            for (let j = 0; j < k; j++) A[i][j] += w[r] * z[i] * z[j];
        }
    });
    return { mean, sd, w: solve(A, b), ym };
}

const ridgePredict = (m, x) => m.ym + x.reduce((a, v, j) => a + m.w[j] * (v - m.mean[j]) / m.sd[j], 0);

/** Mittlerer (gewichteter) Fehler in der Kreuzprüfung (bis 60 Werte: jeder einzeln weggelassen, sonst 10 Teile). */
function crossValidate(X, y, lambda, W) {
    const n = y.length, folds = n <= 60 ? n : 10;
    const w = W || Array(n).fill(1);
    let errModel = 0, errMean = 0, total = 0;
    for (let f = 0; f < folds; f++) {
        const trainX = [], trainY = [], trainW = [], testI = [];
        for (let i = 0; i < n; i++) {
            if (i % folds === f) testI.push(i);
            else { trainX.push(X[i]); trainY.push(y[i]); trainW.push(w[i]); }
        }
        if (!testI.length || trainY.length < 2) continue;
        const m = lambda === null ? null : ridgeFit(trainX, trainY, lambda, trainW);
        const tw = trainW.reduce((a, v) => a + v, 0) || 1;
        const avg = trainY.reduce((a, v, r) => a + trainW[r] * v, 0) / tw;
        for (const i of testI) {
            if (m) errModel += w[i] * Math.abs(ridgePredict(m, X[i]) - y[i]);
            errMean += w[i] * Math.abs(avg - y[i]);
            total += w[i];
        }
    }
    total = total || 1;
    return { model: errModel / total, mean: errMean / total };
}

/**
 * Gewicht eines Messwerts (seit 0.5.110): eingetragene Werte 1. Shelly-Werte sind nur direkt nach
 * der Meldung genau – danach kann der Raum bis knapp an die Meldeschwelle (0,5 °C) abweichen, ohne dass
 * der Shelly meldet. Bis 10 min alt zählt ein Paar voll, danach 10 min / Alter, mindestens 0,2.
 */
function roomSampleWeight(s) {
    if (s.src !== 'shelly' || typeof s.age !== 'number') return 1;
    return Math.max(0.2, Math.min(1, 600000 / Math.max(s.age, 1)));
}

/** Lernt je Anlage ein Modell fürs Heizen und eins fürs Kühlen (seit 0.5.123), jeweils nur aus den passenden Werten. */
function roomFit(airconId, samples) {
    const groups = { heat: [], cool: [] };
    for (const s of samples) if (s) groups[roomSampleSeason(s)].push(s);
    roomFits[airconId] = { heat: roomFitSeason(`${airconId}|heat`, groups.heat), cool: roomFitSeason(`${airconId}|cool`, groups.cool) };
}

/** Modell der Jahreszeit, in der die Anlage gerade ist (oder null). */
const roomFitFor = (airconId, tr) => roomFits[airconId] ? roomFits[airconId][roomTrackSeason(tr)] : null;

function roomFitSeason(key, samples) {
    const usable = samples.filter(s => s && s.f && typeof s.offset === 'number');
    const n = usable.length;
    const y = usable.map(s => s.offset);
    const F = usable.map(roomSampleFeatures);
    const times = usable.map(s => Date.parse(s.at) || 0);
    const newest = times.length ? Math.max(...times) : 0;
    const W = usable.map((s, i) => roomSampleWeight(s) * Math.max(ROOM_RECENCY_MIN_WEIGHT, Math.pow(0.5, (newest - times[i]) / ROOM_RECENCY_HALF_LIFE_MS)));
    const wSum = W.reduce((a, v) => a + v, 0);
    const fit = { n, using: 'none', min: n ? Math.min(...y) : 0, max: n ? Math.max(...y) : 0 };
    if (n >= ROOM_MIN_MEAN) {
        fit.using = 'mean';
        fit.mean = y.reduce((a, v, i) => a + W[i] * v, 0) / wSum;
        fit.cvMean = crossValidate(usable.map(() => [0]), y, null, W).mean;
    }
    if (n >= ROOM_MIN_MODEL) {
        const evaluate = extras => {
            const X = F.map(f => roomVector(f, extras));
            let best = null;
            for (const lambda of ROOM_LAMBDAS) {
                const cv = crossValidate(X, y, lambda, W);
                if (!best || cv.model < best.cv) best = { lambda, cv: cv.model, X, extras };
            }
            return best;
        };
        let best = evaluate([]);
        fit.cvBase = best.cv;
        // Zusatzmerkmale schrittweise prüfen (nur alle 6 h oder bei deutlich mehr Werten, sonst die gemerkte Wahl).
        const prev = roomExtraChoice[key];
        const t = Date.now();
        if (!prev || t - prev.at >= ROOM_EXTRA_RECHECK_MS || n >= prev.n * 1.2 + 5) {
            let chosen = [];
            for (;;) {
                let step = null;
                for (const name of Object.keys(ROOM_EXTRA_FEATURES)) {
                    if (chosen.includes(name)) continue;
                    const r = evaluate(chosen.concat(name));
                    if (r.cv <= best.cv - ROOM_EXTRA_GAIN && (!step || r.cv < step.cv)) step = r;
                }
                if (!step) break;
                best = step;
                chosen = step.extras;
            }
            roomExtraChoice[key] = { extras: chosen, at: t, n };
        } else if (prev.extras.length) {
            const r = evaluate(prev.extras);
            if (r.cv < best.cv) best = r;
        }
        fit.extras = best.extras;
        fit.cvModel = best.cv;
        fit.lambda = best.lambda;
        // Nur übernehmen, wenn das Modell spürbar besser trifft als der einfache Mittelwert.
        if (best.cv < fit.cvMean - 0.05) {
            fit.using = 'model';
            fit.ridge = ridgeFit(best.X, y, best.lambda, W);
            const names = ROOM_FEATURES.concat(best.extras);
            fit.weights = Object.fromEntries(names.map((name, j) => [name, Math.round(fit.ridge.w[j] / fit.ridge.sd[j] * 1000) / 1000]));
        }
    }
    return fit;
}

function roomOffset(fit, f) {
    if (!fit || fit.using === 'none') return null;
    const raw = fit.using === 'model' ? ridgePredict(fit.ridge, roomVector(f, fit.extras)) : fit.mean;
    // Nie weiter hinaus raten als 1 °C über die bisher gemessenen Abweichungen.
    return Math.round(clamp(raw, fit.min - 1, fit.max + 1) * 10) / 10;
}

/** Angezeigte Raumtemperatur (Fühler minus gelernte Abweichung) oder null, wenn noch nichts gelernt ist. */
/**
 * Gelernte Raumtemperatur (Fühler minus Abweichung), geglättet mit ROOM_SMOOTH_MS (seit 0.5.137): Der Fühler
 * springt mit dem Verdichter um 1 °C und mehr, der Raum nicht. Je Abfrage einmal gerechnet, Fühler und
 * Abweichung immer aus demselben Moment. Beim Abtauen bleibt der letzte Wert stehen. null ohne aktuelle Daten.
 */
const ROOM_SMOOTH_MS = 45 * 60000;
const ROOM_SMOOTH_RESET_MS = 90 * 60000; // nach längerer Lücke neu beginnen
function roomLearned(id, t) {
    const tr = roomTrack[id];
    const fit = roomFitFor(id, tr);
    if (!tr || !tr.stat || typeof tr.raw !== 'number' || !fit || t - tr.at > 10 * 60000) return null;
    if (tr.estAt !== tr.at && !(tr.thawing && typeof tr.est === 'number')) {
        const offset = roomOffset(fit, roomFeatures(tr, tr.at));
        if (offset === null) return null;
        const now = tr.raw - offset;
        const gap = tr.at - (tr.estAt || 0);
        const keep = typeof tr.est === 'number' && gap < ROOM_SMOOTH_RESET_MS ? Math.exp(-gap / ROOM_SMOOTH_MS) : 0;
        tr.est = keep * (tr.est || 0) + (1 - keep) * now;
        tr.estAt = tr.at;
    }
    return typeof tr.est === 'number' ? tr.est : null;
}

function roomShownTemp(id, t) {
    // Raumthermometer, solange es sich meldet – sonst Fühler minus gelernte Abweichung.
    const sensor = typeof roomSensorNow !== 'undefined' && roomSensorNow[id];
    if (sensor && t - sensor.at <= ROOM_SENSOR_FRESH_MS) return Math.round(sensor.temp * 10) / 10;
    const learned = roomLearned(id, t);
    return learned === null ? null : Math.round(learned * 10) / 10;
}

let roomSamplesCache = null;

/** Messwerte einmal laden und im Speicher halten (die Veröffentlichung läuft alle 5 min). */
async function roomReadSamples() {
    if (roomSamplesCache) return roomSamplesCache;
    await ensureJsonState(ROOM_SAMPLES_ID, 'KlimaPilot – Raumtemperatur: Thermometerwerte mit Anlagenzustand', { units: {} });
    const data = await readJson(ROOM_SAMPLES_ID) || {};
    data.units = data.units && typeof data.units === 'object' ? data.units : {};
    // Lagen hießen bis 0.5.74 „Verdichter startet/läuft“; das Statusbit gilt aber je Raum (Multisplit).
    for (const list of Object.values(data.units)) {
        if (Array.isArray(list)) for (const sample of list) if (sample && typeof sample.scenario === 'string') sample.scenario = roomScenarioRename(sample.scenario, sample);
    }
    roomSamplesCache = data;
    return data;
}

async function roomInput(text) {
    let input;
    try { input = JSON.parse(text); } catch (e) { return; }
    if (!input || !input.airconId) return;
    const data = await roomReadSamples();
    const list = data.units[input.airconId] = Array.isArray(data.units[input.airconId]) ? data.units[input.airconId] : [];
    const result = { id: input.id || '', at: new Date().toISOString(), ok: false, message: '' };
    if (Array.isArray(input.restoreSensor)) {
        // Seit 0.5.123: Shelly-Werte aus der Sicherung eines Handys – nur wenn ioBroker für die Anlage keine mehr hat.
        // Nur Rückmeldung im Ereignisprotokoll, kein Ergebnis für den Dialog (der zeigt Eingaben von Hand).
        const sensorData = await roomSensorSamples();
        const there = Array.isArray(sensorData.units[input.airconId]) ? sensorData.units[input.airconId] : [];
        const valid = input.restoreSensor.filter(x => x && typeof x.id === 'string' && typeof x.thermo === 'number' && typeof x.raw === 'number' && typeof x.offset === 'number' && x.f && typeof x.f === 'object');
        if (there.length === 0 && valid.length) {
            sensorData.units[input.airconId] = valid.map(x => Object.assign({}, x, { src: 'shelly', scenario: typeof x.scenario === 'string' ? roomScenarioRename(x.scenario, x) : '' }));
            await roomSensorSave();
            eventLog(input.airconId, `Raumtemperatur: ${valid.length} Raumthermometer-Werte aus der Sicherung eines Handys wiederhergestellt`);
            roomFit(input.airconId, await roomAllSamples(input.airconId));
        }
        await setStateAsync(ROOM_INPUT_ID, text, true);
        await roomPublish();
        return;
    }
    if (Array.isArray(input.restore)) {
        // Wiederherstellung aus der Sicherung eines Handys – nur wenn ioBroker für die Anlage keine Werte mehr hat.
        // Seit 0.5.111: Werte von vor „Alle eingetragenen Werte löschen“ kommen aus keiner Handy-Sicherung zurück.
        const clearedAt = data.cleared && data.cleared[input.airconId] ? Date.parse(data.cleared[input.airconId]) : 0;
        const valid = input.restore.filter(x => x && typeof x.id === 'string' && typeof x.thermo === 'number' && typeof x.raw === 'number' && x.f && typeof x.f === 'object'
            && !(clearedAt && !(Date.parse(x.at) > clearedAt)));
        if (list.length > 0) result.message = 'Es sind bereits Messwerte vorhanden – nichts wiederhergestellt.';
        else if (!valid.length) result.message = 'Sicherung enthält keine gültigen Messwerte.';
        else {
            data.units[input.airconId] = valid.map(x => Object.assign({}, x, { scenario: typeof x.scenario === 'string' ? roomScenarioRename(x.scenario, x) : '' }));
            result.ok = true;
            result.message = `${valid.length} Messwerte aus der Sicherung wiederhergestellt.`;
            eventLog(input.airconId, `Raumtemperatur: ${valid.length} Messwerte aus der Sicherung eines Handys wiederhergestellt`);
        }
    } else if (input.deleteAllHand) {
        const count = list.length;
        data.units[input.airconId] = [];
        data.cleared = data.cleared && typeof data.cleared === 'object' ? data.cleared : {};
        data.cleared[input.airconId] = new Date().toISOString();
        result.ok = true;
        result.message = `${count} eingetragene Messwerte gelöscht – gelernt wird jetzt aus dem Raumthermometer.`;
        eventLog(input.airconId, `Raumtemperatur: alle ${count} eingetragenen Messwerte gelöscht`);
    } else if (input.delete) {
        const before = list.length;
        data.units[input.airconId] = list.filter(s => s.id !== input.delete);
        result.ok = data.units[input.airconId].length < before;
        result.message = result.ok ? 'Messwert gelöscht.' : 'Messwert nicht gefunden.';
    } else {
        // Ein frischer Zustand genau zum eingetragenen Wert (eine einzelne Abfrage, nur bei einem Eintrag):
        // ohne Minutenabfrage wäre er sonst bis zu 5 min alt und die Lage womöglich falsch.
        try {
            const unit = (await units()).find(u => u.airconId === input.airconId);
            if (unit) {
                const contents = await serial(unit, () => readStat(unit));
                const fresh = decodeStat(contents.airconStat);
                roomObserve(unit, fresh, new Date());
                eventObserve(unit, fresh, new Date());
            }
        } catch (e) { /* dann gilt der letzte Stand der 5-min-Abfrage */ }
        const tr = roomTrack[input.airconId];
        const thermo = Number(input.thermometer);
        const raw = typeof input.raw === 'number' ? input.raw : tr && tr.raw;
        const t = Date.now();
        if (!tr || !tr.stat || t - tr.at > 10 * 60000) result.message = 'Keine aktuellen Daten der Anlage im Skript – später noch einmal versuchen.';
        else if (tr.thawing) result.message = 'Die Anlage taut gerade ab (oder hat es eben getan) – der Fühler stimmt dann nicht. Bitte in etwa 10 Minuten eintragen.';
        else if (!(thermo >= 5 && thermo <= 40)) result.message = 'Thermometerwert unplausibel.';
        else if (typeof raw !== 'number' || raw - thermo < -5 || raw - thermo > 12) result.message = 'Abweichung zum Fühler unplausibel – Wert nicht übernommen.';
        else {
            const f = roomFeatures(tr, t);
            for (const k of Object.keys(f)) f[k] = Math.round(f[k] * 1000) / 1000;
            list.push({ id: input.id || String(t), at: new Date(t).toISOString(), thermo, raw, offset: Math.round((raw - thermo) * 10) / 10, scenario: roomScenario(tr, t), f, ctx: roomContext(tr, t) });
            const same = list.filter(s => s.scenario === list[list.length - 1].scenario);
            if (same.length > ROOM_MAX_PER_SCENARIO) list.splice(list.indexOf(same[0]), 1);
            result.ok = true;
            result.message = `Messwert ${String(thermo).replace('.', ',')} °C übernommen (${list.length} gesamt).`;
        }
    }
    if (result.ok) {
        await setStateAsync(ROOM_SAMPLES_ID, JSON.stringify(data), true);
        roomFit(input.airconId, await roomAllSamples(input.airconId));
    }
    roomResults[input.airconId] = result;
    await setStateAsync(ROOM_INPUT_ID, text, true);
    await roomPublish();
}

// ---------------------------------------------------------------------------------------------
// Raumthermometer (Shelly H&T Gen3, seit 0.5.108)
// ---------------------------------------------------------------------------------------------
// Zuordnung Anlage → Temperatur-Datenpunkt: roomTemp.sensors (JSON { airconId: "shelly.0.….Temperature0.Celsius" }).
// Fehlt ein Eintrag, sucht das Skript selbst einen Shelly, dessen Gerätename den Raumnamen enthält
// (z. B. „Shelly HT Gen3 Büro“). Keine Zusatzabfragen an die Anlagen: bei jeder ohnehin laufenden
// 5-min-Abfrage wird der frische Fühlerwert mit dem zuletzt gemeldeten Shelly-Wert gepaart, solange der
// Shelly sich in den letzten 2 h gemeldet hat. Diese Paare liegen getrennt von den Handwerten in
// roomTemp.sensorSamples (bis 300 je Lage; volle Lage: der Wert, der seinen Nachbarn am ähnlichsten ist
// und dessen Shelly-Wert beim Paaren am ältesten war, geht zuerst). Gelernt wird aus beiden zusammen.
const ROOM_SENSORS_ID = `${ROOM_ROOT}.sensors`;
const ROOM_SENSOR_SAMPLES_ID = `${ROOM_ROOT}.sensorSamples`;
const ROOM_SENSOR_MAX_PER_SCENARIO = 300;
const ROOM_SENSOR_FRESH_MS = 2 * 3600 * 1000 + 15 * 60000;
const roomSensorNow = {}; // airconId → { id, temp, at, battery, threshold }
const roomSensorLast = {}; // airconId → letztes Paar (Lage, Fühler, Shelly-Wert)
// Treffsicherheit (seit 0.5.116): Bei jeder frischen Shelly-Meldung (≤ 10 min alt, einmal je Meldung) wird
// verglichen, was das Gelernte ohne Shelly angezeigt hätte – mit dem Stand VOR diesem Paar, also ehrlich
// „ungesehen“. Ergebnisse in roomTemp.accuracy (8 Tage), zusammengefasst in roomTemp.model.units.<id>.accuracy.
const ROOM_ACCURACY_ID = `${ROOM_ROOT}.accuracy`;
const ROOM_ACCURACY_KEEP_MS = 8 * 86400000;
const ROOM_ACCURACY_FRESH_MS = 10 * 60000;
const roomAccuracyChecked = {}; // airconId → Zeitstempel der zuletzt geprüften Shelly-Meldung
let roomAccuracyCache = null;

async function roomAccuracyData() {
    if (roomAccuracyCache) return roomAccuracyCache;
    await ensureJsonState(ROOM_ACCURACY_ID, 'KlimaPilot – Raumtemperatur: Treffsicherheit gegen frische Shelly-Werte (intern)', { units: {} });
    const data = await readJson(ROOM_ACCURACY_ID) || {};
    data.units = data.units && typeof data.units === 'object' ? data.units : {};
    roomAccuracyCache = data;
    return data;
}

async function roomAccuracyCheck(airconId, tr, t, thermo, sensorAt) {
    if (roomAccuracyChecked[airconId] === sensorAt || t - sensorAt > ROOM_ACCURACY_FRESH_MS) return;
    const fit = roomFitFor(airconId, tr);
    if (!fit || fit.using === 'none') return;
    const learned = roomLearned(airconId, t);
    if (learned === null) return;
    roomAccuracyChecked[airconId] = sensorAt;
    const data = await roomAccuracyData();
    const list = (Array.isArray(data.units[airconId]) ? data.units[airconId] : []).filter(e => t - Date.parse(e.at) <= ROOM_ACCURACY_KEEP_MS);
    list.push({ at: new Date(t).toISOString(), err: Math.round((learned - thermo) * 100) / 100, scenario: roomScenario(tr, t) });
    data.units[airconId] = list;
    await setStateAsync(ROOM_ACCURACY_ID, JSON.stringify(data), true);
}

const ROOM_DAYPARTS = [[0, 'Nacht (0–6 Uhr)'], [6, 'Morgen (6–12 Uhr)'], [12, 'Nachmittag (12–18 Uhr)'], [18, 'Abend (18–24 Uhr)']];

/**
 * Zusammenfassung für die App: letzte 24 h, 7 Tage und je Tag (mittlerer Fehler, Tendenz, Anzahl); seit
 * 0.5.126 außerdem über 7 Tage je Lage (größter Fehler zuerst) und je Tageszeit – zeigt, ob sich der
 * Fehler an einer Stelle häuft oder gleichmäßig verteilt ist.
 */
function roomAccuracySummary(list, t) {
    const sum = items => items.length ? {
        n: items.length,
        mae: Math.round(items.reduce((a, e) => a + Math.abs(e.err), 0) / items.length * 100) / 100,
        bias: Math.round(items.reduce((a, e) => a + e.err, 0) / items.length * 100) / 100,
        max: Math.max(...items.map(e => Math.abs(e.err))),
        over1: items.filter(e => Math.abs(e.err) >= 1).length,
    } : null;
    const within = ms => list.filter(e => t - Date.parse(e.at) <= ms);
    const days = {};
    for (const e of within(7 * 86400000)) (days[dayKey(new Date(e.at))] = days[dayKey(new Date(e.at))] || []).push(e);
    return {
        d1: sum(within(86400000)),
        d7: sum(within(7 * 86400000)),
        days: Object.keys(days).sort().map(day => Object.assign({ day }, sum(days[day]))),
        scenarios: (() => {
            const groups = {};
            for (const e of within(7 * 86400000)) {
                // Einträge vor 0.5.123 tragen noch „Aus“ ohne Modus – damals immer Heizen.
                const name = roomScenarioRename(e.scenario || '?', { f: { heat: 1 } });
                (groups[name] = groups[name] || []).push(e);
            }
            return Object.keys(groups).map(name => Object.assign({ name }, sum(groups[name]))).sort((a, b) => b.mae - a.mae);
        })(),
        dayparts: ROOM_DAYPARTS.map(([from, name], i) => {
            const to = i + 1 < ROOM_DAYPARTS.length ? ROOM_DAYPARTS[i + 1][0] : 24;
            const items = within(7 * 86400000).filter(e => { const h = new Date(e.at).getHours(); return h >= from && h < to; });
            return items.length ? Object.assign({ name }, sum(items)) : null;
        }).filter(Boolean),
    };
}
let roomSensorCache = null;
// Seit 0.5.139: Die Liste ist weit über 1 MB groß. Neue Paare bleiben daher erst im Speicher und werden
// einmal je Stunde gesammelt geschrieben (sowie beim Stoppen des Skripts), statt bei jedem Paar.
// Gelernt wird weiter sofort; bei einem Absturz fehlen höchstens die Paare der letzten Stunde.
let roomSensorUnsaved = false;

async function roomSensorSave() {
    if (!roomSensorCache) return;
    roomSensorUnsaved = false;
    try {
        await setStateAsync(ROOM_SENSOR_SAMPLES_ID, JSON.stringify(roomSensorCache), true);
    } catch (e) {
        roomSensorUnsaved = true;
        throw e;
    }
}

async function roomSensorFlush() {
    if (!roomSensorUnsaved) return;
    try { await roomSensorSave(); } catch (e) { log(`KlimaPilot Raumthermometer speichern: ${e.message}`, 'warn'); }
}

async function roomSensorSamples() {
    if (roomSensorCache) return roomSensorCache;
    await ensureJsonState(ROOM_SENSOR_SAMPLES_ID, 'KlimaPilot – Raumtemperatur: Shelly-Werte mit Anlagenzustand (intern)', { units: {} });
    const data = await readJson(ROOM_SENSOR_SAMPLES_ID) || {};
    data.units = data.units && typeof data.units === 'object' ? data.units : {};
    for (const list of Object.values(data.units)) {
        if (Array.isArray(list)) for (const sample of list) if (sample && typeof sample.scenario === 'string') sample.scenario = roomScenarioRename(sample.scenario, sample);
    }
    roomSensorCache = data;
    return data;
}

/** Hand- und Shelly-Werte einer Anlage zusammen – daraus lernt roomFit. */
async function roomAllSamples(airconId) {
    const hand = (await roomReadSamples()).units[airconId] || [];
    const sensor = (await roomSensorSamples()).units[airconId] || [];
    return hand.concat(sensor);
}

async function roomSensorId(unit) {
    await ensureJsonState(ROOM_SENSORS_ID, 'KlimaPilot – Raumthermometer je Anlage (airconId → Datenpunkt; leer = automatisch nach Raumname)', {});
    const map = await readJson(ROOM_SENSORS_ID) || {};
    // "-" = bewusst kein Raumthermometer (in der App „Keines“).
    if (map[unit.airconId] === '-') return null;
    if (typeof map[unit.airconId] === 'string' && map[unit.airconId]) return map[unit.airconId];
    const words = [unit.room, ...(String(unit.name || '').split(/\s+/))]
        .map(w => String(w || '').trim().toLowerCase()).filter(w => w.length >= 4 && w !== 'klimaanlage');
    if (!words.length) return null;
    let found = null;
    $('state[id=shelly.*.Temperature0.Celsius]').each(id => {
        if (found) return;
        const deviceId = id.split('.').slice(0, 3).join('.');
        const obj = getObject(deviceId);
        const name = obj && obj.common ? (typeof obj.common.name === 'object' ? (obj.common.name.de || obj.common.name.en || '') : obj.common.name) : '';
        if (words.some(w => String(name).toLowerCase().includes(w))) found = id;
    });
    return found;
}

/** Ähnlichkeit zweier Paare: Außentemperatur, Fühler, Abweichung, Zeitpunkt (Tage). */
function roomPairDistance(a, b) {
    const d = (x, y, scale) => ((Number(x) || 0) - (Number(y) || 0)) / scale;
    const days = (Date.parse(a.at) - Date.parse(b.at)) / 86400000;
    return Math.hypot(d(a.f && a.f.outdoor, b.f && b.f.outdoor, 2), d(a.raw, b.raw, 0.5), d(a.offset, b.offset, 0.3), days / 14);
}

/** Volle Lage ausdünnen: am ähnlichsten zu einem Nachbarn und mit möglichst altem Shelly-Wert zuerst. */
function roomSensorThin(list, scenario) {
    const same = list.filter(x => x.scenario === scenario);
    if (same.length <= ROOM_SENSOR_MAX_PER_SCENARIO) return;
    let worst = null;
    for (const a of same) {
        let nearest = Infinity;
        for (const b of same) if (a !== b) nearest = Math.min(nearest, roomPairDistance(a, b));
        const score = nearest - Math.min(1, (a.age || 0) / 7200000) * 0.5;
        if (!worst || score < worst.score) worst = { a, score };
    }
    list.splice(list.indexOf(worst.a), 1);
}

/**
 * Zusatzwerte eines Shelly-Raumthermometers neben der Temperatur: Batterie, Meldeschwelle und
 * (seit 0.5.120) relative Luftfeuchtigkeit samt Zeitpunkt. Nur Lesen aus dem Shelly-Adapter, keine
 * Anfrage an die Anlagen. Fehlt ein Datenpunkt, bleibt der vorige Wert (bzw. null).
 */
async function roomSensorExtras(tempId, prev) {
    const prefix = tempId.replace(/\.Temperature0\.Celsius$/, '');
    const read = async name => { try { const x = await getStateAsync(`${prefix}.${name}`); return x && typeof x.val === 'number' ? x : null; } catch (e) { return null; } };
    const p = prev || {};
    const battery = await read('DevicePower0.BatteryPercent');
    const threshold = await read('Temperature0.ReportThreshold');
    const humidity = await read('Humidity0.Relative');
    return {
        battery: battery ? battery.val : (p.battery ?? null),
        threshold: threshold ? threshold.val : (p.threshold ?? null),
        humidity: humidity ? humidity.val : (p.humidity ?? null),
        humidityAt: humidity ? humidity.ts : (p.humidityAt ?? null),
    };
}

async function roomSensorObserve(unit, stat, now) {
    const id = await roomSensorId(unit);
    if (!id) { delete roomSensorNow[unit.airconId]; return; }
    const st = await getStateAsync(id);
    if (!st || typeof st.val !== 'number') return;
    const reading = Object.assign({ id, temp: st.val, at: st.ts }, await roomSensorExtras(id, roomSensorNow[unit.airconId]));
    roomSensorNow[unit.airconId] = reading;
    const t = now.getTime();
    const age = t - reading.at;
    const tr = roomTrack[unit.airconId];
    if (age > ROOM_SENSOR_FRESH_MS || !tr || !tr.stat || typeof tr.raw !== 'number' || tr.thawing || t - tr.at > 10 * 60000) return;
    const thermo = reading.temp, raw = tr.raw;
    if (!(thermo >= 5 && thermo <= 40) || raw - thermo < -5 || raw - thermo > 12) return;
    try { await roomAccuracyCheck(unit.airconId, tr, t, thermo, reading.at); } catch (e) { log(`KlimaPilot Treffsicherheit: ${e.message}`, 'warn'); }
    const scenario = roomScenario(tr, t);
    const last = roomSensorLast[unit.airconId];
    if (last && last.scenario === scenario && Math.abs(last.raw - raw) < 0.3 && last.thermo === thermo) return;
    const f = roomFeatures(tr, t);
    for (const k of Object.keys(f)) f[k] = Math.round(f[k] * 1000) / 1000;
    const data = await roomSensorSamples();
    const list = data.units[unit.airconId] = Array.isArray(data.units[unit.airconId]) ? data.units[unit.airconId] : [];
    list.push({ id: `s${t}`, src: 'shelly', at: new Date(t).toISOString(), thermo, raw, offset: Math.round((raw - thermo) * 10) / 10, scenario, f, ctx: roomContext(tr, t), age, thr: reading.threshold });
    roomSensorThin(list, scenario);
    roomSensorLast[unit.airconId] = { scenario, raw, thermo };
    roomSensorUnsaved = true;
    roomFit(unit.airconId, await roomAllSamples(unit.airconId));
}

/** Schreibt je Anlage die aktuelle Abweichung, den Lernstand und die Abdeckung der Lagen. */
async function roomPublish() {
    try {
        const data = await roomReadSamples();
        const out = { updatedAt: new Date().toISOString(), units: {} };
        const t = Date.now();
        // Auch Anlagen ohne aktuelle Beobachtung, damit die App das Ergebnis jeder Eingabe sieht.
        const sensorData = await roomSensorSamples();
        const accuracyData = await roomAccuracyData();
        const ids = new Set([...Object.keys(roomTrack), ...Object.keys(data.units), ...Object.keys(roomResults), ...Object.keys(sensorData.units)]);
        for (const id of ids) {
            const hand = data.units[id] || [];
            const sensorList = sensorData.units[id] || [];
            const list = hand.concat(sensorList);
            if (!roomFits[id]) roomFit(id, list);
            const tr = roomTrack[id];
            // Seit 0.5.123: Lernstand, Lagen und Zahlen der Jahreszeit, in der die Anlage gerade ist (Heizen/Kühlen).
            const season = roomTrackSeason(tr);
            const fit = roomFits[id][season];
            const fresh = tr && tr.stat && t - tr.at <= 10 * 60000;
            const inSeason = s => s && roomSampleSeason(s) === season;
            const coverage = {};
            for (const s of list) if (inSeason(s)) coverage[s.scenario] = (coverage[s.scenario] || 0) + 1;
            out.units[id] = {
                season,
                using: fit.using,
                samples: fit.n,
                offset: fresh ? roomOffset(fit, roomFeatures(tr, t)) : null,
                learned: (() => { const v = roomLearned(id, t); return v === null ? null : Math.round(v * 10) / 10; })(),
                scenario: fresh ? roomScenario(tr, t) : '',
                scenarios: roomScenarioList(tr),
                coverage,
                errorModel: typeof fit.cvModel === 'number' ? Math.round(fit.cvModel * 100) / 100 : null,
                errorMean: typeof fit.cvMean === 'number' ? Math.round(fit.cvMean * 100) / 100 : null,
                minForModel: ROOM_MIN_MODEL,
                weights: fit.weights || null,
                extras: fit.using === 'model' && fit.extras ? fit.extras : [],
                errorBase: typeof fit.cvBase === 'number' ? Math.round(fit.cvBase * 100) / 100 : null,
                last: (() => { const h = hand[hand.length - 1]; return h ? { id: h.id, at: h.at, thermo: h.thermo, raw: h.raw } : null; })(),
                handSamples: hand.filter(inSeason).length,
                sensorSamples: sensorList.filter(inSeason).length,
                handSamplesTotal: hand.length,
                sensorSamplesTotal: sensorList.length,
                sensor: roomSensorNow[id] ? {
                    id: roomSensorNow[id].id, temp: roomSensorNow[id].temp, at: new Date(roomSensorNow[id].at).toISOString(),
                    battery: roomSensorNow[id].battery, threshold: roomSensorNow[id].threshold,
                    humidity: typeof roomSensorNow[id].humidity === 'number' ? Math.round(roomSensorNow[id].humidity * 10) / 10 : null,
                    // Der Shelly schickt bei jeder Meldung alle Werte; unveränderte Werte schreibt der Adapter aber
                    // nicht neu, deren Zeitstempel bleibt alt (Meldeschwelle Feuchte 5 %). Daher gilt die Feuchte als
                    // aktuell, solange sich der Shelly selbst gemeldet hat (seit 0.5.121).
                    humidityAt: typeof roomSensorNow[id].humidity === 'number'
                        ? new Date(Math.max(roomSensorNow[id].humidityAt || 0, roomSensorNow[id].at || 0)).toISOString() : null,
                } : null,
                input: roomResults[id] || null,
                accuracy: Array.isArray(accuracyData.units[id]) && accuracyData.units[id].length ? roomAccuracySummary(accuracyData.units[id], t) : null,
            };
        }
        await ensureJsonState(ROOM_MODEL_ID, 'KlimaPilot – Raumtemperatur: gelernte Abweichung je Anlage (nur lesen)', { units: {} });
        await setStateAsync(ROOM_MODEL_ID, JSON.stringify(out), true);
    } catch (e) {
        log(`KlimaPilot Raumtemperatur: ${e.message}`, 'warn');
    }
}

// ---------------------------------------------------------------------------------------------
// Einmalige Prüfung: liefert das Modul Betriebsdaten (Verdichterfrequenz, Strom, Wärmetauscher)?
// ---------------------------------------------------------------------------------------------
// Ausgelöst von Hand: in ioBroker 0_userdata.0.KlimaPilot.roomTemp.probe auf einen beliebigen Wert setzen.
// Protokoll nach der WF-RAC-Referenz der Home-Assistant-Integration jeatheak/Mitsubishi-WF-RAC-Integration
// (docs/wf-rac-module-reference.md, §5.3/5.4): setAirconStat mit leerem Befehlsblock (keine Set-Bits,
// ändert nichts) und angehängten Anfragen; die Antworten stehen in derselben Antwort.
// Hinweise der Referenz: (1) jede solche Anfrage gibt dem Skript 60 s Schreibrecht – Handys können in
// der Zeit nicht steuern; (2) eine einzelne gemeldete Anlage schaltete sich bei leerem Befehlsblock aus –
// deshalb wird der Ein/Aus-Zustand danach geprüft und notfalls wiederhergestellt.

const ROOM_PROBE_ID = `${ROOM_ROOT}.probe`;
const ROOM_PROBE_RESULT_ID = `${ROOM_ROOT}.probeResult`;
const PROBE_CODES = [0x11, 0x90, 0x81, 0x87, 0x05];

/** Thermistorkurve der Wärmetauscher-Fühler (Referenz §5.4): byte = G·Rs/(Rs+R(T)). */
function coilTemp(byte) {
    if (!(byte > 0 && byte < 367)) return null;
    const r = 1912 * (367 / byte - 1);
    return Math.round((1 / (1 / 298.15 + Math.log(r / 5200) / 3900) - 273.15) * 10) / 10;
}

function receiveSegments(base64) {
    const d = [...Buffer.from(base64, 'base64')];
    const start = d[18] * 4 + 21;
    const segments = d.slice(start + 19, d.length - 2);
    const out = [];
    for (let i = 0; i + 3 < segments.length; i += 4) out.push(segments.slice(i, i + 4));
    return out;
}

async function probeUnit(unit) {
    const before = decodeStat((await serial(unit, () => readStat(unit))).airconStat);
    const block = emptyBlock();
    if (!before.coolHotJudge) block[8] |= 8; // wie bei einem echten Befehl mitführen (Referenz §5.3)
    const trailer = [PROBE_CODES.length];
    for (const code of PROBE_CODES) trailer.push(code, 0xff, 0xff, 0xff);
    const bytes = withCrc(block.concat(trailer)).concat(withCrc(receiveBlock(before).concat(NO_SEGMENTS)));
    const result = { at: new Date().toISOString(), powerBefore: before.power, compressorRunning: before.compressorRunning };
    try {
        const contents = await serial(unit, () => request(unit, 'setAirconStat', { airconId: unit.airconId, airconStat: Buffer.from(bytes).toString('base64') }));
        ownWrite[unit.airconId] = Date.now();
        eventLog(unit.name || unit.airconId, 'Betriebsdaten-Prüfung (sperrt das Modul für die Handys rund 60 s)');
        const segs = receiveSegments(contents.airconStat);
        result.ok = true;
        result.raw = segs.map(s => s.map(b => b.toString(16).padStart(2, '0')).join(' '));
        for (const [code, sel, op2] of segs) {
            if (code === 0x11) result.compressorHz = Math.round(((sel - 0x10) * 25.6 + 0.1 * op2) * 10) / 10;
            if (code === 0x90) result.currentA = Math.round(op2 * 14 / 51 * 100) / 100;
            if (code === 0x81) result.coilC = coilTemp(op2);
            if (code === 0x87) result.coilGasC = coilTemp(op2);
            if (code === 0x05) result.setpointC = op2 / 2;
        }
    } catch (e) {
        result.ok = false;
        result.error = e.message;
    }
    // Sicherheitsnetz: Hat sich die Anlage dadurch ausgeschaltet, sofort wieder einschalten.
    await sleep(3000);
    try {
        const after = decodeStat((await serial(unit, () => readStat(unit))).airconStat);
        result.powerAfter = after.power;
        if (before.power && !after.power) {
            result.switchedOff = true;
            await serial(unit, () => request(unit, 'setAirconStat', { airconId: unit.airconId, airconStat: encodeStat(before) }));
            ownWrite[unit.airconId] = Date.now();
            eventLog(unit.name || unit.airconId, 'Betriebsdaten-Prüfung hatte die Anlage ausgeschaltet – wieder eingeschaltet');
            result.restored = true;
            await diagLog(unit.name || unit.airconId, 'Betriebsdaten-Prüfung hat die Anlage ausgeschaltet – wieder eingeschaltet', 'Betriebsdaten bei dieser Anlage nicht abfragen');
        }
    } catch (e) {
        result.afterError = e.message;
    }
    return result;
}

async function roomProbe() {
    const out = { at: new Date().toISOString(), units: {} };
    for (const unit of await units()) {
        try { out.units[unit.name || unit.airconId] = await probeUnit(unit); } catch (e) { out.units[unit.name || unit.airconId] = { ok: false, error: e.message }; }
    }
    await ensureJsonState(ROOM_PROBE_RESULT_ID, 'KlimaPilot – Ergebnis der Prüfung der Betriebsdaten (nur lesen)', {});
    await setStateAsync(ROOM_PROBE_RESULT_ID, JSON.stringify(out), true);
    log(`KlimaPilot Betriebsdaten-Prüfung: ${JSON.stringify(out)}`);
}

async function roomStart() {
    await roomLoadTrack();
    await ensureJsonState(ROOM_INPUT_ID, 'KlimaPilot – Raumtemperatur: Thermometerwert aus der App (wird von KlimaPilot geschrieben)', {});
    on({ id: ROOM_INPUT_ID, change: 'any', ack: false }, async obj => {
        try { if (await isOwner()) await roomInput(String(obj.state.val || '')); } catch (e) { log(`KlimaPilot Raumtemperatur: ${e.message}`, 'warn'); }
    });
    await ensureJsonState(ROOM_PROBE_ID, 'KlimaPilot – Betriebsdaten einmal prüfen: beliebigen Wert setzen', '');
    on({ id: ROOM_PROBE_ID, change: 'any', ack: false }, async () => {
        try { if (await isOwner()) { await setStateAsync(ROOM_PROBE_ID, 'läuft …', true); await roomProbe(); await setStateAsync(ROOM_PROBE_ID, 'fertig', true); } }
        catch (e) { log(`KlimaPilot Betriebsdaten-Prüfung: ${e.message}`, 'warn'); }
    });
    // Seit 0.5.119: Neue Shelly-Meldung sofort an die App weitergeben (nur Anzeige, keine Anfrage an die
    // Anlagen, Lernen unverändert in der 5-min-Runde). Vorher sah die App den Wert erst nach bis zu ~6 min.
    // Seit 0.5.120 ebenso eine neue Luftfeuchtigkeit (Humidity0.Relative desselben Shellys).
    on({ id: /^shelly\.\d+\..+\.(Temperature0\.Celsius|Humidity0\.Relative)$/, change: 'any', ack: true }, async obj => {
        try {
            if (!obj.state || typeof obj.state.val !== 'number' || !(await isOwner())) return;
            const tempId = obj.id.replace(/\.Humidity0\.Relative$/, '.Temperature0.Celsius');
            let changed = false;
            for (const unit of await units()) {
                if (await roomSensorId(unit) !== tempId) continue;
                const prev = roomSensorNow[unit.airconId] || {};
                let temp = prev.temp, at = prev.at;
                if (tempId === obj.id) { temp = obj.state.val; at = obj.state.ts; }
                else if (typeof temp !== 'number') {
                    const st = await getStateAsync(tempId);
                    if (!st || typeof st.val !== 'number') continue;
                    temp = st.val; at = st.ts;
                }
                roomSensorNow[unit.airconId] = Object.assign({ id: tempId, temp, at }, await roomSensorExtras(tempId, prev));
                changed = true;
            }
            if (changed) await roomPublish();
        } catch (e) { log(`KlimaPilot Raumthermometer: ${e.message}`, 'warn'); }
    });
    // Eine Eingabe, die während eines Neustarts kam, noch übernehmen (bis 10 min alt).
    const pending = await getStateAsync(ROOM_INPUT_ID);
    if (pending && pending.ack === false && pending.val && Date.now() - pending.ts < 10 * 60000) {
        setTimeout(() => { isOwner().then(own => own && roomInput(String(pending.val))).catch(() => {}); }, 90 * 1000);
    }
}

// ---------------------------------------------------------------------------------------------
// 2. Zeitpläne
// ---------------------------------------------------------------------------------------------

/** Wendet die Aktion eines Zeitplans auf den aktuellen Zustand an. */
function applyAction(current, item) {
    const next = Object.assign({}, current);
    if (item.action === 'off') {
        next.power = false;
        return next;
    }
    next.power = true;
    const s = item.settings || {};
    const vaneLR = modelHasVaneLR(current.modelNrRaw);
    if (s.mode && MODES[s.mode]) next.mode = s.mode;
    if (typeof s.targetTemp === 'number') next.presetTemp = Math.min(30, Math.max(16, s.targetTemp));
    if (Number.isInteger(s.fanSpeed) && s.fanSpeed >= 0 && s.fanSpeed < CMD_AIRFLOW.length) next.airFlow = s.fanSpeed;
    if (Number.isInteger(s.verticalSwing) && s.verticalSwing >= 0 && s.verticalSwing < CMD_WIND_UD.length) next.windUD = s.verticalSwing;
    if (vaneLR && Number.isInteger(s.horizontalSwing) && s.horizontalSwing >= 0 && s.horizontalSwing < CMD_WIND_LR.length) next.windLR = s.horizontalSwing;
    if (vaneLR && typeof s.threeDAuto === 'boolean') next.entrust = s.threeDAuto;
    return next;
}

/**
 * Ob seit dem Termin von Hand geschaltet wurde; dann gilt das und der verspätete Termin entfällt.
 * Ausschalten entfällt nur, wenn jemand ein- oder ausgeschaltet hat, nicht wegen anderer Werte.
 * Eine kurz nach dem Termin bemerkte Änderung kann noch von davor sein und zählt nicht.
 */
function changedByHandSince(unit, item, dueAt) {
    const c = foreignChange[unit.airconId];
    if (!c || (item.action === 'off' && !c.power)) return false;
    return c.from >= dueAt || c.at > dueAt + 6 * 60000;
}

/** `lateSince`: Zeit des Termins, wenn er verspätet nachgeholt wird. */
async function execute(unit, item, lateSince) {
    return serial(unit, async () => {
        for (let attempt = 0; attempt < 3; attempt++) {
            const contents = await readStat(unit);
            const current = decodeStat(contents.airconStat);
            if (lateSince && attempt === 0) {
                eventObserve(unit, current, new Date());
                if (changedByHandSince(unit, item, lateSince)) {
                    throw Object.assign(new Error('inzwischen von Hand geschaltet'), { skipped: true });
                }
            }
            const next = applyAction(current, item);
            try {
                await request(unit, 'setAirconStat', { airconId: unit.airconId, airconStat: encodeStat(next, next.airFlow === current.airFlow) });
                ownWrite[unit.airconId] = Date.now();
                return;
            } catch (e) {
                // 033/222 (Schlafzimmer, 02.12.2026) führt den Befehl teils aus, bricht aber die Antwort ab
                // („socket hang up“, unlesbarer Body) oder meldet trotzdem result 12. Zurücklesen: Steht die
                // Anlage schon so, wie gewünscht, gilt der Befehl als ausgeführt.
                const back = decodeStat((await readStat(unit)).airconStat);
                const keepFan = next.airFlow === current.airFlow;
                const same = back.power === next.power && back.mode === next.mode && back.presetTemp === next.presetTemp
                    && back.windUD === next.windUD && back.windLR === next.windLR && back.entrust === next.entrust
                    && (keepFan || back.airFlow === next.airFlow);
                if (same) {
                    ownWrite[unit.airconId] = Date.now();
                    eventLog(unit.name || unit.airconId, `Antwort auf den Befehl war fehlerhaft (${e.message}), die Anlage steht aber wie gewünscht – gilt als ausgeführt`);
                    return;
                }
                if (!e.refused) throw e;
                if (attempt === 2) throw e;
                // Abgelehnt: entweder sperrt gerade ein anderes Gerät (bis zu 60 s nach seinem
                // letzten Befehl) oder das Modul kennt unser Konto nicht mehr.
                const after = await readStat(unit);
                const lockedFor = (after.expires || 0) - Math.floor(Date.now() / 1000);
                if (lockedFor > 0 && lockedFor <= 70) {
                    eventLog(unit.name || unit.airconId, `Zeitplan wartet: Modul von einem anderen Gerät gesperrt (noch ${lockedFor} s)`);
                    await sleep((lockedFor + 1) * 1000);
                } else {
                    await registerAccount(unit);
                }
            }
        }
    });
}

const minuteKey = d => `${dayKey(d)}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
const isoDay = d => ((d.getDay() + 6) % 7) + 1; // Montag = 1 … Sonntag = 7

/**
 * Wöchentliche Termine mit everyWeeks > 1 laufen nur jede n-te Woche, gezählt ab der Woche von
 * weekAnchor (Datum eines Montags, JJJJ-MM-TT). Ohne diese Angaben: jede Woche.
 */
function activeInWeek(item, now) {
    const n = Number(item.everyWeeks) || 1;
    if (n <= 1 || typeof item.weekAnchor !== 'string') return true;
    const p = /^(\d{4})-(\d{2})-(\d{2})$/.exec(item.weekAnchor);
    if (!p) return true;
    const monday = d => { const x = new Date(d.getFullYear(), d.getMonth(), d.getDate()); x.setDate(x.getDate() - (isoDay(x) - 1)); return x; };
    const anchor = monday(new Date(Number(p[1]), Number(p[2]) - 1, Number(p[3])));
    const weeks = Math.round((monday(now).getTime() - anchor.getTime()) / (7 * 86400000));
    return ((weeks % n) + n) % n === 0;
}

/**
 * Jahreszeit des Haushalts (in der App vom Admin gewählt, in schedules.config als `season`):
 * winter, transition (Übergangszeit) oder summer. Ohne Wahl nach Kalender (Mai–Sep Sommer,
 * sonst Winter) – dieselbe Regel wie in der App.
 */
const SEASONS = ['winter', 'transition', 'summer'];
function householdSeason(config, now) {
    if (SEASONS.includes(config.season)) return config.season;
    const month = now.getMonth() + 1;
    return month >= 5 && month <= 9 ? 'summer' : 'winter';
}

/**
 * Jahreszeiten eines Zeitplans (`seasons`). Einträge von vor 0.5.72 haben keine und gelten als
 * Winter. Schnell-Timer (quick) laufen in jeder Jahreszeit.
 */
function inSeason(item, season) {
    if (item.quick) return true;
    const list = Array.isArray(item.seasons) ? item.seasons.filter(s => SEASONS.includes(s)) : [];
    return (list.length ? list : ['winter']).includes(season);
}

/**
 * Liefert den fälligen Termin { key, at } oder null. Ein wöchentlicher Termin ist ab seiner
 * Uhrzeit bis RETRY_WINDOW_MS danach fällig (auch über Mitternacht), ein einmaliger bis ONCE_GRACE_MS danach.
 */
function dueRun(item, now) {
    if (!item.enabled) return null;
    if (item.kind === 'weekly') {
        const m = /^(\d{2}):(\d{2})$/.exec(item.time || '');
        if (!m) return null;
        for (const back of [0, 1]) {
            const at = new Date(now.getFullYear(), now.getMonth(), now.getDate() - back, Number(m[1]), Number(m[2]));
            if (!(item.days || []).includes(isoDay(at)) || !activeInWeek(item, at)) continue;
            const diff = now.getTime() - at.getTime();
            if (diff >= 0 && diff <= RETRY_WINDOW_MS) return { key: `${dayKey(at)}T${item.time}`, at: at.getTime() };
        }
        return null;
    }
    if (item.kind === 'once' && typeof item.at === 'number') {
        const diff = now.getTime() - item.at;
        if (diff >= 0 && diff <= ONCE_GRACE_MS) return { key: `once:${item.at}`, at: item.at };
    }
    return null;
}

/** Ob inzwischen ein späterer Termin derselben Anlage fällig ist: dann gilt nur noch der. */
function supersededBy(item, due, items, now, season) {
    return items.some(other => {
        if (other.id === item.id || other.airconId !== item.airconId || !inSeason(other, season)) return false;
        const later = dueRun(other, now);
        return !!later && later.at > due.at;
    });
}

/**
 * Sofortmeldung über den Telegram-Adapter an alle dort angemeldeten Nutzer (seit 0.5.136).
 * Nimmt die erste laufende Instanz; ohne Telegram-Adapter geschieht nichts. Liefert, ob gesendet wurde.
 */
async function telegram(text, silent) {
    try {
        for (let i = 0; i < 5; i++) {
            const id = `system.adapter.telegram.${i}.alive`;
            if (!existsObject(id)) continue;
            const alive = await getStateAsync(id);
            if (!alive || alive.val !== true) continue;
            sendTo(`telegram.${i}`, 'send', { text, disable_notification: silent === true });
            return true;
        }
    } catch (e) { log(`KlimaPilot Telegram: ${e.message}`, 'warn'); }
    return false;
}

const scheduleText = item => {
    const what = item.quick ? 'Schnell-Timer „Aus in …“' : `Zeitplan ${item.kind === 'once' ? 'einmalig' : item.time}`;
    const action = item.action === 'off' ? 'ausschalten' : `einschalten${item.profileName ? ` mit Profil „${item.profileName}“` : ''}`;
    return `${what}: ${action}`;
};

let scheduleRunning = false;
async function runSchedules() {
    if (scheduleRunning) return;
    scheduleRunning = true;
    try {
        await ensureJsonState(SCHEDULE_CONFIG_ID, 'KlimaPilot – Zeitpläne (werden von KlimaPilot geschrieben)', { enabled: true, items: [] });
        await ensureJsonState(SCHEDULE_STATUS_ID, 'KlimaPilot – Ergebnisse der Zeitpläne', {});
        const config = await readJson(SCHEDULE_CONFIG_ID) || {};
        if (config.enabled === false) return;
        const status = await readJson(SCHEDULE_STATUS_ID) || {};
        const now = new Date();
        const all = await units();
        const season = householdSeason(config, now);
        let changed = false;
        for (const item of config.items || []) {
            // Zeitpläne anderer Jahreszeiten laufen nicht (und werden in der App ausgeblendet).
            if (!inSeason(item, season)) continue;
            const due = dueRun(item, now);
            const previous = status[item.id];
            const unit = all.find(u => u.airconId === item.airconId);
            const name = unit ? unit.name || unit.airconId : 'Klimaanlage';
            const text = scheduleText(item);
            if (!due) {
                // Zeit abgelaufen: nur melden, wenn vorher schon „klappt noch nicht“ gemeldet wurde.
                if (item.enabled && previous && !previous.done && previous.notified && !previous.gaveUp) {
                    previous.gaveUp = true;
                    changed = true;
                    eventLog(name, `${text} – aufgegeben nach ${previous.attempts} Versuchen`);
                    if (now.getTime() - Date.parse(previous.at) < 30 * 60000) {
                        await telegram(`❌ ${name}\n${text}\nEndgültig nicht ausgeführt, die Anlage war die ganze Zeit nicht erreichbar oder hat abgelehnt. Bitte von Hand schalten.`);
                    }
                }
                continue;
            }
            const again = previous && previous.key === due.key ? previous : null;
            if (again && again.done) continue;
            const late = now.getTime() - due.at >= RETRY_FAST_MS;
            // 20 s Luft, damit der Abstand nicht durch Sekundenbruchteile auf 6 min wächst.
            if (again && Date.parse(again.at) - due.at >= RETRY_FAST_MS && now.getTime() - Date.parse(again.at) < RETRY_SLOW_MS - 20000) continue;
            const entry = { key: due.key, at: now.toISOString(), done: false, attempts: (again ? again.attempts || 0 : 0) + 1 };
            if (again && again.notified) entry.notified = true;
            if (again && supersededBy(item, due, config.items, now, season)) {
                entry.attempts--;
                entry.done = true;
                entry.result = 'übersprungen: späterer Zeitplan gilt';
                eventLog(name, `${text} – übersprungen, ein späterer Zeitplan ist jetzt dran`);
            } else if (!unit) {
                entry.result = 'Anlage ist ioBroker nicht bekannt';
            } else {
                try {
                    await execute(unit, item, again && late ? due.at : null);
                    entry.result = 'ok';
                    entry.done = true;
                    eventLog(name, `${text} – ausgeführt${late ? ` (verspätet, Versuch ${entry.attempts})` : ''}`);
                    if (entry.notified) await telegram(`✅ ${name}\n${text}\nJetzt doch ausgeführt.`, true);
                } catch (e) {
                    entry.result = e.message;
                    if (e.skipped) {
                        entry.done = true;
                        entry.result = `übersprungen: ${e.message}`;
                        eventLog(name, `${text} – übersprungen, ${e.message}`);
                    } else {
                        eventLog(name, `${text} – fehlgeschlagen (Versuch ${entry.attempts}): ${e.message}`);
                        log(`KlimaPilot Zeitplan ${item.id} (Versuch ${entry.attempts}): ${e.message}`, 'warn');
                    }
                }
            }
            if (!entry.done && late && !entry.notified) {
                const end = new Date(due.at + (item.kind === 'once' ? ONCE_GRACE_MS : RETRY_WINDOW_MS));
                if (await telegram(`⚠️ ${name}\n${text}\nHat bisher nicht geklappt (${entry.result}). Ich versuche es bis ${pad(end.getHours())}:${pad(end.getMinutes())} Uhr weiter, alle 5 Minuten.`)) entry.notified = true;
            }
            status[item.id] = entry;
            changed = true;
        }
        // Ergebnisse gelöschter Zeitpläne entfernen.
        const ids = new Set((config.items || []).map(i => i.id));
        for (const id of Object.keys(status)) if (!ids.has(id)) { delete status[id]; changed = true; }
        if (changed) await setStateAsync(SCHEDULE_STATUS_ID, JSON.stringify(status), true);
    } catch (e) {
        log(`KlimaPilot Zeitpläne: ${e.message}`, 'warn');
    } finally {
        scheduleRunning = false;
    }
}

// ---------------------------------------------------------------------------------------------
// Nur eine laufende Kopie: Jede Kopie trägt sich beim Start ein; nur die zuletzt gestartete arbeitet.
// Eine zweite Kopie (z. B. versehentlich doppelt angelegt) meldet sich einmal und pausiert.
// ---------------------------------------------------------------------------------------------

const RUN_ID = `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`;
const SELF = `${typeof scriptName !== 'undefined' ? scriptName : '?'} (javascript.${typeof instance !== 'undefined' ? instance : '?'})`;
let duplicateReported = false;

async function claimOwnership() {
    await ensureJsonState(OWNER_ID, 'KlimaPilot – aktive Skriptkopie (intern)', {});
    await setStateAsync(OWNER_ID, JSON.stringify({ id: RUN_ID, script: SELF, startedAt: new Date().toISOString() }), true);
}

async function isOwner() {
    const owner = await readJson(OWNER_ID);
    if (owner && owner.id === RUN_ID) return true;
    if (!owner || !owner.id) {
        // Eintrag fehlt (z. B. gelöscht): diese Laufzeit übernimmt, alle anderen sehen danach eine fremde Kennung.
        await claimOwnership();
        return true;
    }
    // Dasselbe Skript wurde neu gestartet und die alte Laufzeit läuft noch kurz nach: kein Duplikat.
    if (!duplicateReported && owner.script !== SELF) {
        duplicateReported = true;
        log(`KlimaPilot: Eine andere Kopie dieses Skripts ist aktiv (${owner.script}). Diese Kopie ${SELF} pausiert – bitte entfernen.`, 'warn');
        try {
            if (await diagEnabled()) await diagLog('ioBroker-Skript', 'doppelte Kopie pausiert', `${SELF}; aktiv: ${owner.script}`);
        } catch (e) { /* nur Hinweis */ }
    }
    return false;
}

const whenOwner = task => async () => { if (await isOwner()) await task(); };

schedule(`*/${POLL_MINUTES} * * * *`, whenOwner(pollAllEnergy));
schedule('* * * * *', whenOwner(runSchedules));
// Seit 0.5.78 keine eigene Minutenabfrage der Anlagen mehr für die Diagnose: die Erreichbarkeit kommt aus der
// 5-min-Abfrage (pollEnergy), damit die WLAN-Module möglichst wenig belastet werden.
schedule('* * * * *', whenOwner(watchDiagnostics));
schedule('33 * * * *', whenOwner(roomSensorFlush));
// Beim Stoppen (Skript-Aktualisierung, Neustart) noch nicht Gespeichertes sichern. Eine pausierte Kopie
// schreibt nicht, damit sie den neueren Stand der aktiven Kopie nicht überschreibt.
onStop(async done => {
    try {
        const owner = roomSensorUnsaved ? await readJson(OWNER_ID) : null;
        if (owner && owner.id === RUN_ID) await roomSensorFlush();
    } catch (e) { /* Skript endet ohnehin */ }
    done();
}, 5000);
claimOwnership().then(async () => {
    // Start-Eintrag mit kurzer Verzögerung: Beim Aktualisieren aus der App kann die alte Laufzeit noch einen
    // Eintrag schreiben und dabei die Liste ohne diesen überschreiben (Eintrag fehlte seit 28.11. 15:39).
    setTimeout(() => eventLog('ioBroker-Skript', `gestartet (${SELF})`), 15000);
    // Gespeicherte Zustandswechsel vor der ersten Ablesung laden, sonst gilt die Dauer als unbekannt.
    await roomLoadTrack().catch(e => log(`KlimaPilot Raumtemperatur: ${e.message}`, 'warn'));
    watchDiagnostics();
    pollAllEnergy();
    roomStart().catch(e => log(`KlimaPilot Raumtemperatur: ${e.message}`, 'warn'));
});
runSchedules();
