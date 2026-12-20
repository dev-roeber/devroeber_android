package de.roeber.lh2gpx

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.net.URL
import java.time.Instant
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import org.json.*

@Suppress("DEPRECATION")
class Web(context: Context) {
    private val store = EncryptedSharedPreferences.create(context, "device",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)

    fun linked() = store.contains("key")
    // Keep the existing local database through the first pairing. Never reuse
    // a disconnected namespace for a new account, even after a process restart.
    fun workspace() = checkNotNull(store.getString("workspace", "initial"))
    fun forget() {
        check(store.edit().remove("key").putString("workspace", UUID.randomUUID().toString()).commit())
    }

    private fun send(path: String, body: JSONObject, claim: Boolean = false, token: String? = null): JSONObject {
        val conn = URL("$ORIGIN/api/v1/$path").openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.requestMethod = if (claim) "POST" else "PUT"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Origin", ORIGIN)
            conn.setRequestProperty("X-Web1", "1")
            if (!claim) conn.setRequestProperty("Authorization", "Bearer " + checkNotNull(token))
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
                points.put(JSONObject().put("lat", fix.lat).put("lon", fix.lon)
                    .put("time", Instant.ofEpochMilli(fix.time).toString()))
            }
            check(workspace() == owner && store.getString("key", null) == token)
            val response = send("sync/tracks/$id", JSONObject().put("start", index * 1000)
                .put("points", points), token = token)
            count += response.getInt("stored")
            onProgress(index + 1, batches.size)
        }
        return count
    }
}
class WebError(val status: Int) : Exception()
