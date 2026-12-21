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

    fun lastSyncMs(): Long = if (linked()) Mirror(appContext, workspace()).use { it.updated() } else 0L

    private fun snapshot(mirror: Mirror): SyncSnapshot {
        return SyncSnapshot(
            zones = mirror.items("zone").map { o -> PrivacyZone(o.getString("id"), o.getDouble("lat"), o.getDouble("lon"), o.getDouble("radius")) },
            photos = mirror.items("photo").map { o -> WebPhoto(o.getString("id"), o.optString("name", ""), o.optString("taken", ""),
                if (o.isNull("lat")) null else o.optDouble("lat"), if (o.isNull("lon")) null else o.optDouble("lon")) },
            webTrackIds = mirror.items("track").map { it.getString("id") }
        )
    }

    private fun savedSnapshot() = if (linked()) Mirror(appContext, workspace()).use { snapshot(it) }
        else SyncSnapshot(emptyList(), emptyList(), emptyList())
    fun savedZones() = savedSnapshot().zones
    fun savedPhotos() = savedSnapshot().photos
    fun savedWebTrackIds() = savedSnapshot().webTrackIds

    fun isWifiConnected(): Boolean {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun forget() = synchronized(syncLock) {
        val oldOwner = workspace()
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
        appContext.deleteDatabase("web-" + databaseName(oldOwner))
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
                if (fix.accuracy.isFinite() && fix.accuracy >= 0) obj.put("accuracy_m", fix.accuracy.toDouble())
                points.put(obj)
            }
            check(workspace() == owner && store.getString("key", null) == token)
            val response = request(
                method = "PUT",
                path = "sync/tracks/$id?strict=true",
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
                fix.altitude?.let { if (it.isFinite()) obj.put("altitude", it) }
                if (fix.accuracy.isFinite() && fix.accuracy >= 0) obj.put("accuracy_m", fix.accuracy.toDouble())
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

    fun syncSnapshot(): SyncSnapshot = synchronized(syncLock) {
        val owner = workspace()
        val token = checkNotNull(store.getString("key", null))
        fun checkOwner() {
            check(workspace() == owner && store.getString("key", null) == token)
            check(!wlanOnly() || isWifiConnected()) { "Sync nur im WLAN aktiviert." }
        }
        Mirror(appContext, owner).use { mirror ->
            mirror.refresh(false, { path ->
                checkOwner()
                request("GET", path, tokenOverride = token).also { checkOwner() }
            }, { path ->
                checkOwner()
                pointPage(path, token).also { checkOwner() }
            })
            checkOwner()
            snapshot(mirror)
        }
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

    private fun pointPage(path: String, token: String): JSONArray {
        val conn = URL("$ORIGIN/api/v1/$path").openConnection() as HttpsURLConnection
        return try {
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
    }

    fun fetchTrackPoints(trackId: String): List<Fix> {
        val id = UUID.fromString(trackId).toString()
        val owner = workspace()
        check(linked())
        return Mirror(appContext, owner).use { mirror ->
            check(mirror.updated() > 0) { "Bitte zuerst das Webkonto abgleichen." }
            mirror.read(id).also { check(workspace() == owner && linked()) }
        }
    }

    companion object { private val syncLock = Any() }

}

class WebError(val status: Int) : Exception("HTTP $status")
