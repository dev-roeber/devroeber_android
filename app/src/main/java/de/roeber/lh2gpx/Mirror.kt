package de.roeber.lh2gpx

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private data class Position(val segment: Long, val sequence: Long): Comparable<Position> {
    override fun compareTo(other: Position) = compareValuesBy(this, other, Position::segment, Position::sequence)
}
private fun nextCursor(previous: String, cursor: String, more: Boolean): String {
    require(cursor.isEmpty() || cursor.matches(Regex("[0-9]+[.](track|photo|settings|zone)[.][a-f0-9-]{36}")))
    require(!more || previous != cursor)
    require(previous.isEmpty() || cursor.isNotEmpty())
    return cursor
}

// Keep the server copy separate from originals, including when a remote track
// was uploaded from this phone. Never treat a download as an outgoing capture.
class Mirror(context: Context, owner: String) :
    SQLiteOpenHelper(context, "web-" + databaseName(owner), null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE state(cursor TEXT, ready INTEGER, updated INTEGER)")
        db.execSQL("INSERT INTO state VALUES('',0,0)")
        db.execSQL("CREATE TABLE items(kind TEXT, id TEXT, body TEXT, dirty INTEGER, PRIMARY KEY(kind,id))")
        db.execSQL("CREATE TABLE samples(track TEXT, seg INTEGER, seq INTEGER, time INTEGER, lat REAL, lon REAL, alt REAL, PRIMARY KEY(track,seg,seq))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("Unknown mirror version")

    private fun transaction(block: SQLiteDatabase.() -> Unit) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.block()
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun invalidate(full: Boolean) = transaction {
        execSQL("UPDATE state SET ready=0")
        execSQL("DELETE FROM items WHERE kind='stats'")
        if (full) {
            execSQL("DELETE FROM items")
            execSQL("DELETE FROM samples")
            execSQL("UPDATE state SET cursor='',updated=0")
        }
    }

    private fun cursor() = readableDatabase.rawQuery("SELECT cursor FROM state", null).use {
        check(it.moveToFirst())
        it.getString(0)
    }

    fun refresh(full: Boolean, get: (String) -> JSONObject, points: (String) -> JSONArray) {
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
                    require(kind in setOf("track", "zone", "photo", "settings"))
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

        while (true) {
            val id = readableDatabase.rawQuery("SELECT id FROM items WHERE dirty=1 LIMIT 1", null)
                .use { if (it.moveToFirst()) it.getString(0) else null } ?: break
            var last = readableDatabase.rawQuery(
                "SELECT seg,seq FROM samples WHERE track=? ORDER BY seg DESC,seq DESC LIMIT 1", arrayOf(id)
            ).use { if (it.moveToFirst()) Position(it.getLong(0), it.getLong(1)) else null }
            do {
                val suffix = last?.let { "&after_segment=${it.segment}&after_seq=${it.sequence}" }.orEmpty()
                val rows = points("sync/tracks/$id/points?limit=2000$suffix")
                transaction {
                    for (n in 0 until rows.length()) {
                        val row = rows.getJSONArray(n)
                        val key = Position(row.getLong(0), row.getLong(1))
                        require(last?.let { key > it } != false)
                        val lat = row.getDouble(3)
                        val lon = row.getDouble(4)
                        require(lat in -90.0..90.0 && lon in -180.0..180.0)
                        execSQL("INSERT INTO samples VALUES(?,?,?,?,?,?,?)", arrayOf<Any?>(
                            id, key.segment, key.sequence, row.getLong(2), lat, lon,
                            if (row.isNull(5)) null else row.getDouble(5)))
                        last = key
                    }
                    if (rows.length() < 2000) execSQL("UPDATE items SET dirty=0 WHERE kind='track' AND id=?", arrayOf(id))
                }
            } while (rows.length() == 2000)
        }
        writableDatabase.execSQL("UPDATE state SET ready=1,updated=?", arrayOf(System.currentTimeMillis()))
    }

    fun saveStats(stats: JSONObject) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO items VALUES('stats','all',?,0)", arrayOf(stats.toString()))
    }

    fun updated() = readableDatabase.rawQuery("SELECT updated FROM state WHERE ready=1", null)
        .use { if (it.moveToFirst()) it.getLong(0) else 0L }

    fun items(kind: String): List<JSONObject> = readableDatabase.rawQuery(
        "SELECT body FROM items,state WHERE ready=1 AND kind=? ORDER BY id", arrayOf(kind)
    ).use { rows -> buildList { while (rows.moveToNext()) add(JSONObject(rows.getString(0))) } }

    fun tracks(): List<String> = readableDatabase.rawQuery(
        "SELECT track FROM samples,state WHERE ready=1 GROUP BY track ORDER BY MAX(time) DESC", null
    ).use { rows -> buildList { while (rows.moveToNext()) add(rows.getString(0)) } }

    fun read(id: String): List<Fix> = readableDatabase.rawQuery(
        "SELECT time,lat,lon,seg,seq,alt FROM samples,state WHERE ready=1 AND track=? ORDER BY seg,seq LIMIT 200001",
        arrayOf(id.removePrefix("web:"))
    ).use { rows -> buildList {
        while (rows.moveToNext()) add(Fix(rows.getLong(0), rows.getDouble(1), rows.getDouble(2),
            Float.NaN, if (rows.isNull(5)) null else rows.getDouble(5), rows.getInt(3), rows.getInt(4)))
        check(size <= 200000) { "Strecke überschreitet das aktuelle Anzeigelimit." }
    } }
}
