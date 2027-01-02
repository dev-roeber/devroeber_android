package de.roeber.lh2gpx

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.io.IOException
import java.security.MessageDigest
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.util.TimeZone
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import org.json.*

open class Web(context: Context) {
    private val appContext: Context = context.applicationContext
    private val store: SharedPreferences get() = store(appContext)

    open fun linked() = store.contains("key")
    // Keep the existing local database through the first pairing. Never reuse
    // a disconnected namespace for a new account, even after a process restart.
    fun workspace() = checkNotNull(store.getString("workspace", "initial"))

    /** Upload finished recordings without asking each time. Null until the owner has decided. */
    fun autoUploadChoice(): Boolean? = if (store.contains("auto_upload")) store.getBoolean("auto_upload", false) else null
    fun autoUpload(): Boolean = autoUploadChoice() == true
    fun setAutoUpload(enabled: Boolean) = store.edit().putBoolean("auto_upload", enabled).apply()

    open fun wlanOnly(): Boolean = store.getBoolean("wlan_only", false)
    fun setWlanOnly(enabled: Boolean) {
        store.edit().putBoolean("wlan_only", enabled).apply()
    }

    open fun liveSendEnabled(): Boolean = store.getBoolean("live_send", false)
    fun setLiveSendEnabled(enabled: Boolean) {
        store.edit().putBoolean("live_send", enabled).apply()
    }

    fun lastSyncMs(): Long = if (linked()) Mirror.get(appContext, workspace()).updated() else 0L

    private fun snapshot(mirror: Mirror): SyncSnapshot {
        return SyncSnapshot(
            zones = mirror.items("zone").map { o -> PrivacyZone(o.getString("id"), o.getDouble("lat"), o.getDouble("lon"), o.getDouble("radius")) },
            photos = mirror.items("photo").map { o -> WebPhoto(o.getString("id"), o.optString("name", ""), o.optString("taken", ""),
                if (o.isNull("lat")) null else o.optDouble("lat"), if (o.isNull("lon")) null else o.optDouble("lon")) },
            miles = mirror.items("settings").firstOrNull()?.optJSONObject("data")?.optString("units") == "mi",
            webTracks = mirror.items("track").filter { !it.isNull("first") && it.optInt("points") > 0 }
                .map { WebTrack(it.getString("id"), it.getDouble("first").toLong(), it.getDouble("last").toLong(), it.getInt("points"),
                    if (it.isNull("name")) null else it.getString("name"), if (it.isNull("client")) null else it.getString("client")) }
                .sortedByDescending { it.last }
        )
    }

    fun savedSnapshot() = if (linked()) snapshot(Mirror.get(appContext, workspace()))
        else SyncSnapshot(emptyList(), emptyList(), false, emptyList())

