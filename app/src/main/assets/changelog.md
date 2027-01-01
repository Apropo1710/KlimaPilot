# KlimaPilot – Änderungen

Neueste Version oben. Für jede Version braucht es hier einen Eintrag „## <Version> – <Datum>“, sonst bricht der App-Build ab.

## 0.5.142 – 01.01.2027
- Behoben: Nach einem Verbindungsabriss (z. B. Wechsel zwischen WLAN und mobilen Daten) konnte sich die App doppelt mit ioBroker verbinden. Das kostete unnötig Akku und belastete ioBroker.

## 0.5.141 – 01.01.2027
- Neu: Anmeldung am ioBroker mit Benutzer und Passwort. Damit kannst du den WebSocket-Adapter (ws.0) mit einem Passwort schützen. Die Zugangsdaten liegen verschlüsselt auf diesem Handy.
- Eintragen: Einstellungen → „ioBroker-Verbindung“ → „Benutzer und Passwort hinterlegen“.
- Verlangt ioBroker eine Anmeldung oder stimmt das Passwort nicht, fragt KlimaPilot nach. Ein falsches Passwort wird nicht ständig wiederholt, damit ioBroker den Benutzer nicht sperrt.
- Solange in ioBroker kein Passwort eingeschaltet ist, läuft alles wie bisher.

## 0.5.140 – 01.01.2027
- Ordnung in ioBroker: KlimaPilot legt seine Ordner jetzt vollständig an. Der ioBroker-Admin meldet unter „Gesundheit“ dann keine fehlenden Ordner mehr. An deinen Daten und der Bedienung ändert sich nichts.

## 0.5.139 – 31.12.2026
- ioBroker wird entlastet: Die gelernten Werte der Raumthermometer werden nur noch einmal pro Stunde gespeichert statt bei jedem neuen Wert. Anzeige und Lernen laufen unverändert weiter.

## 0.5.138 – 27.12.2026
- Raumtemperatur: Der Dialog mit den gelernten Werten (Antippen von „Innen“) öffnet sich nur noch bei Administratoren. Normale Benutzer sehen weiter Temperatur und Luftfeuchtigkeit, das Antippen bewirkt nichts mehr.

## 0.5.137 – 26.12.2026
- Raumtemperatur: Der gelernte Wert auf der Hauptseite stimmt jetzt besser. Bisher zog die App vom aktuellen Fühler eine bis zu 5 Minuten alte Abweichung ab – sprang der Fühler dazwischen, lag die Anzeige leicht über 1 °C daneben. Jetzt rechnet ioBroker den Wert fertig aus und glättet ihn, denn der Fühler springt mit dem Verdichter, der Raum nicht.
- Treffsicherheit: zeigt zusätzlich die größte Abweichung der letzten 7 Tage und wie oft es 1 °C oder mehr war.
- Passwortfelder haben ein Auge zum Anzeigen des Passworts.
- Einstellungen → „Zeitpläne verwenden“: Die Jahreszeit steht über den Knöpfen, „Übergang“ wird bei großer Schrift nicht mehr abgeschnitten.

## 0.5.136 – 26.12.2026
- Zeitpläne geben nicht mehr nach 10 Minuten auf: Ist die Anlage nicht erreichbar, versucht ioBroker es danach alle 5 Minuten weiter, insgesamt 90 Minuten. Ist inzwischen ein späterer Zeitplan dran oder hast du von Hand geschaltet, entfällt der verspätete.
- Sofortmeldung per Telegram: Klappt ein Zeitplan nach 10 Minuten noch nicht, schickt ioBroker eine Nachricht über den Telegram-Adapter. Eine zweite kommt, wenn es doch noch geklappt hat (lautlos) oder endgültig nicht.

