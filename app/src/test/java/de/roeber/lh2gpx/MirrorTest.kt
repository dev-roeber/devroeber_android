package de.roeber.lh2gpx

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class MirrorTest {
    private val id = UUID.randomUUID().toString()
    private val owner = UUID.randomUUID().toString()
    private fun db() = Mirror(RuntimeEnvironment.getApplication(), owner)
    private fun feed(tx: Int, deleted: Boolean = false) = JSONObject()
        .put("cursor", "$tx.track.$id").put("more", false)
        .put("changes", JSONArray().put(JSONObject().put("kind", "track")
            .put("id", id).put("deleted", deleted)))

    @Test fun resumeThenDeleteAndIsolate() {
        db().use { mirror ->
            val rows = JSONArray()
            repeat(2000) { rows.put(JSONArray("[0,$it,$it,52,13,null]")) }
            val result = runCatching {
                mirror.refresh(false, { feed(1) }, { path ->
                    if ("after_seq" in path) throw java.io.IOException()
                    rows
                })
            }
            assertTrue(result.exceptionOrNull() is java.io.IOException)
            assertTrue(mirror.tracks().isEmpty())
        }
        db().use { mirror ->
            mirror.refresh(false, { path ->
                assertTrue(path.endsWith("after=1.track.$id"))
                feed(1).put("changes", JSONArray())
            }, { path ->
                assertTrue(path.endsWith("after_segment=0&after_seq=1999"))
                JSONArray("[[0,2000,2000,52,13,7]]")
            })
            assertEquals(listOf("web:$id"), mirror.tracks())
            assertEquals(2001, mirror.read("web:$id").size)
            assertEquals(7.0, mirror.read("web:$id").last().altitude!!, 0.0)
            Mirror(RuntimeEnvironment.getApplication(), UUID.randomUUID().toString()).use {
                assertTrue(it.tracks().isEmpty())
            }
            mirror.refresh(false, { feed(2, true) }, { error("unexpected download") })
            assertTrue(mirror.read("web:$id").isEmpty())
            assertTrue(mirror.tracks().isEmpty())
        }
    }

    @Test fun pageAndCursorRollBackTogether() {
        db().use { mirror ->
            val bad = feed(2)
            bad.getJSONArray("changes").put(JSONObject())
            assertTrue(runCatching { mirror.refresh(false, { bad }, { JSONArray() }) }.isFailure)
            mirror.refresh(false, { path ->
                assertTrue(path.endsWith("after="))
                feed(3).put("changes", JSONArray())
            }, { error("unexpected download") })
            assertTrue(mirror.items("track").isEmpty())
        }
    }
}
