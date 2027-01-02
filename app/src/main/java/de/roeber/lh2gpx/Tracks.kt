package de.roeber.lh2gpx

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.UUID

/** Key figures of one local recording, kept up to date while recording. */
data class TrackInfo(
    val id: String,
    val name: String?,
    val started: Long,
    val last: Long,
    val points: Int,
    val metres: Double,
    val climb: Double,
    val finished: Boolean,
    val uploaded: Int,
    /** Milliseconds of finished pauses between the first and the last point. */
    val paused: Long = 0
) {
    val seconds: Long get() = (last - started - paused).coerceAtLeast(0) / 1000
    val pendingUpload: Boolean get() = finished && uploaded < points
}

/**
 * Local originals. One shared connection per owner: a second connection of the
 * user interface used to answer "database is locked", which ended the recording.
 */
class Tracks private constructor(context: Context, val owner: String) :
    SQLiteOpenHelper(context, databaseName(owner), null, 5) {

    companion object {
        private val open = HashMap<String, Tracks>()
        fun get(context: Context, owner: String): Tracks = synchronized(open) {
            open.getOrPut(owner) { Tracks(context.applicationContext, owner) }
        }
        internal fun reset() = synchronized(open) { open.values.forEach { it.close() }; open.clear() }
        private const val FIX_COLUMNS = "time,lat,lon,accuracy,altitude,speed,steps,part"
    }

    init { setWriteAheadLoggingEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE fixes (track TEXT, time INTEGER, lat REAL, lon REAL, accuracy REAL, altitude REAL, speed REAL, steps INTEGER, part INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(track,time))")
        createTracks(db)
        createGaps(db)
    }

    private fun createGaps(db: SQLiteDatabase) =
        db.execSQL("CREATE TABLE gaps (track TEXT, start INTEGER, until INTEGER, cause TEXT NOT NULL, PRIMARY KEY(track,start))")

    private fun createTracks(db: SQLiteDatabase) = db.execSQL(
        "CREATE TABLE tracks (id TEXT PRIMARY KEY, name TEXT, started INTEGER NOT NULL, last INTEGER NOT NULL, " +
            "points INTEGER NOT NULL, metres REAL NOT NULL, climb REAL NOT NULL, finished INTEGER NOT NULL, " +
            "uploaded INTEGER NOT NULL DEFAULT 0, live INTEGER, renamed INTEGER NOT NULL DEFAULT 0)"
    )

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE fixes ADD COLUMN altitude REAL")
        if (oldVersion < 3) db.execSQL("ALTER TABLE fixes ADD COLUMN speed REAL")
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE fixes ADD COLUMN steps INTEGER")
            createGaps(db)
        }
        if (oldVersion < 5) {
            db.execSQL("ALTER TABLE fixes ADD COLUMN part INTEGER NOT NULL DEFAULT 0")
            if (oldVersion >= 3) {
                db.execSQL("ALTER TABLE tracks ADD COLUMN renamed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE tracks SET renamed=1 WHERE name IS NOT NULL")
            }
        }
        if (oldVersion < 3) {
            createTracks(db)
            val ids = db.rawQuery("SELECT DISTINCT track FROM fixes", null).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getString(0)) }
            }
            ids.forEach { rebuild(db, it, null) }
        }
    }

    private fun rebuild(db: SQLiteDatabase, id: String, name: String?) {
        val fixes = read(db, id)
        if (fixes.isEmpty()) return
        val sum = Summary.of(fixes)
        db.execSQL(
            "INSERT OR REPLACE INTO tracks(id,name,started,last,points,metres,climb,finished,renamed) VALUES(?,?,?,?,?,?,?,1,?)",
            arrayOf<Any?>(id, name, fixes.first().time, fixes.last().time, fixes.size, sum.metres, sum.climb, if (name == null) 0 else 1)
        )
    }

    private fun <T> SQLiteDatabase.transact(block: SQLiteDatabase.() -> T): T {
        beginTransactionNonExclusive()
        try {
            return block().also { setTransactionSuccessful() }
        } finally { endTransaction() }
    }

    private fun insert(db: SQLiteDatabase, id: String, fix: Fix) = db.execSQL(
        "INSERT OR IGNORE INTO fixes(track,$FIX_COLUMNS) VALUES(?,?,?,?,?,?,?,?,?)",
        arrayOf<Any?>(id, fix.time, fix.lat, fix.lon, fix.accuracy, fix.altitude, fix.speed, fix.steps, fix.part)
    )

    /** Stores one measurement. [live]: send later points of a new track to the web account. */
    fun append(id: String, fix: Fix, metres: Double = 0.0, climb: Double = 0.0, live: Boolean = false) {
        writableDatabase.transact {
            insert(this, id, fix)
            execSQL(
                "INSERT OR IGNORE INTO tracks(id,started,last,points,metres,climb,finished,live) VALUES(?,?,?,0,0,0,0,?)",
                arrayOf<Any?>(id, fix.time, fix.time, if (live) fix.time - 1 else null)
            )
            execSQL(
                "UPDATE tracks SET last=MAX(last,?),points=points+1,metres=metres+?,climb=climb+?,finished=0 WHERE id=?",
                arrayOf<Any?>(fix.time, metres, climb, id)
            )
        }
    }

    /** A track with the same first and last moment, within a second: the same file again. */
    fun known(fixes: List<Fix>): Boolean = readableDatabase.rawQuery("SELECT 1 FROM tracks WHERE ABS(started-?)<=1000 AND ABS(last-?)<=1000 LIMIT 1",
        arrayOf(fixes.first().time.toString(), fixes.last().time.toString())).use { it.moveToFirst() }

    /** Only the owner of the single copy may cut it. What the account already has would no longer fit. */
    fun trimmable(info: TrackInfo) = info.finished && info.uploaded == 0 && !sentLive(info.id)

    /** Keeps what was recorded from the first to the second moment. */
    fun trim(id: String, from: Long, until: Long) = writableDatabase.transact {
        val name = rawQuery("SELECT name FROM tracks WHERE id=?", arrayOf(id)).use { if (it.moveToFirst()) it.getString(0) else return@transact }
        execSQL("DELETE FROM fixes WHERE track=? AND (time<? OR time>?)", arrayOf<Any>(id, from, until))
        execSQL("DELETE FROM gaps WHERE track=? AND (start<? OR start>=?)", arrayOf<Any>(id, from, until))
        rebuild(this, id, name)
    }

    /** Adds a complete track, for example from a file. */
    fun import(name: String?, fixes: List<Fix>): String {
        val id = UUID.randomUUID().toString()
        writableDatabase.transact {
            fixes.forEach { insert(this, id, it) }
            rebuild(this, id, name)
        }
        return id
    }

    fun finish(id: String) = writableDatabase.execSQL("UPDATE tracks SET finished=1 WHERE id=?", arrayOf(id))

    /** After a crash nothing marks a recording as finished; [except] is still running. */
    fun finishAll(except: String?) =
        writableDatabase.execSQL("UPDATE tracks SET finished=1 WHERE finished=0 AND id<>?", arrayOf(except.orEmpty()))

    fun rename(id: String, name: String) =
        writableDatabase.execSQL("UPDATE tracks SET name=?,renamed=1 WHERE id=?", arrayOf(name.trim().take(80).ifEmpty { null }, id))

    /** Names given here that the account does not know yet, by recording. */
    fun renamed(): Map<String, String> = readableDatabase.rawQuery("SELECT id,name FROM tracks WHERE renamed=1 AND uploaded>0", null)
        .use { rows -> buildMap { while (rows.moveToNext()) put(rows.getString(0), rows.getString(1).orEmpty()) } }

    fun nameSent(id: String, name: String) =
        writableDatabase.execSQL("UPDATE tracks SET renamed=0 WHERE id=? AND IFNULL(name,'')=?", arrayOf(id, name))

    /** A name given on another device. One that still waits here wins. */
    fun nameReceived(id: String, name: String?) =
        writableDatabase.execSQL("UPDATE tracks SET name=? WHERE id=? AND renamed=0 AND uploaded>0", arrayOf(name, id))

    fun delete(id: String) = writableDatabase.transact {
        delete("fixes", "track=?", arrayOf(id))
        delete("gaps", "track=?", arrayOf(id))
        delete("tracks", "id=?", arrayOf(id))
    }

    fun uploaded(id: String, points: Int) =
        writableDatabase.execSQL("UPDATE tracks SET uploaded=? WHERE id=?", arrayOf<Any>(points, id))

    fun gap(id: String, gap: Gap) = writableDatabase.execSQL(
        "INSERT OR REPLACE INTO gaps(track,start,until,cause) VALUES(?,?,?,?)", arrayOf<Any>(id, gap.start, gap.end, gap.cause))

    fun gaps(id: String): List<Gap> = readableDatabase.rawQuery(
        "SELECT start,until,cause FROM gaps WHERE track=? ORDER BY start", arrayOf(id)
    ).use { rows -> buildList { while (rows.moveToNext()) add(Gap(rows.getLong(0), rows.getLong(1), rows.getString(2))) } }

    fun infos(): List<TrackInfo> = readableDatabase.rawQuery(
        "SELECT id,name,started,last,points,metres,climb,finished,uploaded,(SELECT IFNULL(SUM(until-start),0) FROM gaps " +
            "WHERE track=id AND cause='${Gap.PAUSED}' AND until>0 AND until<=last) FROM tracks ORDER BY last DESC", null
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) add(TrackInfo(rows.getString(0), rows.getString(1), rows.getLong(2), rows.getLong(3),
                rows.getInt(4), rows.getDouble(5), rows.getDouble(6), rows.getInt(7) == 1, rows.getInt(8), rows.getLong(9)))
        }
    }

    fun list(): List<String> = infos().map { it.id }

    fun read(id: String, after: Long = Long.MIN_VALUE): List<Fix> = read(readableDatabase, id, after)

    private fun read(db: SQLiteDatabase, id: String, after: Long = Long.MIN_VALUE): List<Fix> = db.rawQuery(
        "SELECT $FIX_COLUMNS FROM fixes WHERE track=? AND time>? ORDER BY time", arrayOf(id, after.toString())
    ).use { rows -> buildList(rows.count) { while (rows.moveToNext()) add(fix(rows)) } }

    /** Where the phone was at a moment of a recording: the closest point, at most five minutes away. */
    fun near(time: Long): Pair<Double, Double>? = readableDatabase.rawQuery(
        "SELECT lat,lon FROM fixes WHERE track IN (SELECT id FROM tracks WHERE started<=? AND last>=?) AND time BETWEEN ? AND ? ORDER BY ABS(time-?) LIMIT 1",
        arrayOf((time + 300_000).toString(), (time - 300_000).toString(), (time - 300_000).toString(), (time + 300_000).toString(), time.toString())
    ).use { if (it.moveToFirst()) it.getDouble(0) to it.getDouble(1) else null }

    /** Points around a place, in order, for [DayBook.near]. */
    fun around(box: DoubleArray, step: (String, Fix) -> Unit) = readableDatabase.rawQuery(
        "SELECT $FIX_COLUMNS,track FROM fixes WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? ORDER BY track,time", box.map { it.toString() }.toTypedArray()
    ).use { rows -> while (rows.moveToNext()) step(rows.getString(rows.columnCount - 1), fix(rows)) }

    fun latest(id: String): Fix? = readableDatabase.rawQuery(
        "SELECT $FIX_COLUMNS FROM fixes WHERE track=? ORDER BY time DESC LIMIT 1", arrayOf(id)
    ).use { if (it.moveToFirst()) fix(it) else null }

    private fun fix(rows: Cursor) = Fix(
        rows.getLong(0), rows.getDouble(1), rows.getDouble(2), rows.getFloat(3),
        if (rows.isNull(4)) null else rows.getDouble(4),
        speed = if (rows.isNull(5)) null else rows.getFloat(5),
        steps = if (rows.isNull(6)) null else rows.getInt(6),
        part = rows.getInt(7)
    )

    // The live queue is a position per track inside the originals: nothing waiting
    // can get lost, neither by a restart nor by days without a connection.

    /** Starts live sending for a running track from now on; earlier points stay private. */
    fun liveFromNow(id: String) =
        writableDatabase.execSQL("UPDATE tracks SET live=last WHERE id=? AND live IS NULL", arrayOf(id))

    /** Consent withdrawn: nothing that is still waiting may be sent. */
    fun liveOff() = writableDatabase.execSQL("UPDATE tracks SET live=NULL")

    fun nextLive(limit: Int = 256): Pair<String, List<Fix>>? {
        val (id, from) = readableDatabase.rawQuery(
            "SELECT id,live FROM tracks WHERE live IS NOT NULL AND live<last ORDER BY started LIMIT 1", null
        ).use { if (it.moveToFirst()) it.getString(0) to it.getLong(1) else return null }
        val fixes = readableDatabase.rawQuery(
            "SELECT $FIX_COLUMNS FROM fixes WHERE track=? AND time>? ORDER BY time LIMIT $limit", arrayOf(id, from.toString())
        ).use { rows -> buildList { while (rows.moveToNext()) add(fix(rows)) } }
        return if (fixes.isEmpty()) null else id to fixes
    }

    fun liveSent(id: String, until: Long) = writableDatabase.execSQL(
        "UPDATE tracks SET live=? WHERE id=? AND live IS NOT NULL AND live<?", arrayOf<Any>(until, id, until)
    )

    /** Whether at least part of this track went out live. */
    fun sentLive(id: String): Boolean = readableDatabase.rawQuery(
        "SELECT live IS NOT NULL FROM tracks WHERE id=?", arrayOf(id)).use { it.moveToFirst() && it.getInt(0) == 1 }

    fun liveWaiting(): Int = readableDatabase.rawQuery(
        "SELECT COUNT(*) FROM tracks t JOIN fixes f ON f.track=t.id AND f.time>t.live WHERE t.live IS NOT NULL AND t.live<t.last", null
    ).use { if (it.moveToFirst()) it.getInt(0) else 0 }
}