## 0.5.135 – 26.12.2026
- Schalten zuverlässiger: Bricht die Verbindung zur Klimaanlage bei einem Befehl ab, versucht die App es von selbst bis zu dreimal, bevor sie aufgibt.
- Während des Schaltens erscheint unten ein kleiner Hinweis „Wird übertragen …“ (ab dem zweiten Anlauf mit „Versuch 2 von 3“), und der Knopf zeigt „Wird eingeschaltet …“ bzw. „Wird ausgeschaltet …“.
- Klappt es trotzdem nicht, steht dort „Einschalten hat nicht geklappt“ mit dem Grund und „Erneut“ zum Wiederholen. Der Hinweis verschwindet von selbst, wenn die Anlage den gewünschten Stand doch hat, spätestens nach etwa 10 Minuten – oder mit ✕.

## 0.5.134 – 23.12.2026
- Energieansicht: Die mittleren Temperaturen in Woche, Monat, Jahr und Gesamt stimmen jetzt. Bisher blieb der Tageswert ungefähr auf dem Stand vom frühen Morgen stehen. Die letzten rund 30 Tage werden automatisch berichtigt, ältere Tage lassen sich nicht mehr nachrechnen. Verbrauch und Kosten waren nie betroffen.
- Die Energieansicht lädt jetzt von selbst neu: alle 5 Minuten und sobald du die App wieder öffnest. Bisher zeigte sie den alten Stand, bis man sie schloss und neu öffnete.

## 0.5.133 – 21.12.2026
- Die Benachrichtigung „Filter reinigen“ nennt jetzt den richtigen Weg: nach dem Reinigen in den Einstellungen unter „Filter-Erinnerung“ auf „Gereinigt“ setzen (der Knopf „Erledigt“ auf der Anlagenseite ist seit 0.5.132 weg).

## 0.5.132 – 20.12.2026
- Filter-Erinnerung dezenter: Statt des großen orangen Balkens auf der Anlagenseite erscheint jetzt nur ein kleines Besen-Symbol am Raum-Knopf oben (bei mehreren Anlagen in einem Raum auch am Knopf der Anlage). So siehst du es auch, wenn gerade ein anderer Raum offen ist.
- Das Symbol bleibt, bis du den Filter in den Einstellungen unter „Filter-Erinnerung“ auf „Gereinigt“ setzt.

## 0.5.131 – 19.12.2026
- Updates installieren sich jetzt auf eine neue Art: Die Frage nach „Apps unbekannter Herkunft“ sollte nicht mehr bei jedem Update kommen. Nur die Prüfung durch Google Play Protect bleibt.
- KlimaPilot schließt sich beim Update kurz. Danach kommt die Nachricht „KlimaPilot wurde aktualisiert“, und wo das Handy es erlaubt, öffnet sich die App von selbst wieder.
- Dieses eine Update kommt noch auf dem alten Weg, ab dem nächsten gilt der neue.

## 0.5.130 – 19.12.2026
- Gekoppelte Handys zeigen jetzt den richtigen Namen: Unter „Geräte koppeln“ → „Gekoppelt“ steht der Name des anderen Handys (vorher „KlimaPilot-Gerät“ oder der eigene Name). Jedes Handy schickt seinen Namen beim Abgleich mit – bestehende Kopplungen werden dadurch automatisch richtig, neu koppeln ist nicht nötig. Dafür müssen beide Handys diese Version haben.
- „Name dieses Geräts“ wird gespeichert und ist anfangs der Name des Handys aus den Android-Einstellungen.

## 0.5.129 – 19.12.2026
- Handywechsel: Bei einer Datenübertragung auf ein neues Handy (z. B. Xiaomi-Datenübertragung) oder beim Wiederherstellen eines Backups nimmt KlimaPilot jetzt Einstellungen, Konten, Klimaprofile, Räume und die Verbindung zu den Klimaanlagen mit. Nicht übertragen wird die Kopplung mit anderen Handys – die richtest du auf dem neuen Handy einmal neu ein. Wirkt ab der nächsten Übertragung, die von dieser Version aus gemacht wird.

