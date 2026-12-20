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
class Web(private val context: Context) {
    companion object { val working = kotlinx.coroutines.flow.MutableStateFlow(false) }
    var autoPull: Boolean
        get() = store.getBoolean("autoPull", false)
        set(value) { store.edit().putBoolean("autoPull", value).apply() }

    var backgroundPull: Boolean
        get() = store.getBoolean("backgroundPull", false)
        set(value) {
            store.edit().putBoolean("backgroundPull", value).apply()
            WebRefresh.schedule(context, workspace(), value, wifiOnly)
        }

    var wifiOnly: Boolean
        get() = store.getBoolean("wifiOnly", true)
        set(value) {
            store.edit().putBoolean("wifiOnly", value).apply()
            if (backgroundPull) WebRefresh.schedule(context, workspace(), true, value)
        }

    private fun checkNetwork() {
        if (!wifiOnly) return
        val network = checkNotNull(context.getSystemService(android.net.ConnectivityManager::class.java))
        if (network.getNetworkCapabilities(network.activeNetwork)
            ?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) != true) throw WifiRequired()
    }

    private val store = EncryptedSharedPreferences.create(context, "device",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)

    fun linked() = store.contains("key")
    // Keep the existing local database through the first pairing. Never reuse
    // a disconnected namespace for a new account, even after a process restart.
    fun workspace() = checkNotNull(store.getString("workspace", "initial"))
    fun forget() {
        backgroundPull = false
        check(store.edit().remove("key").remove("autoPull").remove("wifiOnly").putString("workspace", UUID.randomUUID().toString()).commit())
    }

    private fun request(path: String, method: String, token: String?, body: JSONObject? = null): String =
        exchange(path, method, token, body?.toString()?.toByteArray()).decodeToString()

    private fun exchange(path: String, method: String, token: String?, body: ByteArray? = null,
                         type: String = "application/json"): ByteArray {
        if (token != null) {
            check(store.getString("key", null) == token)
            checkNetwork()
        }
        val conn = URL("$ORIGIN/api/v1/$path").openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.requestMethod = method
            conn.useCaches = false
            conn.setRequestProperty("Content-Type", type)
            conn.setRequestProperty("Origin", ORIGIN)
            conn.setRequestProperty("X-Web1", "1")
            if (token != null) conn.setRequestProperty("Authorization", "Bearer " + checkNotNull(token))
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body) }
            }
            if (conn.responseCode !in 200..299) throw WebError(conn.responseCode)
            return conn.inputStream.use { it.readBytes() }
        } finally { conn.disconnect() }
    }

    fun pair(raw: String) {
        check(!linked())
        val result = JSONObject(request("devices/claim", "POST", null, JSONObject().put("code", requireNotNull(pairingCode(raw)))
            .put("name", "LH2GPX Android")))
        val token = result.getString("token")
        check(token.matches(Regex("[A-Za-z0-9_-]{43}")))
        check(store.edit().putString("key", token).commit())
    }

    fun image(owner: String, id: String): android.graphics.Bitmap {
        check(workspace() == owner)
        val data = exchange("sync/photos/" + UUID.fromString(id), "GET", checkNotNull(store.getString("key", null)))
        return checkNotNull(android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size,
            android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }))
    }

    fun uploadPhoto(owner: String, uri: android.net.Uri, client: UUID, taken: Instant) {
        check(workspace() == owner)
        val token = checkNotNull(store.getString("key", null))
        val options = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val resolver = context.contentResolver
        resolver.openInputStream(uri).use { android.graphics.BitmapFactory.decodeStream(it, null, options) }
        require(options.outWidth > 0 && options.outHeight > 0)
        options.inJustDecodeBounds = false
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 2048) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = checkNotNull(resolver.openInputStream(uri).use {
            android.graphics.BitmapFactory.decodeStream(it, null, options)
        })
        val bytes = java.io.ByteArrayOutputStream()
        try { check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 88, bytes)) }
        finally { bitmap.recycle() }
        exchange("sync/photos/$client?taken=$taken", "POST", token, bytes.toByteArray(), "image/jpeg")
    }

    fun sync(owner: String, full: Boolean = false, change: Change? = null, stopped: () -> Boolean = { false }): String {
        check(workspace() == owner)
        val token = checkNotNull(store.getString("key", null))
        checkNetwork()
        Mirror(context, owner).use { db ->
            if (change != null) {
                db.invalidate(false)
                request("sync/" + change.path, change.method, token, change.body)
            }
            fun download(path: String): String {
                if (stopped()) throw java.io.InterruptedIOException()
                return request(path, "GET", token)
            }
            db.refresh(full, { JSONObject(download(it)) }, { JSONArray(download(it)) })
            val tz = android.net.Uri.encode(java.time.ZoneId.systemDefault().id)
            val stats = JSONObject(download("sync/stats/0000?tz=$tz"))
            db.saveStats(stats)
            return "Abgeglichen · ${db.tracks().size} Strecken · ${db.items("photo").size} Fotos · ${db.items("zone").size} Privatzonen"
        }
    }

    fun upload(id: String, fixes: List<Fix>, owner: String): Int {
        check(workspace() == owner)
        val token = checkNotNull(store.getString("key", null))
        var count = 0
        require(fixes.none { it.position != null })
        val checkpoint = "upload:$owner:$id"
        val start = store.getInt(checkpoint, 0)
        require(start in 0..fixes.size)
        for (offset in start until fixes.size step 1000) {
            val end = minOf(offset + 1000, fixes.size)
            val batch = fixes.subList(offset, end)
            val points = JSONArray()
            batch.forEach { fix ->
                points.put(JSONObject().put("lat", fix.lat).put("lon", fix.lon)
                    .put("time", Instant.ofEpochMilli(fix.time).toString()))
            }
            check(workspace() == owner && store.getString("key", null) == token)
            val response = JSONObject(request("sync/tracks/$id", "PUT", token, JSONObject().put("start", offset)
                .put("points", points)))
            count += response.getInt("stored")
            check(store.edit().putInt(checkpoint, end).commit())
        }
        check(store.edit().remove(checkpoint).commit())
        return count
    }
}
class WebError(val status: Int) : Exception()

class WifiRequired : Exception()
data class Change(val method: String, val path: String, val body: JSONObject? = null)
