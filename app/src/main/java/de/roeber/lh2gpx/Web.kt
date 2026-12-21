package de.roeber.lh2gpx

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.util.TimeZone
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import org.json.*

@Suppress("DEPRECATION")
class Web(private val appContext: Context) {
    private val store = EncryptedSharedPreferences.create(
        appContext,
        "device",
        MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun linked() = store.contains("key")
    // Keep the existing local database through the first pairing. Never reuse
    // a disconnected namespace for a new account, even after a process restart.
    fun workspace() = checkNotNull(store.getString("workspace", "initial"))

    fun wlanOnly(): Boolean = store.getBoolean("wlan_only", false)
    fun setWlanOnly(enabled: Boolean) {
        store.edit().putBoolean("wlan_only", enabled).apply()
    }

    fun liveSendEnabled(): Boolean = store.getBoolean("live_send", false)
    fun setLiveSendEnabled(enabled: Boolean) {
        store.edit().putBoolean("live_send", enabled).apply()
    }

    fun lastSyncMs(): Long = store.getLong("last_sync_ms", 0L)

    fun savedZones(): List<PrivacyZone> {
        val raw = store.getString("zones_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(PrivacyZone(o.getString("id"), o.getDouble("lat"), o.getDouble("lon"), o.getDouble("radius")))
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun savedPhotos(): List<WebPhoto> {
        val raw = store.getString("photos_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    add(
                        WebPhoto(
                            id = o.getString("id"),
                            name = o.optString("name", ""),
                            taken = o.optString("taken", ""),
                            lat = if (o.isNull("lat")) null else o.optDouble("lat"),
                            lon = if (o.isNull("lon")) null else o.optDouble("lon")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun savedWebTrackIds(): List<String> {
        val raw = store.getString("web_tracks_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList { for (i in 0 until arr.length()) add(arr.getString(i)) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveSnapshot(snapshot: SyncSnapshot) {
        val zArr = JSONArray()
        for (z in snapshot.zones) {
            zArr.put(JSONObject().put("id", z.id).put("lat", z.lat).put("lon", z.lon).put("radius", z.radiusMetres))
        }
        val pArr = JSONArray()
        for (p in snapshot.photos) {
            pArr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("taken", p.taken)
                    .put("lat", p.lat ?: JSONObject.NULL)
                    .put("lon", p.lon ?: JSONObject.NULL)
            )
        }
        val tArr = JSONArray()
        for (t in snapshot.webTrackIds) tArr.put(t)
        store.edit()
            .putString("zones_json", zArr.toString())
            .putString("photos_json", pArr.toString())
            .putString("web_tracks_json", tArr.toString())
            .putLong("last_sync_ms", System.currentTimeMillis())
            .apply()
    }

    fun isWifiConnected(): Boolean {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun forget() {
        check(
            store.edit()
                .remove("key")
                .remove("zones_json")
                .remove("photos_json")
                .remove("web_tracks_json")
                .remove("last_sync_ms")
                .putBoolean("live_send", false)
                .putString("workspace", UUID.randomUUID().toString())
                .commit()
        )
    }

    private fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
        auth: Boolean = true,
        tokenOverride: String? = null
    ): JSONObject {
        val conn = URL("$ORIGIN/api/v1/$path").openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.requestMethod = method
            conn.setRequestProperty("Origin", ORIGIN)
            conn.setRequestProperty("X-Web1", "1")
            if (auth) {
                val tok = tokenOverride ?: checkNotNull(store.getString("key", null))
                conn.setRequestProperty("Authorization", "Bearer $tok")
            }
            if (body != null) {
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            if (conn.responseCode !in 200..299) throw WebError(conn.responseCode)
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    fun pair(raw: String) {
        check(!linked())
        val result = request(
            method = "POST",
            path = "devices/claim",
            body = JSONObject()
                .put("code", requireNotNull(pairingCode(raw)))
                .put("name", "LH2GPX Android"),
            auth = false
        )
        val token = result.getString("token")
        check(token.matches(Regex("[A-Za-z0-9_-]{43}")))
        check(store.edit().putString("key", token).commit())
    }

    fun upload(
        id: String,
        fixes: List<Fix>,
        owner: String,
        onProgress: (batch: Int, totalBatches: Int) -> Unit = { _, _ -> }
    ): Int {
        check(workspace() == owner)
        val token = checkNotNull(store.getString("key", null))
        var count = 0
        val batches = fixes.chunked(1000)
        batches.forEachIndexed { index, batch ->
            val points = JSONArray()
            batch.forEach { fix ->
                val obj = JSONObject()
                    .put("lat", fix.lat)
                    .put("lon", fix.lon)
                    .put("time", Instant.ofEpochMilli(fix.time).toString())
                fix.altitude?.let { if (it.isFinite()) obj.put("altitude", it) }
                points.put(obj)
            }
            check(workspace() == owner && store.getString("key", null) == token)
            val response = request(
                method = "PUT",
                path = "sync/tracks/$id",
                body = JSONObject().put("start", index * 1000).put("points", points),
                auth = true,
                tokenOverride = token
            )
            count += response.optInt("stored", batch.size)
            onProgress(index + 1, batches.size)
        }
        return count
    }

    fun sendLive(fixes: List<Fix>, batteryPercent: Int?): Int {
        if (fixes.isEmpty() || !linked()) return 0
        var sent = 0
        for (chunk in fixes.chunked(256)) {
            val arr = JSONArray()
            for (fix in chunk) {
                val obj = JSONObject()
                    .put("lat", fix.lat)
                    .put("lon", fix.lon)
                    .put("time", Instant.ofEpochMilli(fix.time).toString())
                    .put("accuracy_m", fix.accuracy.toDouble())
                fix.altitude?.let { if (it.isFinite()) obj.put("altitude", it) }
                arr.put(obj)
            }
            val body = JSONObject()
                .put("batch", UUID.randomUUID().toString())
                .put("consent", true)
                .put("points", arr)
            if (batteryPercent != null && batteryPercent in 0..100) {
                body.put("battery_percent", batteryPercent)
            }
            request(method = "POST", path = "live/ingest", body = body, auth = true)
            sent += chunk.size
        }
        return sent
    }

    fun fetchStats(year: Int = 0, tz: String = TimeZone.getDefault().id): WebStatsSummary {
        val encTz = URLEncoder.encode(tz, "UTF-8")
        val json = request(method = "GET", path = "sync/stats/${year.toString().padStart(4, '0')}?tz=$encTz", auth = true)
        val yearsObj = json.optJSONObject("years")
        val years = buildList {
            if (yearsObj != null) {
                val keys = yearsObj.keys()
                while (keys.hasNext()) {
                    keys.next().toIntOrNull()?.let { add(it) }
                }
            }
        }.sortedDescending()
        return WebStatsSummary(
            year = json.optInt("year", year),
            metres = json.optLong("metres", 0L),
            seconds = json.optLong("seconds", 0L),
            climb = json.optLong("climb", 0L),
            points = json.optLong("points", 0L),
            tracks = json.optInt("tracks", 0),
            activeDays = json.optInt("active_days", 0),
            photos = json.optInt("photos", 0),
            streak = json.optInt("streak", 0),
            years = years
        )
    }

    fun syncSnapshot(): SyncSnapshot {
        val zones = linkedMapOf<String, PrivacyZone>()
        val photos = linkedMapOf<String, WebPhoto>()
        val tracks = linkedSetOf<String>()
        var after = ""
        val owner = workspace()
        val token = checkNotNull(store.getString("key", null))
        var guardPages = 0
        var complete = false
        while (guardPages++ < 200) {
            check(workspace() == owner && store.getString("key", null) == token)
            val path = if (after.isEmpty()) "sync/changes?limit=500"
            else "sync/changes?after=${URLEncoder.encode(after, "UTF-8")}&limit=500"
            val json = request(method = "GET", path = path, auth = true, tokenOverride = token)
            val changes = json.optJSONArray("changes") ?: JSONArray()
            for (i in 0 until changes.length()) {
                val item = changes.getJSONObject(i)
                val kind = item.optString("kind")
                val id = item.optString("id")
                val deleted = item.optBoolean("deleted", false)
                when (kind) {
                    "zone" -> if (deleted) zones.remove(id) else if (item.has("lat") && item.has("lon") && item.has("radius")) {
                        zones[id] = PrivacyZone(id, item.getDouble("lat"), item.getDouble("lon"), item.getDouble("radius"))
                    }
                    "photo" -> if (deleted) photos.remove(id) else {
                        photos[id] = WebPhoto(
                            id = id,
                            name = item.optString("name", ""),
                            taken = item.optString("taken", ""),
                            lat = if (item.isNull("lat")) null else item.optDouble("lat"),
                            lon = if (item.isNull("lon")) null else item.optDouble("lon")
                        )
                    }
                    "track" -> if (deleted) tracks.remove(id) else if (id.isNotBlank()) tracks.add(id)
                }
            }
            val more = json.optBoolean("more", false)
            val cursor = json.optString("cursor", "")
            if (!more) { complete = true; break }
            check(cursor.isNotBlank() && cursor != after) { "Unvollständiger Abgleich: ungültiger Cursor" }
            after = cursor
        }
        check(complete && workspace() == owner && store.getString("key", null) == token) { "Abgleich unvollständig; erneut versuchen." }
        val snap = SyncSnapshot(
            zones = zones.values.toList(),
            photos = photos.values.toList().reversed(),
            webTrackIds = tracks.toList().reversed()
        )
        saveSnapshot(snap)
        return snap
    }

    fun syncZones(): List<PrivacyZone> = syncSnapshot().zones

    fun createZone(lat: Double, lon: Double, radiusMetres: Int): PrivacyZone {
        val res = request(
            method = "POST",
            path = "sync/zones",
            body = JSONObject().put("lat", lat).put("lon", lon).put("radius", radiusMetres),
            auth = true
        )
        val id = res.optString("id", UUID.randomUUID().toString())
        return PrivacyZone(id, lat, lon, radiusMetres.toDouble())
    }

    fun deleteZone(id: String) {
        request(method = "DELETE", path = "sync/zones/$id", auth = true)
    }

    fun deleteWebTrack(id: String) {
        request(method = "DELETE", path = "sync/tracks/$id", auth = true)
    }

    fun deletePhoto(id: String) {
        request(method = "DELETE", path = "sync/photos/$id", auth = true)
    }

    fun uploadPhoto(jpegBytes: ByteArray, takenIso: String, lat: Double?, lon: Double?, name: String): String {
        val clientId = UUID.randomUUID().toString()
        val qs = buildString {
            append("taken=").append(URLEncoder.encode(takenIso, "UTF-8"))
            if (lat != null && lon != null) {
                append("&lat=").append(lat).append("&lon=").append(lon)
            }
            if (name.isNotBlank()) {
                append("&name=").append(URLEncoder.encode(name.take(200), "UTF-8"))
            }
        }
        val conn = URL("$ORIGIN/api/v1/sync/photos/$clientId?$qs").openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 45000
            conn.requestMethod = "POST"
            conn.setRequestProperty("Origin", ORIGIN)
            conn.setRequestProperty("X-Web1", "1")
            conn.setRequestProperty("Authorization", "Bearer " + checkNotNull(store.getString("key", null)))
            conn.setRequestProperty("Content-Type", "image/jpeg")
            conn.doOutput = true
            conn.outputStream.use { it.write(jpegBytes) }
            if (conn.responseCode !in 200..299) throw WebError(conn.responseCode)
            val res = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            return res.optString("id", clientId)
        } finally {
            conn.disconnect()
        }
    }

    fun fetchTrackPoints(trackId: String): List<Fix> {
        val id = UUID.fromString(trackId)
        val owner = workspace()
        val token = checkNotNull(store.getString("key", null))
        val out = mutableListOf<Fix>()
        var cursor = ""
        while (true) {
            check(workspace() == owner && store.getString("key", null) == token)
            val conn = URL("$ORIGIN/api/v1/sync/tracks/$id/points?limit=5000$cursor").openConnection() as HttpsURLConnection
            val rows = try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.requestMethod = "GET"
                conn.setRequestProperty("Origin", ORIGIN)
                conn.setRequestProperty("X-Web1", "1")
                conn.setRequestProperty("Authorization", "Bearer $token")
                if (conn.responseCode !in 200..299) throw WebError(conn.responseCode)
                JSONArray(conn.inputStream.bufferedReader().use { it.readText() })
            } finally { conn.disconnect() }
            check(workspace() == owner && store.getString("key", null) == token)
            for (i in 0 until rows.length()) {
                val arr = rows.getJSONArray(i)
                val segment = arr.getInt(0)
                val sequence = arr.getInt(1)
                val prev = out.lastOrNull()
                check(prev == null || segment > prev.segment!! || segment == prev.segment && sequence > prev.sequence!!)
                val alt = if (arr.length() >= 6 && !arr.isNull(5)) arr.getDouble(5) else null
                out.add(Fix(arr.getLong(2), arr.getDouble(3), arr.getDouble(4), Float.NaN, alt, segment, sequence))
                check(out.size <= 200000) { "Strecke überschreitet das aktuelle Anzeigelimit." }
            }
            if (rows.length() < 5000) return out
            val last = out.last()
            cursor = "&after_segment=${last.segment}&after_seq=${last.sequence}"
        }
    }

}

class WebError(val status: Int) : Exception("HTTP $status")
