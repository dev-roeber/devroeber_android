# LH2GPX für Android

Native Android-App für das [LH2GPX-Webkonto](https://lh2gpx.devroeber.de/). Sebastian hat dieses Repository am 20.12.2026 für die Android-Version des [iOS-Trackers](https://github.com/dev-roeber/iOS-App/tree/6ca2e5b) bestimmt. Ziel ist derselbe Funktionsumfang und dieselbe Bedienung. Die erste Entwicklungsfassung deckt einen Teil davon ab.

## Entwicklungsstand W3 · 20.12.2026

Nach der Bestätigung unter **Meine Daten → Geräte verwalten** den App-Abgleich erlauben. Live-Empfang ist dafür nicht erforderlich. **Konto → Jetzt abgleichen** lädt Webstrecken, Fotometadaten, Privatzonen, Kontoeinstellungen und die Gesamtstatistik. Auf Wunsch lädt die App auch beim Start oder im Hintergrund Webdaten. WorkManager plant den optionalen Abruf etwa alle sechs Stunden bei ausreichendem Akku und Speicher. Mit WLAN-Regel ist dafür ein ungetaktetes WLAN erforderlich. Android kann den Abruf verschieben. Die Übertragung lokaler Aufnahmen braucht weiterhin eine Bestätigung. Nur WLAN ist voreingestellt. **Webdaten neu laden** verwirft den lokalen Webcache und lädt ihn neu. Bei einem Abbruch den normalen Abgleich wiederholen. Bis zum vollständigen Download bleiben die Webstrecken ausgeblendet.

Die Auswahl bezeichnet lokale Originale und Webkopien getrennt. Löschen im Webkonto betrifft alle verbundenen Geräte. Die lokale Originalaufnahme bleibt erhalten. Fotos werden auf Anforderung geladen. Neue Fotos werden als JPEG ohne EXIF hochgeladen und erhalten das Auswahldatum. Die App kann eine 100-m-Zone am letzten sichtbaren Streckenpunkt anlegen und vorhandene Zonen entfernen. Die Auswahl von Design und Einheit km/mi gilt auch im Webkonto.

## Erste Schritte

1. Das Projekt in Android Studio öffnen. JDK 17 und Android SDK 35 verwenden. Die App setzt Android 8.0 oder neuer voraus.
2. Mit `./gradlew testDebugUnitTest assembleDebug lintDebug` Tests, Debug-Build und Lint ausführen. Die Debug-APK liegt danach unter `app/build/outputs/apk/debug/`.
3. Unter Aufnahme ein Profil wählen, genauen Standort erlauben und die Aufnahme starten. GPS muss aktiv sein. Die laufende Aufnahme lässt sich in der App oder über die Benachrichtigung beenden.
4. Karte zeigt eine lokale Streckenskizze ohne Hintergrundkarte. Statistik berechnet Strecke, Dauer, mittleres Tempo und Genauigkeit der ausgewählten lokalen Aufnahme.
5. Optional unter Konto einen Einmalcode eingeben, im Browser bestätigen und den App-Abgleich erlauben. Eine beendete Strecke auswählen und den Upload ausdrücklich bestätigen.

## Daten und Grenzen

Punkte bleiben lokal in einer privaten SQLite-Datenbank. Hochladen überträgt sämtliche Koordinaten und Zeitstempel der ausgewählten Strecke an das gekoppelte Webkonto, auch Punkte in Privatzonen. Der Server filtert die Sichtbarkeit. Der Schlüssel liegt verschlüsselt auf dem Gerät. Lokales Entfernen widerruft den Schlüssel auf dem Server nicht. Beim Trennen wechselt die App dauerhaft zu einem leeren lokalen Datenbestand. Bisherige lokale Daten bleiben erhalten, sind in der App danach jedoch nicht mehr erreichbar. Vorher sichern oder einzeln löschen.

Kein automatischer Versand, kein automatisches Wiederanlaufen nach Prozessende. Bei einem teilweise erfolgreichen Upload können bereits bestätigte Pakete im Konto vorliegen. Eine Wiederholung nutzt dieselbe Strecken-ID und dieselben Positionsnummern. Lange Strecken werden für die Ansicht vollständig geladen. Reale Geräte, Energiebedarf, Kontowechsel und Kopplung sind vor Freigabe zu prüfen. [Roadmap und Abnahme](ROADMAP.md).

## APK zum Ausprobieren

Im Reiter Actions einen erfolgreichen Android-Lauf mit APK-Schritt öffnen und unter Artifacts die ZIP-Datei LH2GPX-debug herunterladen. Die ZIP enthält LH2GPX-debug.apk und SHA256SUMS. Zum Installieren die APK entpacken und auf dem Android-Gerät öffnen. Der Build ist zum Testen signiert. Bei neuer Debug-Signatur kann Android ein Update ablehnen. Vor einer Deinstallation lokale Aufnahmen sichern. Download-Artefakte bleiben 30 Tage verfügbar.