## 0.5.128 – 13.12.2026
- Raumtemperatur-Lernen genauer: An deinen geteilten Lerndaten nachgerechnet trifft der gelernte Wert jetzt im Schlafzimmer ±0,33 statt ±0,38 °C und im Büro ±0,45 statt ±0,54 °C. Neuere Messwerte zählen dafür mehr als ältere (gelöscht wird nichts – fällt das Raumthermometer aus, bleibt das zuletzt Gelernte voll erhalten), und das Skript berücksichtigt, wie lange die Anlage schon läuft. Außerdem prüft es, ob ein über eine Stunde geglätteter Fühlerwert besser trifft, und nimmt ihn nur dann.

## 0.5.127 – 13.12.2026
- Raumtemperatur-Dialog (nur Admin): neuer Knopf „Lerndaten teilen“. Er holt alle gesammelten Messwerte, die Treffsicherheit und den Lernstand aus ioBroker und gibt sie als Datei über das Teilen-Menü weiter – zum Auswerten, wie sich das Lernen weiter verbessern lässt.

## 0.5.126 – 13.12.2026
- Raumtemperatur → Treffsicherheit: zeigt jetzt zusätzlich, wie weit der gelernte Wert in jeder Lage und zu jeder Tageszeit danebenliegt (letzte 7 Tage, größter Fehler zuerst). So sieht man, ob sich der Fehler an einer Stelle häuft – dann lässt sich dort gezielt nachbessern – oder gleichmäßig verteilt ist.

## 0.5.125 – 07.12.2026
- Einstellungen → App-Version: neuer Schalter „Beim App-Start nach Updates suchen“. Ist er aus, erscheint beim Start kein Update-Hinweis mehr. Die Kachel selbst zeigt ein neues Update trotzdem sofort an, sobald man sie öffnet. Der Schalter gilt nur für dieses Handy.

## 0.5.124 – 07.12.2026
- Raumtemperatur-Dialog: Lange Lage-Namen wie „Aus, kürzlich abgeschaltet (nach Heizen)“ brechen jetzt bündig um, statt mit der zweiten Zeile nach links zu rutschen.

## 0.5.123 – 07.12.2026
- Raumtemperatur-Lernen: Heizen und Kühlen lernen jetzt getrennt. Bisher rechnete das Skript ein einziges Modell aus allen Werten – kämen im Sommer Kühlwerte dazu, würde der gelernte Wert fürs Heizen wieder ungenauer. Jetzt gibt es je Klimaanlage ein Modell fürs Heizen und eins fürs Kühlen; die Winterwerte bleiben unverändert und gelten nächsten Winter wieder. Alle bisherigen Werte werden automatisch richtig zugeordnet, nichts geht verloren.
- Raumtemperatur-Dialog: zeigt, welches Modell gerade gilt („Heizen: …“ bzw. „Kühlen: …“), und die Lagen „Aus“ tragen jetzt den Modus („Aus (nach Heizen)“), damit Sommer- und Winterwerte sich nicht gegenseitig verdrängen.
- Sicherung: Die Werte vom Raumthermometer werden jetzt wie die eingetragenen Werte auf den Handys gesichert und bei Verlust in ioBroker zurückgeschickt.

## 0.5.122 – 06.12.2026
- ioBroker-Skript in Ordnern: Das KlimaPilot-Skript darf jetzt in einem Ordner liegen (z. B. „App“). Die App findet es dort und aktualisiert es an seinem Platz. Bisher suchte sie es nur direkt unter „common“ – nach dem Verschieben kam kein Update mehr an.
- ioBroker-Skript aktualisieren: Scheitert das Einspielen, nachdem das alte Skript schon angehalten wurde, startet die App das alte Skript sofort wieder – Zeitpläne laufen also weiter. Die Fehlermeldung nennt jetzt den Schritt, an dem es hängt, und die App wartet länger auf ioBroker (45 s statt 20 s).

## 0.5.121 – 06.12.2026
- Luftfeuchtigkeit: wurde nicht angezeigt, wenn sie sich länger nicht geändert hatte (der Shelly-Adapter erneuert dann ihren Zeitstempel nicht). Sie gilt jetzt als aktuell, solange sich der Shelly meldet.

