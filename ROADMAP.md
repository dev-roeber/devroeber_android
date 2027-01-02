# Stand 02.01.2027 (Version 1.6.0)

| Version | Inhalt |
|---|---|
| 1.1.0 (PR #8) | Wiederaufnahme, dauerhafte Live-Warteschlange, Hintergrundabgleich, Import und Export |
| 1.2.0 (PR #9) | Akku-Automatik, Protokoll, automatischer Start, Verkehrsmittel, gemeinsame Mitteilungen |
| 1.3.0, 1.3.1 (PR #10 bis #12) | Pause, Abschnitte, Tage, Ziele, Heatmap, Widgets, neues App-Icon |
| 1.4.0 (PR #13) | Karte und Einstellungen neu, Streckenflug, Höhenrelief, Jahresgebirge, Android 16 |
| 1.5.0 (PR #14) | GPS-Zittern zählt nicht, Abschlussblatt, Zeiträume und Werkzeuge der Karte, Regenradar, Fotos aus Mediathek |
| 1.6.0 (PR #16) | Wegen und Touren folgen, gleiche Wege vergleichen, Kürzen, Dein Jahr, Karten offline |

Offen: Abnahme auf echten Geräten (1.4.0 bis 1.6.0 liefen bisher nur im Emulator und in Tests), Play-Veröffentlichung, Wear OS, Ausbau der Mitteilungen (von Sebastian zurückgestellt). O01 bis O04 gelten weiter als teilweise umgesetzt.

# Umsetzung 31.12.2026 (Version 1.1.0, historisch)

Erledigt: Wiederaufnahme nach Prozessende und Neustart, dauerhafte Live-Warteschlange, automatischer Upload und Hintergrundabgleich (O03/O04), Statistik mit Diagrammen und Offline-Stand (O10), Übersicht aller Wege und Höhenprofil (O06), Import und Export in allen Formaten der iOS-App (O02/O14), Fotozeit und -ort aus den Metadaten und Galerie (O13).
Damals offen: Geräteabnahme, adaptive Profile, Startbildschirm-Widget, 3D-Ansicht und Heatmap in der App. Bis auf die Geräteabnahme seitdem gebaut.

# Abgleich mit iOS am 20.12.2026 (historisch)

## Statusabgleich 21.12.2026 (historisch)

**Stand 21.12.2026, 12:42 MEZ:** [PR #5](https://github.com/dev-roeber/devroeber_android/pull/5) gemergt, Main-Code `f7c2ca4b19892d5b7270f8ec5f35663d6987599c`. [Main Android CI](https://github.com/dev-roeber/devroeber_android/actions/runs/50790191934) erfolgreich; signiertes Debug-APK-Artefakt [LH2GPX-debug](https://github.com/dev-roeber/devroeber_android/actions/runs/50790191934/artifacts/17433071607) vorhanden. Keine Play-Veröffentlichung. Web-Release `acd4200`/Schema 29 produktiv.

- O01: bekannte GPS-Genauigkeit wird optional übertragen. Foto-Upload erfindet keine Aufnahmeposition aus dem letzten Streckenpunkt; keine vollständige Foto-/Qualitätsabnahme.
- O02: lesende Web-Importliste im Konto; kein vollständiges natives Jobmanagement.
- O03: kontogetrennter SQLite-Webspiegel, transaktionaler Cursor, Tombstones, wiederaufnehmbare Punktseiten, Privatzonen-Invalidierung, getrennte Originalaufzeichnungen. Spiegel ohne 200.000-Punkte-Limit, Ansicht je Strecke weiterhin max. 200.000 Punkte. Manuelle Uploads mit verschlüsseltem konto-/trackbezogenem Fortschrittsjournal und Präfixhash, 409-Konfliktstatus und begrenzte Wiederholung. Kein vollständiger Hintergrund-Outbox-/Foto-/Statistik-/Settings-Spiegel, keine reale Geräteabnahme.
- O04: sechs feste Profile (Akkuschonend 30 s, Normal 10 s, Sport 5 s, Spaziergang 3 s, Fahrzeug 2 s, Präzision 1 s); individuelle und adaptive Profile, Sensor-/Energie-Engine und vollständige Recovery offen.
- O01–O04 teilweise umgesetzt; O01–O18 bleiben vor R01–R12. Retest des mobilen Browser-Kartenfehlers und physische Integrationsprüfung offen.

Die nachfolgende Planung und die historischen Umsetzungsschritte bleiben erhalten.

## Ergänzende plattformübergreifende Optimierungs-Roadmap O01–O18 · 21.12.2026

**Nutzerentscheidung, 21.12.2026:** Alle O01–O18 sind geplante Entwicklungsarbeiten und werden **vor R01–R12** priorisiert. Vollständige gemeinsame [Optimierungs- und Erweiterungsplanung O01–O18](https://github.com/dev-roeber/LH2GPX_Webseite/blob/a75a31ba2d6635edd09d0ad7fb599dd2f9911551/ROADMAP.md) im Web-Roadmap-[PR #110](https://github.com/dev-roeber/LH2GPX_Webseite/pull/110); der Obsidian-Projektstand bleibt kanonisch. Bestehende Anforderungen, frühere Pakete und Historie behalten; überschneidende R-Arbeiten einmal im jeweiligen O-Paket umsetzen und nachweisen. Kritische Sicherheit, Datenintegrität, Datenschutz und notwendige API-/Migrationsvoraussetzungen nicht aufschieben. Keine Implementierungs-, Merge-, Deployment- oder Release-Freigabe. Prüfgrundlage des vorangegangenen Audits: Web fae20c7, iOS 53044e1, Android 8266729. Vor Paketstart aktuellen Main-/Entwicklungsbranch, API-Vertrag, CI und Vault vergleichen.

### Android-Arbeitsumfang (geplant)

| Paket | Beitrag der Android-App |
|---|---|
| O01 | GPS-Qualität, Sensorfelder, Quellen, Zeitstempel und Segmente verlustfrei erhalten, markierte Qualitätsprobleme und Originalvergleich. |
| O02 | Importformate und serverseitigen Jobstatus, Vorschau, Fortschritt, Diagnostik, Wiederaufnahme und Bestandsvergleich in der App. |
| O03 | W3 selektiv integrieren; persistenter SQLite-Spiegel je Konto, Delta-Feed mit Cursor, Point-Paging inklusive Segment/Sequenz, Löschmarker, stabile IDs, Konflikt- und Retrylogik, WLAN/Mobilfunk, Sync-Cockpit. |
| O04 | Sieben adaptive Profile, zusätzliche Sensorwerte, Energie-/Speicherbudget, zuverlässige Offline-Aufzeichnung und Recovery; unabhängige Versandjournale. |
| O05 | Telemetrie, Live-Status, Verbindungs-/Aufzeichnungslücken, mehrere Geräte, getrennte Zustimmung und Freigaben. |
| O06 | Bestehende native Kartendarstellung erhalten/erweitern, progressive Daten, Serverfilter, Zeitachse/Höhenprofil, Stile, Vergleich und Suche; schwächere Geräte entlasten. |
| O07 | 3D- und Jahresrückblick-Daten mit Web abstimmen, adaptive geeignete App-/Webdarstellung, reduzierte Bewegung und reale Hardwareabnahme. |
| O08 | Getrennte Heatmap-Aggregationen (Punktdichte, Dauer, Besuch, Strecke etc.), Filter und Vergleich anhand gemeinsamer serverseitiger Daten. |
| O09 | Tage/Kalender/Zeitachse, Aufenthalte, Bewegungskorrektur, Lücken, Wetter, Höhenprofil, Fotos und Kartenbezug. |
| O10 | Gemeinsame Statistik mit Diagrammen, Drill-down, Offline-/Cache-Status, Zeitzone und keine Doppelzählung. |
| O11 | Orte/Regionen, Reisen, Rekorde, Berichte und definierte geografische Entdeckungsmaße; optionale KI datenschutzgerecht. |
| O12 | Historische Wetterintegration für ursprünglichen Ort/Zeitpunkt, Einheiten/Provenienz und geeignete Sensoren; keine erfundenen Daten. |
| O13 | Tatsächliche EXIF-Zeit/GPS verwenden, fehlende Werte kennzeichnen, manuelle Korrektur, optimierter Bild-Upload, Galerien, Alben, Notizen/Favoriten und Sync. |
| O14 | Auswahl-/Filterexport, gemeinsame Serverjobs, Freigabevorschau, Privatzonen, Ablauf, Widerruf und keine veralteten Exporte. |
| O15 | Konto- und Gerätespeicher isolieren, Rechte/Sitzungen, Löschungen, Zonen/Cache-Invalidierung und segmenttreue Ansichten/Exporte. |
| O16 | Gelände in Material 3 erhalten, gemeinsame Begriffe, Tablet, große Schrift, TalkBack, reduzierte Bewegung, Fortschritts-/Fehlerzustände und anpassbares Dashboard. |
| O17 | App-Vorschauen, konsistente Hilfen und Release Notes; kein Marketingtracking privater GPS-/Kontoaktivität. |
| O18 | Gemeinsame API-Verträge, Integrations-/Last-/Offline-/Upgrade-/Datenschutz- und Gerätetests, datensparsame Diagnose. |

### Android-spezifische Umsetzungsvoraussetzungen

- O03: im Audit bei `8266729` festgestellte Punkte vor Ausführung erneut prüfen: Jahres-Gesamtstatistik `/sync/stats/0` gegen vereinbarten Caddy/API-Pfad (Gesamtjahr gemäß Vertrag); lange Tracks vollständig paginieren statt auf 5.000 Punkte abschneiden; Segment- und Sequenzinformation bewahren; keine abgeschnittenen Snapshots als vollständigen Erfolg speichern. Kontenwechsel und Löschmarker testen.
- O03/O04: Live-Puffer persistent, stabile Batch-IDs, Fehler/Timeout/HTTP-Ausfall/Netzwechsel wiederholbar; keine unbemerkte Begrenzung oder Verwerfung ausstehender Punkte. Dauerhafte SQLite-Quellen und Sendebestätigungen sichern; WLAN-Regel systemweit einheitlich.
- O04: persistenter Tracking-Vordergrunddienst, geeignete WorkManager-Hintergrundübertragung, Benachrichtigung mit Aufzeichnungsdauer/Distanz und Start/Stopp, Homescreen-Widget. Wear OS optional später. Physische Geräte und Betriebssystem-Grenzen respektieren.
- O13: Fotozeit/-ort aus tatsächlichen Metadaten oder expliziter Korrektur, nicht unbesehen aktuelle Zeit/letzten GPS-Punkt einsetzen; EXIF-Bereinigung für Weitergabe getrennt von Herkunftszuordnung.
- Abnahme auf echten Android-Handys/Tablets: 24 Stunden Offline unter dokumentierten OS-Bedingungen, Prozessende, Entzug von Rechten, geringer Speicher, Netzwechsel, Energie und lange Strecken, Wiederholung, kein Verlust bestätigter Punkte, keine Duplikate oder unzulässigen Koordinaten. Signierte Debug-APK/CI allein sind kein Store-Release und keine Geräteabnahme.

**Umsetzungsfolge:** 1 O01/O02/O03/O04/O15/O18; 2 O05/O06/O08/O09/O10/O14; 3 O07/O11/O12/O13; 4 O16/O17. Design, Barrierefreiheit und Tests fortlaufend. Danach verbleibende R01–R12-Arbeiten/Release-Abnahme.

---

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
