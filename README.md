# LH2GPX für Android

Native App zum [LH2GPX-Webkonto](https://lh2gpx.devroeber.de/), mit dem Ziel desselben Funktionsumfangs wie die iOS-App.

## Aktueller Stand 02.01.2027 (Version 1.6.0, PR #16)

- **Aufnahme:** sieben Profile (1 bis 300 s), Vordergrunddienst. Beendet Android den Prozess, setzt die App dieselbe Strecke fort, auch nach Neustart oder Update (bis 12 Stunden Lücke). Ohne „Immer zulassen“ oder nach einem Startverbot kommt eine Mitteilung.
- **Pause:** in der App, der Mitteilung und im Widget. Sie zählt weder als Zeit noch als Strecke und endet nach 12 Stunden mit der Aufnahme.
- **Stillstand:** GPS-Zittern zählt nicht als Strecke. Eine Aufnahme beginnt stehend, der Weg zählt ab dem festgehaltenen Ort, sobald Tempo, Schritte oder Abstand das Losgehen belegen. Früher gespeicherte Strecken bleiben unverändert. Bisher nur in Simulation und Emulator geprüft.
- **Abschluss:** nach „Beenden“ zeigt ein Blatt Umriss und Werte zum Benennen, Ansehen oder Löschen. Nach 60 Minuten am selben Ort fragt eine Mitteilung, ob die Aufnahme noch läuft (abschaltbar).
- **Daten:** Höhe über dem Meer, Tempo, Genauigkeit. Bei Stillstand mindestens ein Punkt alle zwei Minuten. Vor 1.1.0 gespeicherte Höhen sind Ellipsoidhöhen (in Deutschland etwa 45 m zu hoch).
- **Live:** dauerhafte Warteschlange in der Datenbank. Pakete haben feste IDs und werden mit wachsenden Pausen wiederholt.
- **Webkonto:** Kopplung per QR, automatischer Upload beendeter Strecken nach Zustimmung, Abgleich alle 6 Stunden im Hintergrund, WLAN-Regel, Fotos, Privatzonen, Einheiten.
- **Karte:** füllt die ganze Seite (MapLibre). „Strecken“ wählt Gerät, Webkonto oder alle Wege, „Ebenen“ sortiert Kartenbild, Tempofarben, Heatmap, Fotos und Privatzonen. Ein hochziehbares Blatt zeigt Werte, Profile, Höhenrelief, Abschnitte, Fotos, Teilen und Verwalten, auf breiten Bildschirmen als Spalte. Während der Aufnahme dreht sie sich auf Wunsch in Laufrichtung mit.
- **Zeitraum und Werkzeuge:** Neueste, Alle Wege, Jahr, Monat oder Tag mit Pfeilen zum Nachbarn; „Abspielen“ zeichnet die Wege nacheinander. Linien, Farbe je Jahr oder Heatmap. Messen, Ort suchen, langer Druck für „Wann war ich hier?“ (150 m), Regenradar des Deutschen Wetterdienstes (60 Min. zurück bis 105 Min. voraus).
- **Folgen:** jede Strecke oder geplante Tour liegt blau auf der Karte, mit Restweg in App und Aufnahme-Mitteilung. Ab 50 m daneben (bei ungenauem GPS mehr) vibriert das Handy einmal. Dateien ohne Uhrzeit werden zu Touren.
- **Gleicher Weg:** erkennt Wiederholungen derselben Strecke und zeigt Bestzeit, Schnitt und alle Zeiten ohne Pausen.
- **Kürzen:** Anfang und Ende abschneiden, solange die Strecke weder hochgeladen noch live gesendet ist.
- **Karten offline:** speichert die Straßenkarte des sichtbaren Ausschnitts (OpenFreeMap, hell und dunkel), ohne Relief.
- **Fotos aus Mediathek:** zeigt Fotos mit Aufnahmeort, auf Wunsch nur an eigenen Wegen, ohne Privatzonen und schon übernommene. Erst nach Bestätigung gehen sie verkleinert, mit Zeit und Ort, ins Webkonto.
- **3D:** Strecke abfliegen, Höhenrelief, Jahresgebirge unter Statistik, Tage.
- **Einstellungen** (Konto): neun Bereiche mit je einer Statuszeile. Der Hintergrund-Check prüft Standort, Akku, Mitteilungen und Bewegungserkennung und öffnet die passende Freigabe.
- **Android 16:** die laufende Aufnahme als Live Update mit Balken bis zum nächsten Kilometer. „Jeden Kilometer melden“ ist ab Werk aus.
- **Statistik:** „Dein Jahr“ mit Verlauf gegen das Vorjahr und teilbarem Bild, Rekorde, je Aufnahme mit Abschnitten je Kilometer oder Meile, Tage als Kalender, Wochen- und Monatsziele (im Webkonto, gelten in beiden Apps) und Auswertung des Webkontos, auch offline.
- **Bild teilen:** Strecke und Werte als Bild, Start und Ziel auf Wunsch ausgeblendet, Privatzonen immer.
- **Namen:** Umbenennen wirkt im Webkonto und auf allen Geräten.
- **Widgets:** Aufnahme, Kilometer, Letzte Strecke, Ziele, Aktive Tage, Rückblick.
- **Dateien:** Import von GPX, GeoJSON, KML mit Zeitangaben (`gx:Track`) und Google Takeout, auch direkt aus anderen Apps geöffnet. Export als GPX, GeoJSON, KML und CSV ohne Punkte in Privatzonen.
- **Akku-Automatik** (an): nach 3 Minuten an einem Ort misst GPS nur noch jede Minute, der Bewegungssensor weckt den vollen Takt. Nicht im Profil Präzision.
- **Aufnahme-Protokoll:** Lücken ab 5 Minuten mit Ursache (kein GPS, Standort aus, Freigabe, Energiesparmodus, vom System beendet, Neustart) und Anteil der erfassten Zeit.
- **Verkehrsmittel** (an): Gehen, Laufen, Rad, Auto oder Bahn, Flugzeug aus Tempo und Schrittzähler, nur auf dem Gerät.
- **Automatischer Start** (aus): nachfragen oder starten über die Bewegungserkennung der Google-Play-Dienste. Endet nach 20 Minuten an einem Ort, sendet nichts live, verwirft Wege unter 300 m, wenn sie von selbst endet.
- **Mitteilungen:** dieselbe Liste wie Website und iOS-App ([Vertrag](https://github.com/dev-roeber/lh2gpx_webseite/blob/main/docs/SYNC-API.md)), stündlicher Abgleich. „Heute vor einem Jahr“ und Monatsbericht um 9 Uhr, ohne Webkonto aus den Aufnahmen des Geräts.
- **Schnellstart:** Kachel in den Schnelleinstellungen.

Offen: Abnahme von 1.4.0 bis 1.6.0 auf echten Geräten (Stillstand, Fotos aus Mediathek, Ortssuche, flüssiger Streckenflug, gesperrter Bildschirm über Stunden, Herstellermodi), Werte zu Akku und Lücken, Play-Veröffentlichung. Der Ausbau der Mitteilungen (Woche, Jahr, Ziele, Rekorde, Ruhezeit) ist vorbereitet, aber nicht Teil der App. Geschichte und Planung in der [Roadmap](ROADMAP.md).

## Entwickeln

JDK 17, Android SDK 36, Android 8.0 oder neuer. `./gradlew testDebugUnitTest assembleRelease lintRelease`. Ausgeliefert wird der Release-Build (R8, ohne Umbenennung). Die Actions fahren die App bei jedem Pull Request mit `scripts/emulator-check.py` durch einen Emulator und legen Bilder ab. Mit `SCREENS=1` legt der Oberflächentest Bilder unter `app/build/screens` ab.

| Datei | Aufgabe |
|---|---|
| `Recorder.kt` | Dienst, Wiederaufnahme, Live-Versand |
| `Tracks.kt` | lokale Originale und Live-Warteschlange |
| `Background.kt` | Wächter, Hintergrundabgleich, Neustart |
| `Mirror.kt`, `Web.kt` | Serverkopie und Schnittstelle |
| `Motion.kt`, `AutoStart.kt` | Ruhe, Schritte, Verkehrsmittel, Lücken, automatischer Start |
| `Notices.kt`, `Cards.kt` | Mitteilungen, Schalter und Protokoll |
| `MapPage.kt`, `TrackMap.kt`, `TrackList.kt` | Kartenseite, Karte, Streckenliste |
| `RecordPage.kt`, `StatsPage.kt`, `SettingsPage.kt`, `Checks.kt` | übrige Seiten, Hintergrund-Check |
| `Flight.kt`, `FlightControls.kt`, `Space.kt` | Streckenflug, Relief, Jahresgebirge |
| `Finish.kt` | Abschlussblatt |
| `Explore.kt`, `Radar.kt` | Zeitraum, Abspielen, Werkzeuge, Regenradar |
| `Follow.kt`, `SameWay.kt` | Folgen, Touren, gleiche Wege |
| `OfflineMaps.kt`, `YearView.kt` | Karten offline, Dein Jahr |
| `PhotoImport.kt` | Fotos aus der Mediathek |
| `ShareImage.kt` | geteiltes Bild |
| `Days.kt`, `DaysView.kt` | Tage, Ziele, Abschnitte, Tempofarben |
| `Widgets.kt` | Widgets für den Startbildschirm |
| `TrackIO.kt` | Import und Export |

## Installieren und aktualisieren

Android nimmt ein Update nur mit derselben Signatur an. Die Actions verwenden den festen Schlüssel aus den Secrets `LH2GPX_KEYSTORE` (Base64 der p12-Datei) und `LH2GPX_KEYSTORE_PASSWORD`. Fehlen sie, warnt der Lauf, und die APK lässt sich nicht über eine vorhandene App installieren. **Vor einer Deinstallation Aufnahmen hochladen oder exportieren, sie werden sonst gelöscht.**

## Datenschutz

Aufnahmen bleiben in einer privaten Datenbank auf dem Gerät. Übertragen wird erst nach Kopplung und Zustimmung (Live, automatisch oder einzeln), dann mit allen Koordinaten; Privatzonen wendet der Server an. Trennen löscht die Serverkopie und beginnt einen leeren Datenbestand. Den Geräteschlüssel zusätzlich im Webkonto widerrufen. Kartenbilder kommen von OpenFreeMap, OpenTopoMap, EOX und AWS (Höhen); diese Anbieter sehen den abgerufenen Kartenausschnitt. Das Regenradar lädt Bilder von ganz Deutschland beim Deutschen Wetterdienst, ohne Standort. Die Ortssuche nutzt den Dienst des Handys (meist Google) und sendet ihm den eingegebenen Text.
