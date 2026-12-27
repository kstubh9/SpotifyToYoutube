package app.cratehop.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** One job of the runner and how it stands. The songs' own history is in the journal. */
data class RunRec(val id: String, val kind: String, val started: Long, val account: String, val finished: Long? = null, val open: Boolean = true, val paused: Boolean = false,
    /** "*" or the keys of some rows with commas between: the person asked to take this back. */
    val undo: String? = null, val need: String? = null, val resumeAt: Long = 0, val stop: String? = null, val fails: Int = 0, val moved: Int = 0, val canary: Boolean = false, val planned: Boolean = false, val prep: String? = null, val rows: String = "[]")
/** A song that waits for the person ("doubt") or was not found ("missing"). */
data class SongRec(val id: String, val kind: String, val run: String, val key: String, val uri: String, val json: String)

/** Everything Cratehop remembers. The backup of every changed playlist is part of the journal. Nothing here is a login. */
class Db(context: Context, name: String? = "cratehop.db") : SQLiteOpenHelper(context, name, null, 1) {
    /** Tests stop the app here, before and after every write. */
    @Volatile internal var step: () -> Unit = {}
    init { setWriteAheadLoggingEnabled(true) }

    /** FULL: a commit is on the storage chip when it returns, not just handed to Android. */
    override fun onConfigure(db: SQLiteDatabase) { db.execSQL("PRAGMA synchronous=FULL") }
    override fun onCreate(db: SQLiteDatabase) = TABLES.forEach(db::execSQL)
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    private var depth = 0
    /** All or nothing. */
    @Synchronized fun <T> tx(f: () -> T): T {
        if (depth > 0) return f()
        step()
        val db = writableDatabase; db.beginTransaction(); depth++
        val r = try { f().also { db.setTransactionSuccessful() } } finally { depth--; db.endTransaction() }
        step(); return r
    }
    private fun write(sql: String, vararg a: Any?) = tx { writableDatabase.execSQL(sql, a) }
    private fun <T> read(sql: String, vararg a: String, row: (Cursor) -> T): List<T> = writableDatabase.rawQuery(sql, a).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }
    /** Android cannot hand over a value of more than about 2 MB in one piece, and a large plan is bigger. */
    private fun long(column: String, table: String, where: String, key: String): String? {
        val n = read("SELECT length($column) FROM $table WHERE $where", key) { if (it.isNull(0)) -1 else it.getInt(0) }.firstOrNull() ?: return null
        return if (n < 0) null else buildString(n) { for (at in 1..n step PIECE) append(read("SELECT substr($column, $at, $PIECE) FROM $table WHERE $where", key) { it.getString(0) }[0]) }
    }
    internal fun pragma(name: String) = tx { read("PRAGMA $name") { it.getString(0) }[0] }

    // ---------- journal ----------
    fun append(job: String, type: String, at: Long, record: String) = write("INSERT INTO journal(job, type, at, record) VALUES(?, ?, ?, ?)", job, type, at, record)
    @Synchronized fun journal(job: String): List<String> = read("SELECT seq, CASE WHEN length(record) <= $PIECE THEN record END FROM journal WHERE job = ? ORDER BY seq", job) { it.getLong(0) to it.getString(1) }
        .map { (seq, r) -> r ?: long("record", "journal", "seq = ?", seq.toString())!! }
    /** When playlists were created lately, by any run: YouTube counts them together. */
    @Synchronized fun creates(since: Long): List<Long> = read("SELECT at FROM journal WHERE type = 'create' AND at > ? ORDER BY at", since.toString()) { it.getLong(0) }
    @Synchronized fun writes(since: Long, except: String): List<Long> = read("SELECT at FROM journal WHERE type IN ('add', 'remove', 'swapAdd', 'swapOut') AND at > ? AND job <> ? ORDER BY at", since.toString(), except) { it.getLong(0) }
    @Synchronized fun records(type: String, since: Long): List<String> = read("SELECT record FROM journal WHERE type = ? AND at > ?", type, since.toString()) { it.getString(0) }
    /** The phone's clock was ahead and is right again. What happened "in the future" counts as now, or its pauses and daily limits would last until then. */
    fun noFuture(now: Long) = tx {
        // Never two at the same moment: moments are what the daily limit counts.
        read("SELECT seq, at, record FROM journal WHERE type IN ('add', 'remove', 'create', 'created', 'throttled', 'gate', 'swapAdd', 'swapOut') AND at > ? ORDER BY seq DESC", now.toString()) { Triple(it.getLong(0), it.getLong(1), it.getString(2)) }.forEachIndexed { i, (seq, at, record) ->
            val t = now - i; write("UPDATE journal SET at = ?, record = ? WHERE seq = ?", t, record.replaceFirst(TIME, "\"t\":$t").replace(UNTIL) { "\"until\":" + (it.groupValues[1].toDouble() - (at - t)) }, seq) }
    }

    // ---------- runs ----------
    fun save(r: RunRec, plan: String? = null) = tx {
        val v = ContentValues().apply { put("id", r.id); put("kind", r.kind); put("started", r.started); put("account", r.account); put("finished", r.finished); put("open", r.open); put("paused", r.paused); put("undo", r.undo); put("need", r.need)
            put("resumeAt", r.resumeAt); put("stop", r.stop); put("fails", r.fails); put("moved", r.moved); put("canary", r.canary); put("prep", r.prep); put("results", r.rows); if (plan != null) put("plan", plan) }
        if (writableDatabase.update("runs", v, "id = ?", arrayOf(r.id)) == 0) writableDatabase.insertOrThrow("runs", null, v)
        Unit
    }
    @Synchronized fun runs(): List<RunRec> = read("SELECT id, kind, started, account, finished, open, paused, undo, need, resumeAt, stop, fails, moved, canary, plan IS NOT NULL, prep, results FROM runs ORDER BY started, id") {
        RunRec(it.getString(0), it.getString(1), it.getLong(2), it.getString(3), if (it.isNull(4)) null else it.getLong(4), it.getInt(5) > 0, it.getInt(6) > 0, it.getString(7), it.getString(8), it.getLong(9), it.getString(10), it.getInt(11), it.getInt(12), it.getInt(13) > 0, it.getInt(14) > 0, it.getString(15), it.getString(16)) }
    fun run(id: String) = runs().firstOrNull { it.id == id }
    @Synchronized fun plan(id: String): String? = long("plan", "runs", "id = ?", id)
    /** Changes one run as it is now, so two sides changing different things do not overwrite each other. */
    fun change(id: String, plan: String? = null, f: (RunRec) -> RunRec) = tx { run(id)?.let { save(f(it), plan) }; Unit }

    // ---------- small things ----------
    fun put(k: String, v: String?) = if (v == null) write("DELETE FROM kv WHERE k = ?", k) else write("INSERT OR REPLACE INTO kv(k, v) VALUES(?, ?)", k, v)
    @Synchronized operator fun get(k: String): String? = long("v", "kv", "k = ?", k)
    fun note(k: String, v: String, at: Long) = write("INSERT OR REPLACE INTO notes(k, v, at, sure) VALUES(?, ?, ?, ?)", k, v, at, if ("\"status\":\"match\"" in v) 1 else 0)
    @Synchronized fun notes(): Map<String, String> = read("SELECT k, v FROM notes") { it.getString(0) to it.getString(1) }.toMap()
    /** Songs that were not found may have been added to YouTube Music since. */
    fun forgetOldMisses(before: Long) = write("DELETE FROM notes WHERE sure = 0 AND at < ?", before)

    // ---------- songs the person should look at ----------
    fun song(s: SongRec) = write("INSERT OR REPLACE INTO songs(id, kind, run, key, uri, json) VALUES(?, ?, ?, ?, ?, ?)", s.id, s.kind, s.run, s.key, s.uri, s.json)
    @Synchronized fun songs(): List<SongRec> = read("SELECT id, kind, run, key, uri, json FROM songs ORDER BY rowid") { SongRec(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5)) }
    fun dropSong(id: String) = write("DELETE FROM songs WHERE id = ?", id)
    fun dropSongs(run: String, key: String?) = if (key == null) write("DELETE FROM songs WHERE run = ?", run) else write("DELETE FROM songs WHERE run = ? AND key = ?", run, key)
    /** video "" = never ask about this song again. */
    fun reject(uri: String, key: String, video: String) = write("INSERT OR IGNORE INTO rejected(uri, key, video) VALUES(?, ?, ?)", uri, key, video)
    @Synchronized fun rejected(): List<Triple<String, String, String>> = read("SELECT uri, key, video FROM rejected") { Triple(it.getString(0), it.getString(1), it.getString(2)) }

    // ---------- what Spotify had last time ----------
    /** all = false adds to what is known: after a read that was not complete, a song that is absent says nothing. */
    fun remember(list: String, uris: Collection<String>, all: Boolean) = tx {
        if (all) write("DELETE FROM known WHERE list = ?", list)
        writableDatabase.compileStatement("INSERT OR IGNORE INTO known(list, uri) VALUES(?, ?)").use { s -> for (u in uris) { s.bindString(1, list); s.bindString(2, u); s.executeInsert() } }
    }
    @Synchronized fun known(list: String): Set<String> = read("SELECT uri FROM known WHERE list = ?", list) { it.getString(0) }.toSet()
    fun forget(list: String) = write("DELETE FROM known WHERE list = ?", list)

    fun wipe() { tx { for (t in listOf("journal", "runs", "kv", "notes", "songs", "rejected", "known")) writableDatabase.execSQL("DELETE FROM $t") }; writableDatabase.execSQL("VACUUM"); pragmaTruncate() }
    private fun pragmaTruncate() { writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() } }

    private companion object {
        const val PIECE = 300_000
        val TIME = Regex("\"t\":\\d+"); val UNTIL = Regex("\"until\":(\\d+(?:\\.\\d+)?)")
        val TABLES = listOf(
            "CREATE TABLE journal(seq INTEGER PRIMARY KEY AUTOINCREMENT, job TEXT NOT NULL, type TEXT NOT NULL, at INTEGER NOT NULL, record TEXT NOT NULL)", "CREATE INDEX journal_job ON journal(job, seq)", "CREATE INDEX journal_type ON journal(type, at)",
            "CREATE TABLE runs(id TEXT PRIMARY KEY, kind TEXT NOT NULL, started INTEGER NOT NULL, account TEXT NOT NULL, finished INTEGER, open INTEGER NOT NULL, paused INTEGER NOT NULL, undo TEXT, need TEXT, resumeAt INTEGER NOT NULL, stop TEXT, fails INTEGER NOT NULL, moved INTEGER NOT NULL, canary INTEGER NOT NULL, plan TEXT, prep TEXT, results TEXT NOT NULL)",
            "CREATE TABLE kv(k TEXT PRIMARY KEY, v TEXT NOT NULL)", "CREATE TABLE notes(k TEXT PRIMARY KEY, v TEXT NOT NULL, at INTEGER NOT NULL, sure INTEGER NOT NULL)",
            "CREATE TABLE songs(id TEXT PRIMARY KEY, kind TEXT NOT NULL, run TEXT NOT NULL, key TEXT NOT NULL, uri TEXT NOT NULL, json TEXT NOT NULL)", "CREATE TABLE rejected(uri TEXT NOT NULL, key TEXT NOT NULL, video TEXT NOT NULL, PRIMARY KEY(uri, key, video))",
            "CREATE TABLE known(list TEXT NOT NULL, uri TEXT NOT NULL, PRIMARY KEY(list, uri))")
    }
}