    open fun isWifiConnected(): Boolean {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return true
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    fun forget() = synchronized(syncLock) {
        val oldOwner = workspace()
        val fresh = UUID.randomUUID().toString()
        Mirror.forget(oldOwner)
        Notices.forget(appContext, oldOwner)
        check(
            store.edit()
                .remove("key")
                .remove("zones_json")
                .remove("photos_json")
                .remove("web_tracks_json")
                .remove("last_sync_ms")
                .putBoolean("live_send", false)
                .remove("auto_upload")
                .putString("workspace", fresh)
                .commit()
        )
        plain(appContext).edit().putString("workspace", fresh).commit()
        val cleanup = store.edit()
        store.all.keys.filter { it.startsWith("upload:$oldOwner:") }.forEach { cleanup.remove(it) }
        cleanup.commit()
        appContext.deleteDatabase("web-" + databaseName(oldOwner))
        photoFolder(oldOwner).deleteRecursively()
        Unit
    }

    private fun request(
        method: String,
        path: String,
        body: JSONObject? = null,
        auth: Boolean = true,
        tokenOverride: String? = null,
        received: (Long) -> Unit = {}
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
            if (conn.responseCode !in 200..299) {
                throw WebError(conn.responseCode, retryAfter(conn))
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            received(text.length.toLong())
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
    ): Int = synchronized(syncLock) {
        check(workspace() == owner)
        val token = checkNotNull(store.getString("key", null))
        var count = 0
        val batches = uploadBatches(fixes)
        val journalKey = "upload:" + workspace() + ":" + UUID.fromString(id)
        val journal = store.getString(journalKey, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        var resume = journal?.optInt("next", 0) ?: 0
        if (resume !in 0..batches.size) resume = 0
        var prefix = ByteArray(32)
        fun payload(batch: Pair<Int, List<Fix>>): JSONObject {
            val points = JSONArray()
            batch.second.forEach { points.put(point(it)) }
            return JSONObject().put("start", batch.first).put("points", points)
        }
        fun hash(previous: ByteArray, body: JSONObject): ByteArray =
            MessageDigest.getInstance("SHA-256").apply { update(previous) }.digest(body.toString().toByteArray(Charsets.UTF_8))
        fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
        for (index in 0 until resume) prefix = hash(prefix, payload(batches[index]))
        if (resume > 0 && hex(prefix) != journal?.optString("hash")) {
            resume = 0; prefix = ByteArray(32)
        }
        count = if (resume > 0) journal?.optInt("stored") ?: 0 else 0
        batches.forEachIndexed { index, batch ->
            if (index < resume) { onProgress(index + 1, batches.size); return@forEachIndexed }
            val body = payload(batch)
            prefix = hash(prefix, body)
            var attempts = 0
            var response: JSONObject? = null
            while (response == null) {
                check(workspace() == owner && store.getString("key", null) == token)
                check(!wlanOnly() || isWifiConnected()) { "Nur im WLAN erlaubt. Bitte mit WLAN verbinden oder die Regel ausschalten." }
                try {
                    response = request(method = "PUT", path = "sync/tracks/$id?strict=true", body = body, auth = true, tokenOverride = token)
                    break
                } catch (error: Exception) {
                    val retryable = error is IOException || error is WebError && (error.status == 429 || error.status >= 500)
                    if (!retryable || attempts >= 2) throw error
                    Thread.sleep(if (error is WebError && error.status == 429) (error.retryAfterSeconds ?: 5) * 1000L else 1000L * (1L shl attempts))
                    attempts++
                }
            }
            check(workspace() == owner && store.getString("key", null) == token)
            count += checkNotNull(response).getInt("stored")
            check(store.edit().putString(journalKey, JSONObject().put("next",index+1)
                .put("hash",hex(prefix)).put("stored",count).toString()).commit())
            onProgress(index + 1, batches.size)
        }
        check(store.edit().remove(journalKey).commit())
        Tracks.get(appContext, owner).uploaded(id, fixes.size)
        count
    }

    /** One package of a recording. The same points always carry the same id, so a repeated package counts once. */
    open fun sendLive(track: String, fixes: List<Fix>) {
        require(fixes.size in 1..256)
        val id = UUID.nameUUIDFromBytes("$track:${fixes.first().time}:${fixes.last().time}:${fixes.size}".toByteArray())
        val body = JSONObject().put("batch", id.toString()).put("consent", true)
            .put("points", JSONArray().apply { fixes.forEach { put(point(it)) } })
        // The charge belongs to the present, not to a package recorded hours ago.
        if (System.currentTimeMillis() - fixes.last().time < 300_000L) battery()?.let { body.put("battery_percent", it) }
        request(method = "POST", path = "live/ingest", body = body)
    }

    private fun battery(): Int? = appContext.getSystemService(BatteryManager::class.java)
        ?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }

    private fun point(fix: Fix) = JSONObject()
        .put("lat", fix.lat)
        .put("lon", fix.lon)
        .put("time", Instant.ofEpochMilli(fix.time).toString()).apply {
            fix.altitude?.let { if (it.isFinite() && it in -12000.0..100000.0) put("altitude", it) }
            if (fix.accuracy.isFinite() && fix.accuracy >= 0) put("accuracy_m", fix.accuracy.toDouble())
        }

    /** Uploads every finished recording the account does not have yet. Already known points are skipped there. */
    fun uploadFinished(): Int {
        val owner = workspace()
        val tracks = Tracks.get(appContext, owner)
        val waiting = tracks.infos().filter { it.pendingUpload }.reversed()
        for (info in waiting) {
            val fixes = tracks.read(info.id)
            if (fixes.isEmpty()) continue
            try { upload(info.id, fixes, owner) }
            catch (e: WebError) { if (e.status != 409) throw e } // shown in the account tab, others go on
        }
        return waiting.size
    }

    fun fetchStats(year: Int = 0, tz: String = TimeZone.getDefault().id): YearStats {
        val owner = workspace()
        val encTz = URLEncoder.encode(tz, "UTF-8")
        val json = request(method = "GET", path = "sync/stats/${year.toString().padStart(4, '0')}?tz=$encTz", auth = true)
        check(workspace() == owner && linked()) { "Das Konto wurde inzwischen gewechselt." }
        Mirror.get(appContext, owner).saveStats(year, json)
        return YearStats(json)
    }

    /** Last received statistics, also without a connection. */
    fun savedStats(year: Int): YearStats? = if (linked()) Mirror.get(appContext, workspace()).stats(year)?.let(::YearStats) else null

    private fun photoFolder(owner: String) = java.io.File(appContext.cacheDir, "photos/$owner")

    fun photo(id: String): ByteArray {
        val folder = photoFolder(workspace())
        val file = java.io.File(folder, UUID.fromString(id).toString())
        if (file.isFile) return file.readBytes()
        check(!wlanOnly() || isWifiConnected()) { "Nur im WLAN erlaubt." }
        val conn = URL("$ORIGIN/api/v1/sync/photos/${file.name}").openConnection() as HttpsURLConnection
        val bytes = try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("Origin", ORIGIN)
            conn.setRequestProperty("X-Web1", "1")
            conn.setRequestProperty("Authorization", "Bearer " + checkNotNull(store.getString("key", null)))
            if (conn.responseCode != 200) throw WebError(conn.responseCode, retryAfter(conn))
            conn.inputStream.use { it.readBytes() }
        } finally { conn.disconnect() }
        folder.mkdirs()
        val part = java.io.File.createTempFile("photo", null, folder)
        part.writeBytes(bytes)
        part.renameTo(file)
        return bytes
    }

    /** The unit is an account setting and applies to website and both apps. */
    fun setMiles(miles: Boolean) {
        saveSetting("units", if (miles) "mi" else "km")
    }

    private fun saveSetting(name: String, value: Any) {
        val owner = workspace()
        request("PUT", "sync/settings", JSONObject().put(name, value)).optJSONObject("data")?.let { Mirror.get(appContext, owner).settings(it) }
    }

    /** Goals in metres, 0 without one. They belong to the account and apply to both apps. */
    fun goal(name: String): Double = Mirror.get(appContext, workspace()).items("settings").firstOrNull()
        ?.optJSONObject("data")?.optDouble(name, 0.0)?.takeIf { it.isFinite() && it > 0 } ?: 0.0
    fun setGoal(name: String, metres: Double) = saveSetting(name, if (metres > 0) metres else JSONObject.NULL)

    /** Hands names to the account, by server or client id. Returns the ids it knows. */
    open fun sendNames(names: Map<String, String>): Set<String> {
        val rows = JSONArray().apply { names.forEach { (id, name) -> put(JSONObject().put("track", id).put("name", name.filterNot { it.isISOControl() }.take(80))) } }
        val done = request("POST", "sync/changes", JSONObject().put("names", rows)).optJSONArray("renamed") ?: return emptySet()
        return (0 until done.length()).map { done.getString(it).lowercase() }.toSet()
    }

    fun renameWebTrack(id: String, name: String) {
        val owner = workspace()
        val clean = name.trim().take(80)
        check(sendNames(mapOf(id to clean)).isNotEmpty()) { "Diese Strecke gibt es im Webkonto nicht mehr." }
        Mirror.get(appContext, owner).rename(id, clean.ifEmpty { null })
    }

    /** Names travel both ways. A recording that went out live is found in the account by its time. */
    fun syncNames(known: List<WebTrack>) {
        val tracks = Tracks.get(appContext, workspace())
        val waiting = tracks.renamed()
        if (waiting.isNotEmpty()) {
            val infos = tracks.infos().associateBy { it.id }
            val ids = waiting.keys.associateWith { id ->
                known.firstOrNull { it.client == id }?.id ?: infos[id]?.let { i -> known.covering(i) }?.id ?: id
            }
            ids.entries.chunked(50).forEach { part ->
                val done = sendNames(part.associate { it.value to waiting.getValue(it.key) })
                part.filter { it.value in done }.forEach { tracks.nameSent(it.key, waiting.getValue(it.key)) }
            }
        }
        known.forEach { t -> if (t.client != null && t.client !in waiting) tracks.nameReceived(t.client, t.name) }
    }

    /** Account switches for the look back and the monthly report. A missing entry means on. */
    fun noticeSwitch(name: String): Boolean = Mirror.get(appContext, workspace()).items("settings").firstOrNull()
        ?.optJSONObject("data")?.optBoolean(name, true) ?: true
    fun setNoticeSwitch(name: String, on: Boolean) = saveSetting(name, on)

    /** Notices made or done here go in, the list of the account comes back. */
    open fun exchangeNotices(waiting: JSONArray): JSONArray = request("POST",
        "sync/changes?tz=" + URLEncoder.encode(TimeZone.getDefault().id, "UTF-8"), JSONObject().put("notices", waiting)).getJSONArray("notices")

    /** The newest tracks, thinned for drawing. */
    fun newest(tracks: List<WebTrack>): List<List<Fix>> = Mirror.get(appContext, workspace()).run {
        tracks.flatMap { t -> splitFixes(read(t.id)).filter { it.size > 1 }.map { simplify(it, 6.0, 20) } }
    }

    /** All tracks of a period for the overview map, thinned for drawing. */
    fun overview(from: Long, until: Long, tolerance: Double = 12.0): List<List<Fix>> =
        if (linked()) Mirror.get(appContext, workspace()).overview(from, until, tolerance) else emptyList()

    fun importJobs(): List<String> {
        val owner = workspace()
        val token = checkNotNull(store.getString("key", null))
        val response = request("GET", "sync/changes?limit=1&include_imports=true", tokenOverride = token)
        check(workspace() == owner && store.getString("key", null) == token)
        val rows = response.optJSONArray("imports") ?: error("Importliste benötigt das neue Web-Backend.")
        return buildList {
            for (i in 0 until rows.length()) {
                val job = rows.getJSONObject(i)
                val label = when (job.optString("state")) {
                    "done" -> "Gespeichert"; "failed" -> "Fehlgeschlagen"; "preview" -> "Vorschau"
                    "upload" -> "Upload"; "queued" -> "Warteschlange"; "running" -> "Verarbeitung"
                    else -> job.optString("state")
                }
                val progress = job.optDouble("progress")
                val percent = if (progress.isFinite() && label !in listOf("Gespeichert","Fehlgeschlagen")) " · ${(progress.coerceIn(0.0,1.0)*100).toInt()} %" else ""
                add("${job.optString("name","Import")} · $label$percent · ${job.optLong("points")} Punkte")
            }
        }
    }

    fun missing(): Int = if (linked()) Mirror.get(appContext, workspace()).missing() else 0

    /** [anyNetwork]: once over mobile data, because the owner has just asked for it. */
    fun syncSnapshot(anyNetwork: Boolean = false, onProgress: (SyncLiveProgress) -> Unit = {}): SyncSnapshot = synchronized(syncLock) {
        val owner = workspace()
        val token = checkNotNull(store.getString("key", null))
        fun checkOwner() {
            check(workspace() == owner && store.getString("key", null) == token)
            check(anyNetwork || !wlanOnly() || isWifiConnected()) { "Nur im WLAN erlaubt. Bitte mit WLAN verbinden oder die Regel ausschalten." }
        }
        var pages = 0
        var trackPages = 0
        var totalBytes = 0L
        var autoRetries = 0
        fun <T> withRetry(phaseIndex: Int, block: () -> T): T {
            while (true) {
                try {
                    return block()
                } catch (e: WebError) {
                    val wait = e.retryAfterSeconds
                    if (e.status == 429 && wait != null && autoRetries < 3) {
                        autoRetries++
                        for (rem in wait downTo 1) {
                            onProgress(SyncLiveProgress(
                                phaseIndex = phaseIndex,
                                phaseTitle = "Server-Limit · automatische Pause",
                                detail = "Automatische Fortsetzung in $rem s …",
                                fraction = null,
                                pages = pages + trackPages,
                                bytes = totalBytes,
                                pausedSeconds = rem
                            ))
                            Thread.sleep(1000L)
                            checkOwner()
                        }
                    } else {
                        throw e
                    }
                }
            }
        }
        onProgress(SyncLiveProgress(0, "Änderungen prüfen", "Verbinde mit Webkonto …", 0.08f, 0, 0L))
        Mirror.get(appContext, owner).let { mirror ->
            mirror.refresh(false, { path ->
                checkOwner()
                withRetry(0) {
                    request("GET", path, tokenOverride = token) { totalBytes += it }.also {
                        checkOwner()
                        pages++
                                                onProgress(SyncLiveProgress(0, "Änderungen prüfen", "Änderungsseite $pages geladen …", 0.35f, pages, totalBytes))
                    }
                }
            }, { path ->
                checkOwner()
                withRetry(1) {
                    pointPage(path, token) { totalBytes += it }.also {
                        checkOwner()
                        trackPages++
                        onProgress(SyncLiveProgress(1, "Strecken laden", "Strecken-Block $trackPages geladen …", null, pages + trackPages, totalBytes))
                    }
                }
            }, { store ->
                checkOwner()
                try {
                    everyTrack(token) { line, bytes ->
                        checkOwner()
                        store(line)
                        trackPages++
                        totalBytes += bytes
                        if (trackPages % 20 == 0) onProgress(SyncLiveProgress(1, "Strecken laden", "$trackPages Strecken geladen …", null, pages + trackPages, totalBytes))
                    }
                } catch (e: WebError) {
                    if (e.status == 401) throw e // otherwise go on track by track
                } catch (_: IOException) { /* what has arrived stays, the rest follows track by track */ }
            })
            checkOwner()
            val snap = snapshot(mirror)
            runCatching { syncNames(snap.webTracks) } // an older server does not know names yet
            mirror.countDays()
            onProgress(SyncLiveProgress(2, "Abgeglichen", "${snap.webTracks.size} Strecken · ${snap.photos.size} Fotos · ${snap.zones.size} Zonen", 1f, pages + trackPages, totalBytes))
            snap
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
        // Kept at once: an export right after this must already leave the place out.
        Mirror.get(appContext, workspace()).put("zone", id, JSONObject().put("kind", "zone").put("id", id)
            .put("lat", lat).put("lon", lon).put("radius", radiusMetres))
        return PrivacyZone(id, lat, lon, radiusMetres.toDouble())
    }

    fun deleteZone(id: String) {
        request(method = "DELETE", path = "sync/zones/$id", auth = true)
        Mirror.get(appContext, workspace()).remove("zone", id)
    }

    fun deleteWebTrack(id: String) {
        request(method = "DELETE", path = "sync/tracks/$id", auth = true)
        Mirror.get(appContext, workspace()).remove("track", id)
    }

    fun deletePhoto(id: String) {
        request(method = "DELETE", path = "sync/photos/$id", auth = true)
        Mirror.get(appContext, workspace()).remove("photo", id)
        java.io.File(photoFolder(workspace()), id).delete()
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

    private fun <T> download(path: String, token: String, read: (java.io.BufferedReader) -> T): T {
        val conn = URL("$ORIGIN/api/v1/$path").openConnection() as HttpsURLConnection
        return try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.setRequestProperty("Origin", ORIGIN)
            conn.setRequestProperty("X-Web1", "1")
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (conn.responseCode !in 200..299) throw WebError(conn.responseCode, retryAfter(conn))
            conn.inputStream.bufferedReader().use(read)
        } finally { conn.disconnect() }
    }

    private fun retryAfter(conn: HttpsURLConnection): Int? =
        if (conn.responseCode == 429) conn.getHeaderField("Retry-After")?.toIntOrNull()?.coerceIn(1, 90) else null

    private fun pointPage(path: String, token: String, received: (Long) -> Unit): JSONArray =
        download(path, token) { reader -> reader.readText().also { received(it.length.toLong()) } }.let(::JSONArray)

    /** All tracks in one answer, one line each: a first sync no longer needs a request per track. */
    private fun everyTrack(token: String, take: (JSONObject, Long) -> Unit) =
        download("sync/tracks/00000000-0000-0000-0000-000000000000/points", token) { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isNotBlank()) take(try { JSONObject(line) } catch (e: JSONException) { throw IOException(e) }, line.length.toLong())
            }
        }

