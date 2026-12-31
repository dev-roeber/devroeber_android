# LH2GPX für Android

Native App zum [LH2GPX-Webkonto](https://lh2gpx.devroeber.de/), mit dem Ziel desselben Funktionsumfangs wie die iOS-App.

## Aktueller Stand 31.12.2026 (Version 1.1.0)

- **Aufnahme:** sieben Profile (1 bis 300 s), Vordergrunddienst. Beendet Android den Prozess, setzt die App dieselbe Strecke fort, auch nach Neustart oder Update (bis 12 Stunden Lücke). Ohne „Immer zulassen“ oder nach einem Startverbot kommt eine Mitteilung.
- **Daten:** Höhe über dem Meer, Tempo, Genauigkeit. Bei Stillstand mindestens ein Punkt alle zwei Minuten. Vor 1.1.0 gespeicherte Höhen sind Ellipsoidhöhen (in Deutschland etwa 45 m zu hoch).
- **Live:** dauerhafte Warteschlange in der Datenbank. Pakete haben feste IDs und werden mit wachsenden Pausen wiederholt.
- **Webkonto:** Kopplung per QR, automatischer Upload beendeter Strecken nach Zustimmung, Abgleich alle 6 Stunden im Hintergrund, WLAN-Regel, Fotos, Privatzonen, Einheiten.
- **Karte:** Aufnahmen, einzelne Webstrecken und alle Wege eines Jahres, Stile Straßen und Gelände, Höhenprofil, Fotos.
- **Statistik:** je Aufnahme und aus dem Webkonto (Jahre, Monate, Wochentage, Rekorde, Fortbewegung, Orte, Quellen), auch offline aus dem letzten Stand.
- **Dateien:** Import von GPX, GeoJSON, KML mit Zeitangaben (`gx:Track`) und Google Takeout. Export als GPX, GeoJSON, KML und CSV ohne Punkte in Privatzonen.
- **Schnellstart:** Kachel in den Schnelleinstellungen.

Offen: Abnahme auf echten Geräten (gesperrter Bildschirm über Stunden, Herstellermodi), Play-Veröffentlichung. Geschichte und Planung in der [Roadmap](ROADMAP.md).

## Entwickeln

JDK 17, Android SDK 35, Android 8.0 oder neuer. `./gradlew testDebugUnitTest assembleDebug lintDebug`. Mit `SCREENS=1` legt der Oberflächentest Bilder unter `app/build/screens` ab.

| Datei | Aufgabe |
|---|---|
| `Recorder.kt` | Dienst, Wiederaufnahme, Live-Versand |
| `Tracks.kt` | lokale Originale und Live-Warteschlange |
| `Background.kt` | Wächter, Hintergrundabgleich, Neustart |
| `Mirror.kt`, `Web.kt` | Serverkopie und Schnittstelle |
| `TrackIO.kt` | Import und Export |

## Installieren und aktualisieren

Android nimmt ein Update nur mit derselben Signatur an. Die Actions verwenden den festen Schlüssel aus den Secrets `LH2GPX_KEYSTORE` (Base64 der p12-Datei) und `LH2GPX_KEYSTORE_PASSWORD`. Fehlen sie, warnt der Lauf, und die APK lässt sich nicht über eine vorhandene App installieren. **Vor einer Deinstallation Aufnahmen hochladen oder exportieren, sie werden sonst gelöscht.**

## Datenschutz

Aufnahmen bleiben in einer privaten Datenbank auf dem Gerät. Übertragen wird erst nach Kopplung und Zustimmung (Live, automatisch oder einzeln), dann mit allen Koordinaten; Privatzonen wendet der Server an. Trennen löscht die Serverkopie und beginnt einen leeren Datenbestand. Den Geräteschlüssel zusätzlich im Webkonto widerrufen.
