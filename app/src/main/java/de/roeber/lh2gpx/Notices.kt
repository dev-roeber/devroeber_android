package de.roeber.lh2gpx

import android.app.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import java.util.concurrent.TimeUnit

data class Notice(
    val key: String, val title: String, val body: String, val link: String?, val due: Long,
    val read: Boolean = false, val dismissed: Boolean = false
) {
    val kind get() = key.substringBefore(':')

    fun json(): JSONObject = JSONObject().put("key", key).put("title", title).put("body", body).put("link", link ?: JSONObject.NULL)
        .put("due", Instant.ofEpochMilli(due).toString()).put("read", read).put("dismissed", dismissed)

    companion object {
        fun of(o: JSONObject) = Notice(o.getString("key"), o.getString("title"), o.optString("body"),
            if (o.isNull("link")) null else o.optString("link"), java.time.OffsetDateTime.parse(o.getString("due")).toInstant().toEpochMilli(),
            o.optBoolean("read"), o.optBoolean("dismissed"))
    }
}

/**
 * The notices of the account, the same on website and phones (docs/SYNC-API.md of the website). What was done here
 * waits in an outbox until the server has it. Without a web account the phone writes its own look back.
 */
object Notices {
    val version = MutableStateFlow(0)
    private const val CHANNEL = "notices"
    private const val ID = 4
    private const val FRESH_MS = 86_400_000L
    private val ALERTING = setOf("memory", "month", "import")
    private val lock = Any()

    private fun prefs(context: Context) = context.getSharedPreferences("notices-" + Web.workspace(context), Context.MODE_PRIVATE)
    private fun linked(context: Context) = runCatching { Web(context).linked() }.getOrDefault(false)

    fun forget(context: Context, owner: String) = synchronized(lock) {
        val old = context.getSharedPreferences("notices-$owner", Context.MODE_PRIVATE)
        read(old).forEach { cancel(context, it.key) }
        old.edit().clear().commit()
        version.value++
    }

    private fun read(prefs: android.content.SharedPreferences): List<Notice> = runCatching {
        JSONArray(prefs.getString("list", "[]")).let { a -> (0 until a.length()).map { Notice.of(a.getJSONObject(it)) } }
    }.getOrDefault(emptyList())

    private fun write(context: Context, list: List<Notice>) {
        prefs(context).edit().putString("list", JSONArray(list.map { it.json() }).toString()).commit()
        version.value++
    }

    private fun outbox(context: Context) = runCatching { JSONObject(prefs(context).getString("outbox", "{}")!!) }.getOrDefault(JSONObject())

    fun all(context: Context) = read(prefs(context))
    fun shown(context: Context, now: Long = System.currentTimeMillis()) = all(context).filter { !it.dismissed && it.due <= now }.sortedByDescending { it.due }

    /** A message of this phone. The same key never appears twice. */
    fun add(context: Context, notice: Notice) = synchronized(lock) {
        val list = all(context)
        if (list.none { it.key == notice.key }) {
            write(context, list + notice)
            if (linked(context)) prefs(context).edit().putString("outbox", outbox(context).put(notice.key, notice.json()).toString()).commit()
        }
        soon(context)
    }

    fun mark(context: Context, keys: Collection<String>, dismissed: Boolean = false) = synchronized(lock) {
        val list = all(context)
        val hit = list.filter { it.key in keys && !(if (dismissed) it.dismissed else it.read) }
        keys.forEach { cancel(context, it) }
        if (hit.isEmpty()) return@synchronized
        write(context, list.map { if (it in hit) it.copy(read = true, dismissed = it.dismissed || dismissed) else it })
        if (linked(context)) {
            val waiting = outbox(context)
            hit.forEach { n ->
                val entry = waiting.optJSONObject(n.key) ?: JSONObject().put("key", n.key)
                waiting.put(n.key, entry.put("read", true).put("dismissed", dismissed || entry.optBoolean("dismissed")))
            }
            prefs(context).edit().putString("outbox", waiting.toString()).commit()
        }
        soon(context)
    }

    /** Hands in what waits here and takes over the list of the account. */
    fun sync(context: Context, exchange: (JSONArray) -> JSONArray = { Web(context).exchangeNotices(it) }) {
        val owner = Web.workspace(context)
        while (true) {
            val sent = synchronized(lock) { outbox(context).let { o -> o.keys().asSequence().take(50).associateWith { o.getJSONObject(it).toString() } } }
            val answer = try { exchange(JSONArray(sent.values.map { JSONObject(it) })) }
            catch (e: WebError) {
                if (e.status != 422) throw e
                JSONArray().put(0) // these can never be accepted; without them the next round goes through
            }
            val more = synchronized(lock) {
                if (Web.workspace(context) != owner) return
                val waiting = outbox(context)
                sent.forEach { (key, value) -> if (waiting.optJSONObject(key)?.toString() == value) waiting.remove(key) }
                prefs(context).edit().putString("outbox", waiting.toString()).commit()
                if (answer.length() != 1 || answer.opt(0) != 0) {
                    val list = (0 until answer.length()).mapNotNull { runCatching { Notice.of(answer.getJSONObject(it)) }.getOrNull() }
                    val known = list.associateBy { it.key }.toMutableMap()
                    // Done here while the answer was on its way.
                    waiting.keys().forEach { key ->
                        val o = waiting.getJSONObject(key)
                        val base = known[key] ?: if (o.has("title")) Notice.of(o) else return@forEach
                        known[key] = base.copy(read = base.read || o.optBoolean("read"), dismissed = base.dismissed || o.optBoolean("dismissed"))
                    }
                    all(context).filter { it.key !in known }.forEach { cancel(context, it.key) }
                    write(context, known.values.toList())
                }
                waiting.length() > 0 && sent.isNotEmpty() || answer.length() == 1 && answer.opt(0) == 0
            }
            if (!more) return
        }
    }