## 0.5.120 – 06.12.2026
- Luftfeuchtigkeit: Hat ein Raum ein Shelly-Raumthermometer, steht unter „Innen“ jetzt auch die Luftfeuchtigkeit (💧). Ohne Shelly oder ohne aktuelle Meldung wird nichts angezeigt. Keine zusätzlichen Anfragen an die Klimaanlagen.
- Geräte koppeln: Gekoppelte Handys stehen jetzt in der Liste und lassen sich einzeln entfernen (mit Rückfrage).
- Raumtemperatur-Lernen: Das Skript prüft vier zusätzliche Einflüsse (Lüfter in der Pause, Fühlertrend beim Heizen und in der Pause, Außentemperatur im Betrieb) mit den echten Messwerten und nimmt sie nur, wenn die Vorhersage damit besser trifft. Welche genutzt werden, steht im Raumtemperatur-Dialog.
- Intern: Fehlerfälle beim Koppeln (Abbruch, Zeitüberschreitung, Verbindungsabbruch, ungültige oder wiederholte Nachrichten) sind jetzt durch Tests abgedeckt.

## 0.5.119 – 05.12.2026
- ioBroker-Skript: Meldet ein Shelly-Raumthermometer einen neuen Wert, gibt das Skript ihn sofort an die App weiter. Bisher kam er erst mit der nächsten 5-min-Runde, die Anzeige hing dadurch bis zu ~6 Minuten hinterher. Keine zusätzlichen Anfragen an die Klimaanlagen, am Lernen ändert sich nichts. Skript in ioBroker aktualisieren.

## 0.5.118 – 04.12.2026
- Eco-Versuch: Ist „Befehle im Detail mitschreiben“ an, schreibt die App jeden neuen Zustand aus der normalen Abfrage als Rohbytes ins Verbindungsprotokoll („Zustand“). Damit lässt sich prüfen, ob die Anlage ECONOMY irgendwo meldet. Keine zusätzlichen Anfragen.
- Raumtemperatur-Dialog: Überschrift heißt jetzt „Treffsicherheit des gelernten Werts“.

## 0.5.117 – 04.12.2026
- Verbindungsprotokoll: Die Liste ist höchstens halb so hoch wie der Bildschirm und darin scrollbar – wie das Ereignisprotokoll. Es werden jetzt alle Einträge angezeigt, nicht nur die neuesten 60.
- ioBroker-Skript: Antwortet ein WLAN-Modul leer (kommt mit Firmware 033/222 einige Male am Tag vor), versucht das Skript den Befehl nicht mehr zusätzlich über das alte HTTP – das war eine überflüssige Anfrage an die Anlage.
- Das Skript merkt sich dauerhaft, dass die Module HTTPS sprechen. Nach einem Neustart fragt es nicht mehr zuerst über HTTP.
- Eine leere Antwort beim Abfragen zählt nicht mehr als Ausfall; die nächste Abfrage holt den Stand.

## 0.5.116 – 04.12.2026
- Raumtemperatur-Dialog: neuer Bereich „Treffsicherheit ohne Raumthermometer“ (zugeklappt). Er zeigt, wie weit der gelernte Wert danebengelegen hätte – für die letzten 24 Stunden, 7 Tage und je Tag, mit Tendenz (eher zu warm oder zu kalt).
- Verglichen wird nur mit frischen Werten des Shellys (höchstens 10 Minuten alt) und mit dem Lernstand vor dieser Meldung – ein ehrlicher Test. Die Zählung beginnt mit diesem Update; keine zusätzlichen Abfragen an die Anlagen.

## 0.5.115 – 04.12.2026
- Filter-Erinnerung zählt jetzt die Laufzeit statt der Kalendertage: Ein Betriebstag sind 24 Stunden Betrieb. Läuft eine Anlage nur halbe Tage (z. B. Büro nachts aus), kommt die Erinnerung entsprechend später. Angezeigt wird weiter in Tagen.
- Eine schon bestätigte Reinigung wird anteilig umgerechnet, du musst nichts neu bestätigen.
- Benachrichtigung „Raumthermometer: Batterie schwach oder meldet sich nicht“ – verständlichere Beschriftung.

