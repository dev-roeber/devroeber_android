package de.roeber.lh2gpx

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.sin

/** Opens every tab with sample data. Pictures go to build/screens when SCREENS is set. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h1900dp-xhdpi")
class ScreensTest {
    private val rule = createAndroidComposeRule<MainActivity>()
    private val data = object : ExternalResource() {
        override fun before() {
            val app: Application = RuntimeEnvironment.getApplication()
            Web.use(app.getSharedPreferences("plain-test", Context.MODE_PRIVATE).also { it.edit().putString("key", "x").commit() })
            val hour = 1_766_300_400_000L
            Tracks.get(app, "initial").import("Runde ums Meer", (0 until 400).map {
                Fix(hour + it * 10_000L, 53.19 + sin(it / 60.0) * 0.02, 8.0 + it * 0.0001, 5f, 12 + sin(it / 30.0) * 9, speed = 4f)
            })
            Tracks.get(app, "initial").import("Runde gestern", (0 until 400).map {
                Fix(hour - 86_400_000 + it * 9_000L, 53.19 + sin(it / 60.0) * 0.02, 8.0 + it * 0.0001, 5f, 12.0, speed = 4f)
            })
            Notices.add(app, Notice("memory:2026-12-31", "Heute vor einem Jahr", "Mi, 31.12.2025: 12,3 km unterwegs.", "day=2025-12-31", System.currentTimeMillis() - 1000))
            val id = "11111111-2222-3333-4444-555555555555"
            Mirror.get(app, "initial").run {
                refresh(false, { JSONObject().put("cursor", "1.track.$id").put("more", false).put("changes", JSONArray().put(
                    JSONObject().put("kind", "track").put("id", id).put("deleted", false).put("first", hour).put("last", hour + 30_000).put("points", 3)))
                }, { JSONArray("[[0,0,$hour,53.1,8.2,5],[0,1,${hour + 10_000},53.11,8.2,9],[0,2,${hour + 20_000},53.12,8.21,20]]") })
                saveStats(0, JSONObject("""{"year":0,"metres":48210000,"seconds":4200000,"climb":61200,"down":60100,"points":240112,"tracks":1204,
                    "active_days":903,"per_active_day":53388,"photos":12,"streak":31,"current_streak":4,"best_month":7,
                    "years":{"2023":9100000,"2024":15300000,"2025":12800000,"2026":11010000},
                    "months":[3e6,2.5e6,4e6,4.1e6,5e6,5.2e6,6e6,5.5e6,4e6,3.6e6,2.9e6,2.4e6],"weekdays":[5e6,6e6,6.1e6,6.3e6,7e6,9e6,8.8e6],
                    "longest_day":{"day":"2025-07-12","metres":912000},"steepest_day":{"day":"2024-08-03","climb":2130},
                    "modes":{"IN_PASSENGER_VEHICLE":3.1e7,"CYCLING":9e6,"WALKING":4e6},"sources":{"google":3e7,"gpx":1.8e7},
                    "places":[{"name":"Rastede","visits":812,"hours":9120.4}]}"""))
            }
        }
        override fun after() { Tracks.reset(); Mirror.forget("initial"); Web.use(null) }
    }
    @get:Rule val chain: RuleChain = RuleChain.outerRule(data).around(rule)

    private fun picture(name: String) {
        if (System.getenv("SCREENS") == null) return
        rule.runOnUiThread {
            val view = rule.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bitmap))
            File("build/screens").apply { mkdirs() }.resolve("$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
    }

    private fun tab(name: String) {
        rule.onNode(hasText(name) and hasClickAction() and isSelectable()).performClick()
        rule.waitForIdle()
    }

    private fun back() {
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun waitFor(text: String) = rule.waitUntil(10_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun everyTabShowsTheData() {
        waitFor("Aufnahmen automatisch sichern?")
        waitFor("Heute vor einem Jahr")
        picture("aufnahme")
        rule.onNodeWithText("Profil: ", substring = true).performClick()
        waitFor("Jede Sekunde. Braucht am meisten Akku.")
        rule.onNodeWithText("Sport").performClick()
        back()
        Recorder.ended.value = Tracks.get(RuntimeEnvironment.getApplication(), "initial").infos().first().id
        waitFor("Geschafft!")
        rule.mainClock.advanceTimeBy(3000)
        rule.onNodeWithText("Fertig").performClick()
        rule.waitForIdle()
        tab("Karte")
        waitFor("Abfliegen")
        picture("karte")
        rule.onAllNodesWithText("Runde ums Meer", substring = true).onLast().performClick()
        waitFor("Tiefster Punkt")
        waitFor("Höhenrelief")
        picture("karte-blatt")
        waitFor("langsamer als deine Bestzeit")
        rule.onNodeWithText("Bild teilen").performScrollTo()
        picture("karte-gleicher-weg")
        rule.onNodeWithText("Kürzen").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        waitFor("blass fällt weg")
        picture("karte-kuerzen")
        rule.onNodeWithText("Abbrechen").performClick()
        rule.waitForIdle()
        rule.onAllNodesWithText("Runde ums Meer", substring = true).onLast().performClick()
        waitFor("Diesem Weg folgen")
        rule.onNodeWithText("Diesem Weg folgen").performScrollTo().performClick()
        waitFor("Starte die Aufnahme.")
        picture("karte-folgen")
        rule.onNodeWithContentDescription("Folgen beenden").performClick()
        rule.onNodeWithText("Abfliegen").performClick()
        waitFor("Uhrzeit")
        picture("karte-flug")
        rule.onNodeWithText("Beenden").performClick()
        rule.onNodeWithContentDescription("Ebenen").performClick()
        waitFor("Regenradar")
        rule.onNodeWithText("Heatmap").assertExists()
        back()
        rule.onNodeWithContentDescription("Strecken auswählen").performClick()
        waitFor("Name oder Datum")
        rule.onNode(hasText("Alle Wege") and isSelectable()).performClick()
        rule.onNodeWithText("Neueste").performClick()
        waitFor("3 Wege")
        picture("karte-zeitraum")
        rule.onNodeWithContentDescription("Abspielen").performClick()
        waitFor("von 3")
        picture("karte-abspielen")
        rule.onNodeWithText("Beenden").performClick()
        rule.onNodeWithContentDescription("Werkzeuge").performClick()
        rule.onNodeWithText("Touren").performClick()
        waitFor("Datei öffnen")
        picture("touren")
        back()
        rule.onNodeWithContentDescription("Werkzeuge").performClick()
        rule.onNodeWithText("Messen").performClick()
        waitFor("Luftlinie")
        picture("karte-messen")
        rule.onNodeWithText("Beenden").performClick()
        tab("Statistik")
        waitFor("Höchsttempo")
        waitFor("Aufnahme-Protokoll")
        waitFor("Ohne Lücken")
        waitFor("Abschnitte")
        picture("protokoll")
        rule.onNode(hasText("Tage") and isSelectable()).performClick()
        waitFor("Ziele")
        waitFor("Aktive Tage")
        picture("tage")
        waitFor("Dein Jahr")
        waitFor("Stärkster Monat")
        rule.onNodeWithText("Dein Jahr").performScrollTo()
        picture("dein-jahr")
        rule.onNode(hasText("Webkonto") and isSelectable()).performClick()
        waitFor("Jahresvergleich")
        waitFor("Rastede")
        picture("statistik")
        tab("Konto")
        for ((name, text) in listOf("Webkonto" to "Im Browser verwalten", "Aufnahme" to "Akku-Automatik", "Hintergrund-Check" to "Akku ohne Einschränkung", "Übertragung" to "Automatisch sichern",
            "Privatsphäre" to "Datenschutzerklärung", "Mitteilungen" to "Heute vor einem Jahr", "Daten" to "Datei importieren", "Anzeige" to "System folgt", "Hilfe" to "Kurz erklärt")) {
            waitFor("Hilfe")
            if (name == "Webkonto") picture("konto")
            rule.onNode(hasText(name) and hasClickAction() and !isSelectable()).performClick()
            waitFor(text)
            picture("konto-$name")
            back()
        }
    }
}