    /** Shows what is due, takes away what was done elsewhere and sets the alarm for the next one. */
    fun refresh(context: Context, now: Long = System.currentTimeMillis()) = synchronized(lock) {
        if (!linked(context)) runCatching {
            val zone = ZoneId.systemDefault()
            val old = all(context)
            val own = localNotices(Tracks.get(context, Web.workspace(context)).infos(), Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), zone, Options(context))
            val keep = old.filter { it.due > now - 90 * FRESH_MS }
            val fresh = own.filter { n -> old.none { it.key == n.key } }
            if (fresh.isNotEmpty() || keep.size != old.size) write(context, keep + fresh)
        }
        val list = all(context)
        val told = prefs(context).getStringSet("told", emptySet()).orEmpty()
        list.filter { it.read || it.dismissed }.forEach { cancel(context, it.key) }
        val due = list.filter { it.kind in ALERTING && !it.read && !it.dismissed && it.due in (now - FRESH_MS)..now && it.key !in told }
        due.forEach { post(context, it) }
        prefs(context).edit().putStringSet("told", (told intersect list.map { it.key }.toSet()) + due.map { it.key }).commit()
        list.filter { it.kind in ALERTING && !it.read && !it.dismissed && it.due > now }.minOfOrNull { it.due }?.let { Background.noticeDue(context, it - now) }
        Unit
    }

    private fun soon(context: Context) { if (linked(context)) Background.noticesSoon(context) }

    private fun cancel(context: Context, key: String) { runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(key, ID) } }

    private fun post(context: Context, notice: Notice) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Rückblick und Berichte", NotificationManager.IMPORTANCE_DEFAULT))
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(context, notice.key.hashCode(), Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra("notice", notice.key), flags)
        val drop = PendingIntent.getBroadcast(context, notice.key.hashCode(), Intent(context, NoticeReceiver::class.java).putExtra("notice", notice.key), flags)
        runCatching {
            manager.notify(notice.key, ID, NotificationCompat.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_menu_recent_history)
                .setContentTitle(notice.title).setContentText(notice.body).setStyle(NotificationCompat.BigTextStyle().bigText(notice.body))
                .setWhen(notice.due).setShowWhen(true).setAutoCancel(true).setContentIntent(open).setDeleteIntent(drop).build())
        }
    }

    private val AGO = listOf("", "einem Jahr", "zwei Jahren", "drei Jahren", "vier Jahren", "fünf Jahren", "sechs Jahren")

    /** Look back and monthly report from the recordings of the phone, by the rules of the server. */
    fun localNotices(tracks: List<TrackInfo>, today: LocalDate, zone: ZoneId, options: Options? = null): List<Notice> {
        val days = tracks.filter { it.finished }.groupBy { Instant.ofEpochMilli(it.started).atZone(zone).toLocalDate() }.mapValues { d -> d.value.sumOf { it.metres } }
        fun nine(day: LocalDate) = day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
        val out = mutableListOf<Notice>()
        if (options?.memory != false) for (day in (0L..7L).map(today::plusDays)) {
            val from = days.filter { it.value >= 300 && it.key < day && it.key.monthValue == day.monthValue && it.key.dayOfMonth == day.dayOfMonth }.keys.maxOrNull() ?: continue
            val ago = day.year - from.year
            out += Notice("memory:$day", "Heute vor " + (AGO.getOrNull(ago) ?: "$ago Jahren"),
                "${from.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.GERMANY).trimEnd('.')}, ${formatDate(nine(from))}: ${formatDistance(days.getValue(from))} unterwegs.",
                "day=$from", nine(day))
        }
        val last = today.withDayOfMonth(1).minusDays(1)
        val ways = days.filter { it.key.year == last.year && it.key.month == last.month && it.value > 0 }
        if (options?.month != false && today.dayOfMonth <= 7 && ways.isNotEmpty()) out += Notice("month:" + last.toString().take(7),
            "Dein Monatsbericht für ${last.month.getDisplayName(TextStyle.FULL, Locale.GERMANY)}",
            "${formatDistance(ways.values.sum())} an ${ways.size} ${if (ways.size == 1) "Tag" else "Tagen"}.", "month=" + last.toString().take(7), nine(today.withDayOfMonth(1)))
        return out
    }
}

/** The owner swiped a notice away: done on every device. */
class NoticeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra("notice") ?: return
        val done = goAsync()
        kotlin.concurrent.thread { runCatching { Notices.mark(context.applicationContext, listOf(key), dismissed = true) }; done.finish() }
    }
}

class NoticeWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val synced = runCatching { if (Web(applicationContext).run { linked() && (!wlanOnly() || isWifiConnected()) }) Notices.sync(applicationContext) }
        Notices.refresh(applicationContext)
        val status = (synced.exceptionOrNull() as? WebError)?.status
        // Nothing to repeat without a waiting message: the next regular run asks again.
        return if (synced.isSuccess || status != null && status < 500 && status != 429 || runAttemptCount >= 4 || tags.contains("due")) Result.success() else Result.retry()
    }
}