## 0.5.114 – 03.12.2026
- Diagnose: „Leeren“ im Ereignisprotokoll leert jetzt auch die Einträge des ioBroker-Skripts. Bisher verschwanden nur die des Handys, und die Liste sah danach unverändert aus.
- Verbindungs- und Ereignisprotokoll laden beim Aufklappen neu aus ioBroker. Seit die Protokolle eigene aufklappbare Kacheln sind, kamen neue Einträge erst mit „Aktualisieren“.

## 0.5.113 – 03.12.2026
- „Befehle im Detail mitschreiben“ gilt jetzt auch für das ioBroker-Skript: Schreibbefehle der Zeitpläne und Fehler werden mit gesendetem Befehl, Dauer bis zur Antwort oder zum Abbruch und der Antwort ins Verbindungsprotokoll geschrieben. Keine zusätzlichen Anfragen an die Anlagen. Anlass: Die Schlafzimmer-Anlage bricht die Antwort beim Schalten öfter ab („socket hang up“), führt den Befehl aber aus.
- Zeitpläne: Die Fehlermeldung zeigt jetzt, wann der Versuch war („Letzter Versuch am 02.12. 20:00 fehlgeschlagen: …“).

## 0.5.112 – 03.12.2026
- Popups (z. B. Raumtemperatur): Die Knöpfe unten („Schließen“, „Speichern“ …) liegen nicht mehr hinter der Navigationsleiste. Der Abstand zu Status- und Navigationsleiste wird jetzt gemessen, wie schon bei den Vollbild-Seiten.

## 0.5.111 – 03.12.2026
- Raumtemperatur-Dialog (nur Administrator): „Alle eingetragenen Werte löschen“, sobald ein Raumthermometer mitlernt. Mit Rückfrage. Gelöscht wird in ioBroker und in der Sicherung auf dem Handy; aus Sicherungen anderer Handys kommen die alten Werte nicht zurück. Danach lernt KlimaPilot nur noch aus dem Shelly.

## 0.5.110 – 03.12.2026
- Lernen aus dem Shelly: Ein Shelly-Wert ist nur direkt nach seiner Meldung genau, danach kann der Raum schon bis knapp 0,5 °C abweichen, ohne dass der Shelly meldet. Paare mit frischem Wert (bis 10 Minuten alt) zählen jetzt voll, ältere schwächer (nach einer Stunde nur noch ein Fünftel). Eingetragene Werte zählen weiter voll.
- Nur das ioBroker-Skript ist geändert; die App spielt es beim nächsten Start selbst ein.

## 0.5.109 – 03.12.2026
- Neue Einstellungskachel „Raumthermometer“ (nur Administrator): Shelly je Klimaanlage auswählen – automatisch nach Raumname, ein bestimmter Shelly oder keiner.
- Dort schaltbar: „Gelernten Wert zum Vergleich zeigen“ (Standard aus). Unter „Innen“ steht dann klein, was ohne Shelly angezeigt würde, und die Differenz.
- Neue Benachrichtigung „Raumthermometer“: Batterie unter 20 % oder länger als 3 Stunden keine Meldung. Wie die anderen Benachrichtigungen einzeln abschaltbar.

## 0.5.108 – 03.12.2026
- Raumthermometer (Shelly H&T): Meldet sich im Raum ein Shelly, zeigt „Innen“ dessen echten Wert. Hat er sich länger als gut 2 Stunden nicht gemeldet, gilt wieder der gelernte Wert.
- Das ioBroker-Skript lernt jetzt selbst aus dem Shelly: Bei jeder ohnehin laufenden 5-Minuten-Abfrage wird der Fühler der Anlage mit dem letzten Shelly-Wert gepaart – keine zusätzlichen Abfragen an die Anlagen. Die eingetragenen Werte bleiben getrennt erhalten.
- Der Shelly wird automatisch über den Raumnamen im Gerätenamen gefunden (z. B. „Büro“); sonst lässt er sich in ioBroker unter roomTemp.sensors zuordnen.
- Im Raumtemperatur-Dialog: Wert, Alter und Batteriestand des Shellys, Warnung unter 20 % Batterie.