    fun fetchTrackPoints(trackId: String): List<Fix> {
        val id = UUID.fromString(trackId).toString()
        val owner = workspace()
        check(linked())
        return Mirror.get(appContext, owner).let { mirror ->
            check(mirror.updated() > 0) { "Bitte zuerst das Webkonto abgleichen." }
            mirror.read(id).also { check(workspace() == owner && linked()) }
        }
    }

    companion object {
        private val syncLock = Any()
        @Volatile private var cached: SharedPreferences? = null

        private fun plain(context: Context) = context.getSharedPreferences("workspace", Context.MODE_PRIVATE)

        /** Where recordings are stored. Must work even when the protected storage does not. */
        fun workspace(context: Context): String {
            val app = context.applicationContext
            return runCatching { Web(app).workspace() }
                .onSuccess { if (plain(app).getString("workspace", null) != it) plain(app).edit().putString("workspace", it).commit() }
                .getOrElse { plain(app).getString("workspace", null) ?: "initial" }
        }

        /** For tests only: the protected storage needs hardware keys. */
        internal fun use(prefs: SharedPreferences?) { cached = prefs }

        @Suppress("DEPRECATION")
        private fun store(context: Context): SharedPreferences = cached ?: synchronized(this) {
            cached ?: EncryptedSharedPreferences.create(
                context,
                "device",
                MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            ).also { cached = it }
        }
    }

}

data class SyncLiveProgress(
    val phaseIndex: Int,
    val phaseTitle: String,
    val detail: String,
    val fraction: Float?,
    val pages: Int,
    val bytes: Long,
    val pausedSeconds: Int? = null
)

class WebError(val status: Int, val retryAfterSeconds: Int? = null) : Exception("HTTP $status")

/** First sequence number and points of every package. After a pause one number stays unused, so the server draws no line across it. */
fun uploadBatches(fixes: List<Fix>): List<Pair<Int, List<Fix>>> = buildList {
    var from = 0
    while (from < fixes.size) {
        var to = from + 1
        while (to < fixes.size && to - from < 1000 && fixes[to].part == fixes[from].part) to++
        add(from + fixes[from].part to fixes.subList(from, to))
        from = to
    }
}
