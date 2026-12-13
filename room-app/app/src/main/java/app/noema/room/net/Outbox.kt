package app.noema.room.net

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject

/**
 * Every envelope is saved here first and deleted only when the backend acknowledges it,
 * so nothing is lost when Wi-Fi drops or the phone restarts. The backend ignores
 * duplicates, so resending after a lost acknowledgement is safe.
 */
class Outbox(context: Context) : SQLiteOpenHelper(context, "outbox.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE outbox (id TEXT PRIMARY KEY, json TEXT NOT NULL, created INTEGER NOT NULL, sent_at INTEGER)")
        db.execSQL("CREATE INDEX outbox_created ON outbox(created)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}

    @Synchronized
    fun add(envelope: JSONObject) {
        writableDatabase.insertWithOnConflict("outbox", null, ContentValues().apply {
            put("id", envelope.getString("id"))
            put("json", envelope.toString())
            put("created", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_IGNORE)
        trim()
    }

    @Synchronized
    fun markSent(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val now = System.currentTimeMillis()
        writableDatabase.execSQL(
            "UPDATE outbox SET sent_at = ? WHERE id IN (${ids.joinToString(",") { "?" }})",
            arrayOf<Any>(now, *ids.toTypedArray()),
        )
    }

    @Synchronized
    fun acknowledge(ids: Collection<String>) {
        if (ids.isEmpty()) return
        writableDatabase.delete("outbox", "id IN (${ids.joinToString(",") { "?" }})", ids.toTypedArray())
    }

    /** Envelopes never sent, or sent more than [resendAfterMs] ago without an acknowledgement. */
    @Synchronized
    fun pending(limit: Int, resendAfterMs: Long): List<JSONObject> {
        val cutoff = System.currentTimeMillis() - resendAfterMs
        readableDatabase.rawQuery(
            "SELECT json FROM outbox WHERE sent_at IS NULL OR sent_at < ? ORDER BY created LIMIT ?",
            arrayOf(cutoff.toString(), limit.toString()),
        ).use { c ->
            val out = ArrayList<JSONObject>(c.count)
            while (c.moveToNext()) runCatching { out += JSONObject(c.getString(0)) }
            return out
        }
    }

    @Synchronized
    fun size(): Long = readableDatabase.compileStatement("SELECT COUNT(*) FROM outbox").simpleQueryForLong()

    private fun trim() {
        if (size() > MAX_ROWS) {
            writableDatabase.execSQL(
                "DELETE FROM outbox WHERE id IN (SELECT id FROM outbox ORDER BY created LIMIT ?)",
                arrayOf<Any>(MAX_ROWS / 10),
            )
        }
    }

    companion object {
        private const val MAX_ROWS = 20_000L // about two weeks of readings
    }
}