## 0.5.107 – 02.12.2026
- Schlafzimmer mit neuer Firmware: Die Anlage führt Befehle offenbar aus, schickt aber eine kaputte Antwort. App und ioBroker-Skript lesen danach die Anlage zurück – steht sie wie gewünscht, gilt der Befehl als ausgeführt.
- Neu in Diagnose → Verbindungsprotokoll: „Befehle im Detail mitschreiben“ (nur dieses Smartphone, abschaltbar). Zeigt, was genau gesendet wurde und was die Anlage geantwortet hat.

## 0.5.106 – 02.12.2026
- Neue Firmware: App und ioBroker-Skript melden sich jetzt vor dem ersten Befehl einmal im neuen Format bei der Anlage an, statt erst auf eine Ablehnung zu warten.
- Das Skript lässt zwischen zwei Anfragen an dieselbe Anlage mindestens gut 1 Sekunde Pause. Vorher kam der Befehl direkt nach dem Auslesen – das verträgt das WLAN-Modul schlecht.
- Anlass: Der Zeitplan um 20:00 im Schlafzimmer ist zehnmal mit „socket hang up“ abgebrochen.

## 0.5.105 – 02.12.2026
- Horizontale Lamellen: Die gerade nicht gewählten Stellungen sind wie bei der vertikalen Lamelle blass angedeutet.
- Diagnose: Firmware, Verbindungsprotokoll und Ereignisprotokoll sind jetzt Kacheln in derselben Farbe mit Rahmen statt weißer Kästen.
- „Verbindungen protokollieren“ steht jetzt in der Kachel Verbindungsprotokoll.
- Das Ereignisprotokoll lässt sich mit „Ereignisse protokollieren“ abschalten – auf allen Smartphones und im ioBroker-Skript.
- Neu: dieser Changelog in den Einstellungen.

## 0.5.104 – 02.12.2026
- Lüfter und Lamellen mit neuen Bildchen nach Vorbild der Original-App; horizontal mit zwei Lamellen links und rechts.
- Die horizontalen Stellungen heißen jetzt richtig (Links-Links bis Rechts-Links) – gesteuert wurde schon immer richtig, nur die Namen stimmten nicht.
- Profil- und Zeitplan-Editor zeigen dieselben Bildchen.

## 0.5.103 – 02.12.2026
- Lüfter und Lamellen auf der Hauptseite als Bildchen mit ‹ ›. Mehrere Tipps werden zu einem Befehl zusammengefasst.

## 0.5.102 – 02.12.2026
- Auch die Kacheln in „Systemeinstellungen“ und „Diagnose“ lassen sich verschieben.
- Verbindungsprotokoll zum Aufklappen.

## 0.5.101 – 02.12.2026
- Kacheln in den Einstellungen per langem Drücken und Ziehen anordnen.
- Firmware-Kachel zum Aufklappen.
- Rückfrage vor dem Löschen eines Zeitplans.

## 0.5.100 – 01.12.2026
- Unterstützung der neuen Modul-Firmware (033/222). App und Skript erkennen sie selbst.
- Systemeinstellungen und App-Version im selben Blau wie die übrigen Kacheln.

## 0.5.99 – 01.12.2026
- Diagnose zeigt die Firmware der WLAN-Module.

## 0.5.97 – 29.11.2026
- Profil-Editor: „Lüfter mit ändern“ ist standardmäßig aus, damit Eco erhalten bleibt.

## 0.5.95 – 29.11.2026
- Befehle ändern die Lüfterstufe nur noch, wenn sie sich wirklich ändert – Eco bleibt sonst an.
