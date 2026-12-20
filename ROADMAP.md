# Abgleich mit iOS am 20.12.2026

Referenz ist der Tracker auf `main` bei `6ca2e5b` und das [Web-Backend](https://github.com/dev-roeber/LH2GPX_Webseite/tree/e035735/backend/app) bei `e035735`. Der Status beschreibt Quellcode. Eine Geräteabnahme steht aus.

| Bereich | Erste Fassung | Offen bis zur Gleichwertigkeit |
|---|---|---|
| Aufnahme | Drei Profile, GPS-Filter, Vordergrunddienst, SQLite | Einzelpunkt, Höhen und Tempo pro Punkt, Live-Einwilligung, Sendetakt, dauerhafte Warteschlange, Wiederholung, Wiederherstellung |
| Karte | Streckenskizze, Auswahl, Löschen, Zone am Endpunkt | Interaktive Karte, Ebenen, Gelände, frei platzierte Zonen, Fotomarker und Streckendetails |
| Statistik | Kennzahlen je Strecke und Gesamtstatistik im Webkonto | Jahre, Monate, Wochentage, Rekorde, Orte, Verkehrsmittel und Quellen |
| Konto | Code, Geräteschlüssel, bestätigter Upload, Änderungsfeed mit Löschmarkern, Vollabgleich, WLAN-Regel, optionaler Hintergrundabruf, Fotos auf Abruf, Zonen und Einheiten | QR-Scan, automatische Wiederholung bestätigter Uploads im Hintergrund, vollständige Fotoverwaltung und weitere Einstellungen |
| Dateien | Lokale Aufnahmen | Import von GPX, GeoJSON, KML, Takeout und Export von GPX, GeoJSON, KML, CSV |
| Bedienung | Vier Tabs, Gelände-Design, Hell/Dunkel und System, Aktivitätsanzeige | Detaillierte Fortschrittsanzeige, TalkBack, Tablet und größere Schrift |

## Abnahmereihenfolge

1. Start, Stopp, gesperrtes Gerät, entzogenes GPS, Prozessende, voller Speicher und lange Offline-Aufnahme testen. Lokales Löschen und Wechsel des getrennten Datenbestands auf Geräten prüfen.
2. Mit Testkonto koppeln, bestätigen, ablehnen und widerrufen. Upload bei 1001 Punkten unterbrechen, wiederholen und Punktanzahl sowie Zeitstempel prüfen.
3. Änderungen, Löschungen und Privatzonen zwischen Android, Web und iOS prüfen. Nach einer Zonenänderung darf keine veraltete Datei in den Export gelangen.
4. Bedienabläufe, Strecken und Statistiken auf beiden Plattformen mit denselben Testdaten vergleichen. Erst danach Veröffentlichung getrennt entscheiden.
