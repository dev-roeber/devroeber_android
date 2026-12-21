# LH2GPX für Android

## Aktueller Stand 21.12.2026

**Stand 21.12.2026, 12:42 MEZ:** [PR #5](https://github.com/dev-roeber/devroeber_android/pull/5) gemergt, Main-Code `f7c2ca4b19892d5b7270f8ec5f35663d6987599c`. [Main Android CI](https://github.com/dev-roeber/devroeber_android/actions/runs/50790191934) erfolgreich; signiertes Debug-APK-Artefakt [LH2GPX-debug](https://github.com/dev-roeber/devroeber_android/actions/runs/50790191934/artifacts/17433071607) vorhanden. Keine Play-Veröffentlichung. Web-Release `acd4200`/Schema 29 produktiv.

- O01: bekannte GPS-Genauigkeit wird optional übertragen. Foto-Upload erfindet keine Aufnahmeposition aus dem letzten Streckenpunkt; keine vollständige Foto-/Qualitätsabnahme.
- O02: lesende Web-Importliste im Konto; kein vollständiges natives Jobmanagement.
- O03: kontogetrennter SQLite-Webspiegel, transaktionaler Cursor, Tombstones, wiederaufnehmbare Punktseiten, Privatzonen-Invalidierung, getrennte Originalaufzeichnungen. Spiegel ohne 200.000-Punkte-Limit, Ansicht je Strecke weiterhin max. 200.000 Punkte. Manuelle Uploads mit verschlüsseltem konto-/trackbezogenem Fortschrittsjournal und Präfixhash, 409-Konfliktstatus und begrenzte Wiederholung. Kein vollständiger Hintergrund-Outbox-/Foto-/Statistik-/Settings-Spiegel, keine reale Geräteabnahme.
- O04: sechs feste Profile (Akkuschonend 30 s, Normal 10 s, Sport 5 s, Spaziergang 3 s, Fahrzeug 2 s, Präzision 1 s); individuelle und adaptive Profile, Sensor-/Energie-Engine und vollständige Recovery offen.
- O01–O04 teilweise umgesetzt; O01–O18 bleiben vor R01–R12. Retest des mobilen Browser-Kartenfehlers und physische Integrationsprüfung offen.

Die nachfolgenden Angaben beschreiben die erste Entwicklungsfassung. [Roadmap](ROADMAP.md).

Native Android-App für das [LH2GPX-Webkonto](https://lh2gpx.devroeber.de/). Sebastian hat dieses Repository am 20.12.2026 für die Android-Version des [iOS-Trackers](https://github.com/dev-roeber/iOS-App/tree/652cdc9) bestimmt. Ziel ist derselbe Funktionsumfang und dieselbe Bedienung. Die erste Entwicklungsfassung deckt einen Teil davon ab.

## Erste Schritte

1. Das Projekt in Android Studio öffnen. JDK 17 und Android SDK 35 verwenden. Die App setzt Android 8.0 oder neuer voraus.
2. Mit `./gradlew testDebugUnitTest assembleDebug lintDebug` Tests, Debug-Build und Lint ausführen. Die Debug-APK liegt danach unter `app/build/outputs/apk/debug/`.
3. Unter Aufnahme ein Profil wählen, genauen Standort erlauben und die Aufnahme starten. GPS muss aktiv sein. Die laufende Aufnahme lässt sich in der App oder über die Benachrichtigung beenden.
4. Karte zeigt eine lokale Streckenskizze ohne Hintergrundkarte. Statistik berechnet Strecke, Dauer, mittleres Tempo und Genauigkeit der ausgewählten lokalen Aufnahme.
5. Optional unter Konto einen Einmalcode eingeben, im Browser bestätigen und den App-Abgleich erlauben. Eine beendete Strecke auswählen und den Upload ausdrücklich bestätigen.

## Daten und Grenzen

Punkte bleiben lokal in einer privaten SQLite-Datenbank. Hochladen überträgt sämtliche Koordinaten und Zeitstempel der ausgewählten Strecke an das gekoppelte Webkonto, auch Punkte in Privatzonen. Der Server filtert die Sichtbarkeit. Der Schlüssel liegt verschlüsselt auf dem Gerät. Lokales Entfernen widerruft den Schlüssel auf dem Server nicht. Beim Trennen wechselt die App dauerhaft zu einem leeren lokalen Datenbestand. Bisherige lokale Daten bleiben erhalten, sind in der App danach jedoch nicht mehr erreichbar. Vorher sichern oder einzeln löschen.

Kein automatischer Versand, kein automatisches Wiederanlaufen nach Prozessende. Bei einem teilweise erfolgreichen Upload können bereits bestätigte Pakete im Konto vorliegen. Eine Wiederholung nutzt dieselbe Strecken-ID und dieselben Positionsnummern. Historischer Stand vor dem kontogetrennten Spiegel; heute ist die Darstellung pro Strecke auf 200.000 Punkte begrenzt (siehe aktueller Stand oben). Reale Geräte, Energiebedarf, Kontowechsel und Kopplung sind vor Freigabe zu prüfen. [Roadmap und Abnahme](ROADMAP.md).

## APK zum Ausprobieren

Im Reiter Actions einen erfolgreichen Android-Lauf mit APK-Schritt öffnen und unter Artifacts die ZIP-Datei LH2GPX-debug herunterladen. Die ZIP enthält LH2GPX-debug.apk und SHA256SUMS. Zum Installieren die APK entpacken und auf dem Android-Gerät öffnen. Der Build ist zum Testen signiert. Bei neuer Debug-Signatur kann Android ein Update ablehnen. Vor einer Deinstallation lokale Aufnahmen sichern. Download-Artefakte bleiben 30 Tage verfügbar.
