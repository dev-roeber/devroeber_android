package de.roeber.lh2gpx

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection
import org.json.*

@Suppress("DEPRECATION")
class Web(context: Context) {
    private val store = EncryptedSharedPreferences.create(context, "device",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)

    fun linked() = store.contains("key")
    fun forget() { check(store.edit().clear().commit()) }

    private fun send(path: String, body: JSONObject, claim: Boolean = false): JSONObject {
        val conn = URL("$ORIGIN/api/v1/$path").openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.requestMethod = if (claim) "POST" else "PUT"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Origin", ORIGIN)
            conn.setRequestProperty("X-Web1", "1")
            if (!claim) conn.setRequestProperty("Authorization", "Bearer " + checkNotNull(store.getString("key", null)))
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) throw WebError(conn.responseCode)
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally { conn.disconnect() }
    }

    fun pair(raw: String) {
        check(!linked())
        val result = send("devices/claim", JSONObject().put("code", requireNotNull(pairingCode(raw)))
            .put("name", "LH2GPX Android"), true)
        val token = result.getString("token")
        check(token.matches(Regex("[A-Za-z0-9_-]{43}")))
        check(store.edit().putString("key", token).commit())
    }

    fun upload(id: String, fixes: List<Fix>): Int {
        var count = 0
        fixes.chunked(1000).forEachIndexed { index, batch ->
            val points = JSONArray()
            batch.forEach { fix ->
                points.put(JSONObject().put("lat", fix.lat).put("lon", fix.lon)
                    .put("time", Instant.ofEpochMilli(fix.time).toString()))
            }
            val response = send("sync/tracks/$id", JSONObject().put("start", index * 1000).put("points", points))
            count += response.getInt("stored")
        }
        return count
    }
}
class WebError(val status: Int) : Exception()
