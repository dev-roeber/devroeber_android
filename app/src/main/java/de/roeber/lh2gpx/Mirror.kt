package de.roeber.lh2gpx

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.util.UUID

private data class Position(val segment: Long, val sequence: Long): Comparable<Position> {
    override fun compareTo(other: Position) = compareValuesBy(this, other, Position::segment, Position::sequence)
}
private fun nextCursor(previous: String, cursor: String, more: Boolean): String {
    require(cursor.isEmpty() || cursor.matches(Regex("[0-9]+[.][a-z_]+[.][a-f0-9-]{36}")))
    require(!more || previous != cursor)
    require(previous.isEmpty() || cursor.isNotEmpty())
    return cursor
}

// Keep the server copy separate from originals, including when a remote track
// was uploaded from this phone. Never treat a download as an outgoing capture.
class Mirror(context: Context, owner: String) :
    SQLiteOpenHelper(context, "web-" + databaseName(owner), null, 2) {
    companion object {
        private const val BULK_FROM = 5
        private val open = HashMap<String, Mirror>()
        fun get(context: Context, owner: String): Mirror = synchronized(open) {
            open.getOrPut(owner) { Mirror(context.applicationContext, owner) }
        }
        fun forget(owner: String) = synchronized(open) { open.remove(owner)?.close() }
    }

    init { setWriteAheadLoggingEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE state(cursor TEXT, ready INTEGER, updated INTEGER)")
        db.execSQL("INSERT INTO state VALUES('',0,0)")
        db.execSQL("CREATE TABLE items(kind TEXT, id TEXT, body TEXT, dirty INTEGER, PRIMARY KEY(kind,id))")
        db.execSQL("CREATE TABLE samples(track TEXT, seg INTEGER, seq INTEGER, time INTEGER, lat REAL, lon REAL, alt REAL, PRIMARY KEY(track,seg,seq))")
        createDays(db)
    }

    /** Sums per day, worked out once per track. Every change of a track throws its sums away. */
    private fun createDays(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE days(track TEXT, day TEXT, zone TEXT, metres REAL, seconds INTEGER, climb REAL, PRIMARY KEY(track,day))")
        db.execSQL("CREATE TRIGGER days_new AFTER INSERT ON items WHEN NEW.kind='track' BEGIN DELETE FROM days WHERE track=NEW.id; END")
        db.execSQL("CREATE TRIGGER days_old AFTER UPDATE OF dirty ON items WHEN NEW.kind='track' BEGIN DELETE FROM days WHERE track=NEW.id; END")
        db.execSQL("CREATE TRIGGER days_gone AFTER DELETE ON items WHEN OLD.kind='track' BEGIN DELETE FROM days WHERE track=OLD.id; END")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { if (oldVersion < 2) createDays(db) }

    /** Brings the sums per day up to date. */
    fun countDays(zone: ZoneId = ZoneId.systemDefault()) {
        writableDatabase.execSQL("DELETE FROM days WHERE zone<>?", arrayOf(zone.id))
        while (true) {
            val id = readableDatabase.rawQuery("SELECT i.id FROM items i JOIN state ON ready=1 WHERE i.kind='track' AND i.dirty=0 " +
                "AND NOT EXISTS(SELECT 1 FROM days d WHERE d.track=i.id) LIMIT 1", null).use { if (it.moveToFirst()) it.getString(0) else null } ?: return
            transaction {
                val sums = DayCounter(zone).also { each(id, it::add) }.result()
                // The empty day marks a track without visible points as done.
                sums.ifEmpty { listOf(DaySum("", 0.0, 0, 0.0)) }.forEach {
                    execSQL("INSERT OR REPLACE INTO days VALUES(?,?,?,?,?,?)", arrayOf<Any>(id, it.day, zone.id, it.metres, it.seconds, it.climb))
                }
            }
        }
    }

    fun days(): List<DaySum> = readableDatabase.rawQuery(
        "SELECT day,SUM(metres),SUM(seconds),SUM(climb),COUNT(*) FROM days WHERE day<>'' GROUP BY day", null
    ).use { rows -> buildList { while (rows.moveToNext()) add(DaySum(rows.getString(0), rows.getDouble(1), rows.getLong(2), rows.getDouble(3), rows.getInt(4))) } }

    /** Takes over what the server has just confirmed, without waiting for the next sync. */
    fun put(kind: String, id: String, body: JSONObject) =
        writableDatabase.execSQL("INSERT OR REPLACE INTO items VALUES(?,?,?,0)", arrayOf<Any>(kind, id, body.toString()))

    fun settings(data: JSONObject) = transaction {
        val (id, body) = rawQuery("SELECT id,body FROM items WHERE kind='settings'", null)
            .use { if (it.moveToFirst()) it.getString(0) to JSONObject(it.getString(1)) else return@transaction }
        execSQL("UPDATE items SET body=? WHERE kind='settings' AND id=?", arrayOf<Any>(body.put("data", data).toString(), id))
    }

    fun rename(id: String, name: String?) = transaction {
        val body = rawQuery("SELECT body FROM items WHERE kind='track' AND id=?", arrayOf(id))
            .use { if (it.moveToFirst()) JSONObject(it.getString(0)) else return@transaction }
        execSQL("UPDATE items SET body=? WHERE kind='track' AND id=?", arrayOf<Any>(body.put("name", name ?: JSONObject.NULL).toString(), id))
    }

    private fun transaction(block: SQLiteDatabase.() -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.block()
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun invalidate(full: Boolean) = transaction {
        if (full) {
            execSQL("UPDATE state SET ready=0")
            execSQL("DELETE FROM items")
            execSQL("DELETE FROM samples")
            execSQL("UPDATE state SET cursor='',updated=0")
        }
    }

    private fun cursor() = readableDatabase.rawQuery("SELECT cursor FROM state", null).use {
        check(it.moveToFirst())
        it.getString(0)
    }

    /** Tracks whose points are missing or outdated. They stay hidden until they are complete again. */
    private fun open(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM items WHERE dirty=1", null)
        .use { if (it.moveToFirst()) it.getInt(0) else 0 }

    private fun insert(db: SQLiteDatabase, id: String, rows: JSONArray, after: Position?): Position? {
        var last = after
        db.compileStatement("INSERT INTO samples VALUES(?,?,?,?,?,?,?)").use { statement ->
            for (n in 0 until rows.length()) {
                val row = rows.getJSONArray(n)
                val key = Position(row.getLong(0), row.getLong(1))
                require(last?.let { key > it } != false)
                val lat = row.getDouble(3)
                val lon = row.getDouble(4)
                require(lat in -90.0..90.0 && lon in -180.0..180.0)
                statement.bindString(1, id)
                statement.bindLong(2, key.segment)
                statement.bindLong(3, key.sequence)
                statement.bindLong(4, row.getLong(2))
                statement.bindDouble(5, lat)
                statement.bindDouble(6, lon)
                if (row.isNull(5)) statement.bindNull(7) else statement.bindDouble(7, row.getDouble(5))
                statement.executeInsert()
                last = key
            }
        }
        return last
    }

    /** One complete track of the collective download. */
    private fun replace(line: JSONObject) {
        val id = UUID.fromString(line.getString("track")).toString()
        transaction {
            val wanted = rawQuery("SELECT 1 FROM items WHERE kind='track' AND id=? AND dirty=1", arrayOf(id)).use { it.moveToFirst() }
            if (!wanted) return@transaction
            delete("samples", "track=?", arrayOf(id))
            insert(this, id, line.getJSONArray("points"), null)
            execSQL("UPDATE items SET dirty=0 WHERE kind='track' AND id=?", arrayOf(id))
        }
    }

    /** [bulk] delivers all tracks in one answer; anything it leaves open is loaded track by track. */
    fun refresh(full: Boolean, get: (String) -> JSONObject, points: (String) -> JSONArray,
                bulk: (((JSONObject) -> Unit) -> Unit)? = null, progress: (Int) -> Unit = {}) {
        invalidate(full)
        var after = cursor()
        do {
            val page = get("sync/changes?after=$after")
            val more = page.getBoolean("more")
            val next = nextCursor(after, page.getString("cursor"), more)
            val changes = page.getJSONArray("changes")
            transaction {
                for (i in 0 until changes.length()) {
                    val item = changes.getJSONObject(i)
                    val kind = item.getString("kind")
                    // A newer server may report more kinds. They must not stop the sync.
                    if (kind !in setOf("track", "zone", "photo", "settings")) continue
                    val id = UUID.fromString(item.getString("id")).toString()
                    if (kind == "zone") {
                        execSQL("DELETE FROM samples")
                        execSQL("UPDATE items SET dirty=1 WHERE kind='track'")
                    }
                    if (kind == "track") delete("samples", "track=?", arrayOf(id))
                    if (item.getBoolean("deleted")) {
                        delete("items", "kind=? AND id=?", arrayOf(kind, id))
                    } else {
                        execSQL("INSERT OR REPLACE INTO items VALUES(?,?,?,?)",
                            arrayOf<Any>(kind, id, item.toString(), if (kind == "track") 1 else 0))
                    }
                }
                execSQL("UPDATE state SET cursor=?", arrayOf(next))
            }
            after = next
        } while (more)

        if (bulk != null && open() > BULK_FROM) bulk(::replace)
        while (true) {
            progress(open())
            val id = readableDatabase.rawQuery("SELECT id FROM items WHERE dirty=1 LIMIT 1", null)
                .use { if (it.moveToFirst()) it.getString(0) else null } ?: break
            var last = readableDatabase.rawQuery(
                "SELECT seg,seq FROM samples WHERE track=? ORDER BY seg DESC,seq DESC LIMIT 1", arrayOf(id)
            ).use { if (it.moveToFirst()) Position(it.getLong(0), it.getLong(1)) else null }
            do {
                val suffix = last?.let { "&after_segment=${it.segment}&after_seq=${it.sequence}" }.orEmpty()
                val rows = points("sync/tracks/$id/points?limit=2000$suffix")
                transaction {
                    last = insert(this, id, rows, last)
                    if (rows.length() < 2000) execSQL("UPDATE items SET dirty=0 WHERE kind='track' AND id=?", arrayOf(id))
                }
            } while (rows.length() == 2000)
        }
        writableDatabase.execSQL("UPDATE state SET ready=1,updated=?", arrayOf(System.currentTimeMillis()))
    }

    fun saveStats(year: Int, stats: JSONObject) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO items VALUES('stats',?,?,0)", arrayOf(year.toString(), stats.toString()))
    }

    fun stats(year: Int): JSONObject? = readableDatabase.rawQuery(
        "SELECT body FROM items WHERE kind='stats' AND id=?", arrayOf(year.toString())
    ).use { if (it.moveToFirst()) JSONObject(it.getString(0)) else null }

    /** Takes over a deletion the server has just confirmed, without waiting for the next sync. */
    fun remove(kind: String, id: String) = transaction {
        delete("items", "kind=? AND id=?", arrayOf(kind, id))
        if (kind == "track") delete("samples", "track=?", arrayOf(id))
    }

    fun updated() = readableDatabase.rawQuery("SELECT updated FROM state WHERE ready=1", null)
        .use { if (it.moveToFirst()) it.getLong(0) else 0L }

    fun items(kind: String): List<JSONObject> = readableDatabase.rawQuery(
        "SELECT body FROM items,state WHERE ready=1 AND kind=? ORDER BY id", arrayOf(kind)
    ).use { rows -> buildList { while (rows.moveToNext()) add(JSONObject(rows.getString(0))) } }

    fun tracks(): List<String> = readableDatabase.rawQuery(
        "SELECT s.track FROM samples s JOIN items i ON i.kind='track' AND i.id=s.track AND i.dirty=0 JOIN state ON ready=1 GROUP BY s.track ORDER BY MAX(s.time) DESC", null
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    fun overview(from: Long, until: Long, tolerance: Double = 12.0): List<List<Fix>> {
        val out = ArrayList<List<Fix>>()
        var part = ArrayList<Fix>()
        var track: String? = null
        fun close() {
            if (part.size > 1) out.add(simplify(part, tolerance, 20))
            part = ArrayList()
        }
        readableDatabase.rawQuery(
            "SELECT s.track,time,lat,lon,seg,seq FROM samples s JOIN items i ON i.kind='track' AND i.id=s.track AND i.dirty=0 " +
                "JOIN state ON ready=1 WHERE time>=? AND time<? ORDER BY s.track,seg,seq", arrayOf(from.toString(), until.toString())
        ).use { rows ->
            while (rows.moveToNext()) {
                val fix = Fix(rows.getLong(1), rows.getDouble(2), rows.getDouble(3), Float.NaN, null, rows.getInt(4), rows.getInt(5))
                val id = rows.getString(0)
                if (id != track || part.lastOrNull()?.connectedTo(fix) == false) close()
                track = id
                part.add(fix)
            }
        }
        close()
        return out
    }

    /** Points around a place, in order, for [DayBook.near]. */
    fun around(box: DoubleArray, step: (String, Fix) -> Unit) = readableDatabase.rawQuery(
        "SELECT s.track,time,lat,lon,seg,seq FROM samples s JOIN items i ON i.kind='track' AND i.id=s.track AND i.dirty=0 JOIN state ON ready=1 " +
            "WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? ORDER BY s.track,seg,seq", box.map { it.toString() }.toTypedArray()
    ).use { rows -> while (rows.moveToNext()) step(rows.getString(0), Fix(rows.getLong(1), rows.getDouble(2), rows.getDouble(3), Float.NaN, null, rows.getInt(4), rows.getInt(5))) }

    /** Every visible point of a track in order, one at a time. */
    private fun each(id: String, step: (Fix) -> Unit) = readableDatabase.rawQuery(
        "SELECT time,lat,lon,seg,seq,alt FROM samples WHERE track=? ORDER BY seg,seq", arrayOf(id)
    ).use { rows ->
        while (rows.moveToNext()) step(Fix(rows.getLong(0), rows.getDouble(1), rows.getDouble(2),
            Float.NaN, if (rows.isNull(5)) null else rows.getDouble(5), rows.getInt(3), rows.getInt(4)))
    }

    /** Tracks the account has and this phone does not show yet. */
    fun missing(): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM items JOIN state WHERE kind='track' AND (dirty=1 OR ready=0)", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    fun read(id: String): List<Fix> = readableDatabase.rawQuery(
        "SELECT time,lat,lon,seg,seq,alt FROM samples,state WHERE ready=1 AND track=? AND EXISTS(SELECT 1 FROM items WHERE kind='track' AND id=track AND dirty=0) ORDER BY seg,seq LIMIT 200001",
        arrayOf(id.removePrefix("web:"))
    ).use { rows -> buildList {
        while (rows.moveToNext()) add(Fix(rows.getLong(0), rows.getDouble(1), rows.getDouble(2),
            Float.NaN, if (rows.isNull(5)) null else rows.getDouble(5), rows.getInt(3), rows.getInt(4)))
        check(size <= 200000) { "Strecke überschreitet das aktuelle Anzeigelimit." }
    } }
}
