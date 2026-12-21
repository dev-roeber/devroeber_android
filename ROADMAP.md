# Abgleich mit iOS am 20.12.2026

Referenz ist der Tracker auf `feat/gps-tracker-v0.1` bei `652cdc9` und das [Web-Backend](https://github.com/dev-roeber/LH2GPX_Webseite/tree/5026836/backend/app) bei `5026836`. Der Status beschreibt Quellcode. Eine Geräteabnahme steht aus.

| Bereich | Erste Fassung | Offen bis zur Gleichwertigkeit |
|---|---|---|
| Aufnahme | Drei Profile, GPS-Filter, Vordergrunddienst, SQLite | Einzelpunkt, Höhen und Tempo pro Punkt, Live-Einwilligung, Sendetakt, dauerhafte Warteschlange, Wiederholung, Wiederherstellung |
| Karte | Lokale Streckenskizze und Auswahl | Interaktive Karte, Ebenen, Gelände, Fotos, Privatzonen, Streckendetails und Löschen |
| Statistik | Kennzahlen je lokaler Strecke | Serverstatistik, Jahre, Monate, Wochentage, Rekorde, Orte, Verkehrsmittel und Quellen |
| Konto | Code, geschützter Geräteschlüssel, bestätigter Strecken-Upload | QR-Scan, vollständiger Änderungsfeed, Löschmarker, Vollabgleich, WLAN-Regel, Fotos, Zonen und Einstellungen |
| Dateien | Lokale Aufnahmen | Import von GPX, GeoJSON, KML, Takeout und Export von GPX, GeoJSON, KML, CSV |
| Bedienung | Vier Tabs, Systemdesign | Gelände-Design, Fortschrittsanzeige, TalkBack, Tablet und größere Schrift |

## Abnahmereihenfolge

1. Start, Stopp, gesperrtes Gerät, entzogenes GPS, Prozessende, voller Speicher und lange Offline-Aufnahme testen. Lokales Löschen und Wechsel des getrennten Datenbestands auf Geräten prüfen.
2. Mit Testkonto koppeln, bestätigen, ablehnen und widerrufen. Upload bei 1001 Punkten unterbrechen, wiederholen und Punktanzahl sowie Zeitstempel prüfen.
3. Änderungen, Löschungen und Privatzonen zwischen Android, Web und iOS prüfen. Nach einer Zonenänderung darf keine veraltete Datei in den Export gelangen.
4. Bedienabläufe, Strecken und Statistiken auf beiden Plattformen mit denselben Testdaten vergleichen. Erst danach Veröffentlichung getrennt entscheiden.

## O03/O04 – erste Umsetzung (21.12.2026)
Gesamtstatistik-Pfad vierstellig; kontobezogene, vollständig geprüfte Cursor-Pages; Track-Paging bis GUI-Sicherheitsgrenze 200.000 Punkte, Segment-/Sequenzlücken in Karte und Distanz berücksichtigt; sechs feste Aufnahmeprofile, keine vollständig individuelle Konfiguration. Weitere Arbeiten: persistenter inkrementeller SQLite-Spiegel aus W3, Live-Journal/Retry, Fehleranzeige, Sensoren und adaptive Profile, Integration und reale Gerätetests. Keine Store-Veröffentlichung.

## O03 – zweiter Umsetzungsschritt (21.12.2026)
- W3: kontogetrennter SQLite-Webdatenspiegel mit transaktionalem Cursor, Änderungsjournal, Löschungen und wiederaufnehmbaren Punktseiten; bei Privatzonenänderung werden lokale Strecken invalidiert. Synchronisierte Strecken sind offline lesbar, Originalaufzeichnungen bleiben getrennt. Das Anzeigelimit liegt weiterhin bei 200.000 Punkten pro Strecke; der Spiegel selbst hat dieses Limit nicht.
- Sync-Uploads übermitteln bekannte GPS-Genauigkeit und fordern expliziten Sequenzkonfliktstatus an. Foto-Uploads verwenden nicht mehr die letzte Streckenposition als vermeintlichen Aufnahmeort.
- Robolectric-Tests für Wiederaufnahme, Cursor/Transaktion und Trennung übernommen. Ausstehend: CI, physische Geräteprüfung, automatisch geplante Hintergrundübertragung, lokale Fotodateien, Statistik-/Einstellungsspiegel und vollständiges Sync-Cockpit.
- Web-Importaufträge: lesbare serverseitige Auftragsliste auf dem Konto-Tab. Ausgehende manuelle Track-Uploads erhalten ein verschlüsseltes konto- und trackbezogenes Fortschrittsjournal mit Präfixhash; bestätigte Batches werden beim Wiederanlauf übersprungen, temporäre Fehler begrenzt wiederholt. Vollständige Hintergrund-Outbox und reale Offline-Tests bleiben offen.
