package com.avidviewer.tv.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** What a streamed save did: [fill]'s result, how many titles were added, and whether they replaced the old ones. */
data class Ingest<T>(val result: T, val added: Int, val committed: Boolean)

/**
 * Movies and series of every playlist, on the device (SQLite), so screens read a page at a time
 * instead of holding the whole catalog in memory (menu audit DATA-01, work plan 1.5).
 *
 * Columns: k key, p playlist, t kind (movie/series/episode), g kind group ("movie" for movies and
 * episodes, "series" for series), c category ("Other" when blank), n name, nn normalized name (for
 * search and matching), l logo, u url, s series id, a added, r rating, y year, o position in the
 * provider's list, h hidden (1 when the title or its category is hidden by the user), tk the
 * stream address token (ChannelKeys.token), to follow saved choices when keys change, lr the
 * language rank (Language.rank: 0 English … 3 other), so a title listed once shows its English copy.
 */
class Catalog(context: Context) : SQLiteOpenHelper(context.applicationContext, "catalog.db", null, 7) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE title (k TEXT PRIMARY KEY, p TEXT NOT NULL, t TEXT NOT NULL, g TEXT NOT NULL, c TEXT NOT NULL,
               n TEXT NOT NULL, nn TEXT NOT NULL, l TEXT, u TEXT NOT NULL, s TEXT, a INTEGER NOT NULL DEFAULT 0,
               r TEXT NOT NULL DEFAULT '', y TEXT NOT NULL DEFAULT '', o INTEGER NOT NULL, h INTEGER NOT NULL DEFAULT 0, tk TEXT,
               lr INTEGER NOT NULL DEFAULT -1, rep INTEGER NOT NULL DEFAULT 1, repc INTEGER NOT NULL DEFAULT 1,
               rept INTEGER NOT NULL DEFAULT 1)""",
        )
        db.execSQL("CREATE INDEX title_list ON title (g, h, c, p, o)")
        db.execSQL("CREATE INDEX title_all ON title (g, h, p, o)")
        db.execSQL("CREATE INDEX title_added ON title (g, a)")
        db.execSQL("CREATE INDEX title_name ON title (g, nn)")
        db.execSQL("CREATE INDEX title_playlist ON title (p, o)")
        db.execSQL("CREATE TABLE source (p TEXT PRIMARY KEY, saved INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX title_token ON title (p, tk)")
        LiveDb.create(db)
        createGenres(db)
    }

    /**
     * 6 (Nov 21, 2026): TMDB genres per title, kept apart from the downloaded rows so they survive every download.
     * Keyed by [GENRE_KEY] (the kind and the name without provider tags, as titles are grouped), so all copies of a
     * title share one lookup. genre_done: looked up (matched = 0: TMDB had no match), with TMDB's rating and votes.
     */
    private fun createGenres(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS genre_done (gk TEXT PRIMARY KEY, at INTEGER NOT NULL, matched INTEGER NOT NULL, r REAL NOT NULL DEFAULT 0, v INTEGER NOT NULL DEFAULT 0, tid INTEGER NOT NULL DEFAULT 0)")
        db.execSQL("CREATE INDEX IF NOT EXISTS genre_done_tid ON genre_done (tid)")
        // This week's TMDB trending titles, by genre key, in TMDB's order (only those on the user's playlists show).
        db.execSQL("CREATE TABLE IF NOT EXISTS trending (gk TEXT PRIMARY KEY, pos INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE IF NOT EXISTS title_genre (gk TEXT NOT NULL, genre INTEGER NOT NULL, PRIMARY KEY (genre, gk))")
        db.execSQL("CREATE INDEX IF NOT EXISTS title_genre_gk ON title_genre (gk)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 2: stream-address token, to follow titles to new keys after a download (ChannelKeys).
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE title ADD COLUMN tk TEXT")
            db.execSQL("CREATE INDEX title_token ON title (p, tk)")
        }
        // 3: live channels and guide programmes (LiveDb).
        if (oldVersion < 3) LiveDb.create(db)
        // 4: language rank, so Movies and Series list each title once with its English copy.
        // Only the column here (-1 = not worked out yet): [fillLanguages] fills it in the background.
        // 1.0.160 worked out every title inside the upgrade, which held the database (live channels
        // too) for minutes on a big catalog; Fire TV closed the app and the upgrade started over.
        if (oldVersion < 4) db.execSQL("ALTER TABLE title ADD COLUMN lr INTEGER NOT NULL DEFAULT -1")
        // 5: the copy that stands for each title, worked out by [regroup] in the background (1 until then).
        // 1.0.160–162 grouped titles inside every page read, on the screen's thread: a big catalog
        // took seconds per page and froze Movies and Series.
        if (oldVersion < 5) {
            db.execSQL("ALTER TABLE title ADD COLUMN rep INTEGER NOT NULL DEFAULT 1")
            db.execSQL("ALTER TABLE title ADD COLUMN repc INTEGER NOT NULL DEFAULT 1")
        }
        if (oldVersion < 6) createGenres(db)
        // 7 (Nov 26, 2026): the TMDB title each lookup matched (tid), and rept: the copy that stands for a TMDB title in
        // the lists TMDB ranks (Top rated, Trending, genres, rating order), so copies a provider named differently
        // ("SC - Batman: Knightfall Part 1: Knightfall" and "Batman: Knightfall Part 1") show once there.
        // Lookups saved before have no tid and are done again, a few at a time, in the background.
        if (oldVersion < 7) {
            if (oldVersion >= 6) {
                db.execSQL("ALTER TABLE genre_done ADD COLUMN tid INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS genre_done_tid ON genre_done (tid)")
            }
            db.execSQL("ALTER TABLE title ADD COLUMN rept INTEGER NOT NULL DEFAULT 1")
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) db.execSQL("CREATE TABLE IF NOT EXISTS grouped (what TEXT PRIMARY KEY, sig TEXT NOT NULL)")
    }

    /**
     * Dec 25, 2026 (#69): the marks were worked out again at every start, though nothing had changed: 1 to 15 minutes on
     * some TVs, with every title's row written again. What they were worked out for is kept beside them, in the same
     * transaction, and forgotten by anything that changes titles.
     */
    fun regroupIfNeeded(pids: List<String>): Boolean {
        if (!isGrouped("titles", pids)) { regroup(pids); return true }
        // TMDB lookups saved since then change only which copy stands for a TMDB title.
        if (!isGrouped("tmdb", pids)) { regroupByTmdb(pids); return true }
        return false
    }
    private fun isGrouped(what: String, pids: List<String>): Boolean =
        readableDatabase.rawQuery("SELECT 1 FROM grouped WHERE what = ? AND sig = ?", arrayOf(what, pids.joinToString("|"))).use { it.moveToFirst() }
    private fun groupedNow(db: SQLiteDatabase, what: String, pids: List<String>) =
        db.execSQL("INSERT OR REPLACE INTO grouped (what, sig) VALUES (?, ?)", arrayOf(what, pids.joinToString("|")))
    /** Grows with every change to the titles, so a change made while [regroup] runs isn't taken for grouped. */
    private val regroupMark = java.util.concurrent.atomic.AtomicInteger()
    private fun changed(db: SQLiteDatabase) { regroupMark.incrementAndGet(); ungroup(db) }
    private fun ungroup(db: SQLiteDatabase) = db.execSQL("DELETE FROM grouped WHERE what = 'titles'")

    /**
     * Marks the copy that stands for each title (rep: across everything; repc: within its category):
     * English first, then unmarked, multi-language, other languages; then the playlists' order and the
     * list order. Hidden titles and playlists not in [pids] are left out. Lists with [Query.grouped]
     * then just read the marked rows. Takes a second or two on a big catalog: call off the main thread,
     * after a download, a change of hidden titles, or when the languages have been filled in.
     */
    fun regroup(pids: List<String>) {
        val db = writableDatabase
        val mark = regroupMark.get()
        val pl = if (pids.isEmpty()) "0" else "CASE p ${pids.mapIndexed { i, p -> "WHEN '${p.replace("'", "''")}' THEN $i" }.joinToString(" ")} ELSE ${pids.size} END"
        val pick = "MIN((CASE WHEN lr < 0 THEN 1 ELSE lr END) * $RANK + ($pl) * $PER_PLAYLIST + o)"
        val inPids = if (pids.isEmpty()) "0" else "p IN (${pids.joinToString(",") { "'" + it.replace("'", "''") + "'" }})"
        ungroup(db)
        for (g in listOf("movie", "series")) {
            db.beginTransaction()
            try {
                db.execSQL("UPDATE title SET rep = 1 - rep WHERE g = ? AND rep <> (CASE WHEN rowid IN (SELECT r FROM (SELECT rowid AS r, $pick FROM title WHERE g = ? AND h = 0 AND $inPids GROUP BY $GROUP_KEY)) THEN 1 ELSE 0 END)", arrayOf(g, g))
                db.execSQL("UPDATE title SET repc = 1 - repc WHERE g = ? AND repc <> (CASE WHEN rowid IN (SELECT r FROM (SELECT rowid AS r, $pick FROM title WHERE g = ? AND h = 0 AND $inPids GROUP BY c, $GROUP_KEY)) THEN 1 ELSE 0 END)", arrayOf(g, g))
                regroupTmdb(db, g, pick)
                // With the last ones: a title changed between the two kinds has already forgotten it, and is done again.
                if (g == "series" && regroupMark.get() == mark) { groupedNow(db, "titles", pids); groupedNow(db, "tmdb", pids) }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    /**
     * rept (Nov 26, 2026): among the copies that stand for their title ([rep]), one per TMDB match: copies whose
     * names differ but that TMDB matched to the same title show once in the lists TMDB ranks. Titles not matched
     * (or not looked up yet) keep their own.
     */
    private fun regroupTmdb(db: SQLiteDatabase, g: String, pick: String) {
        db.execSQL(
            // Only the rows that change are written (Dec 25, 2026, #69).
            "UPDATE title SET rept = 1 - rept WHERE g = ? AND rept <> (CASE WHEN rep = 0 THEN 0 " +
                "WHEN NOT EXISTS (SELECT 1 FROM genre_done d WHERE d.gk = $GENRE_KEY AND d.tid > 0) THEN 1 " +
                "WHEN rowid IN (SELECT r FROM (SELECT title.rowid AS r, $pick FROM title JOIN genre_done d ON d.gk = $GENRE_KEY " +
                "WHERE title.g = ? AND title.rep = 1 AND d.tid > 0 GROUP BY d.tid)) THEN 1 ELSE 0 END)",
            arrayOf(g, g),
        )
    }

    /** Works out [regroupTmdb] again for both kinds (after lookups were saved). */
    fun regroupByTmdb(pids: List<String>) {
        val db = writableDatabase
        val mark = regroupMark.get()
        val pl = if (pids.isEmpty()) "0" else "CASE p ${pids.mapIndexed { i, p -> "WHEN '${p.replace("'", "''")}' THEN $i" }.joinToString(" ")} ELSE ${pids.size} END"
        val pick = "MIN((CASE WHEN lr < 0 THEN 1 ELSE lr END) * $RANK + ($pl) * $PER_PLAYLIST + o)"
        for (g in listOf("movie", "series")) {
            db.beginTransaction()
            try {
                regroupTmdb(db, g, pick)
                if (g == "series" && regroupMark.get() == mark) groupedNow(db, "tmdb", pids)
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
        }
    }

    /**
     * Works out the language of titles saved before version 4, a few hundred at a time in short
     * transactions, so other reads (channels, the guide) never wait long. Returns how many were done.
     * Call off the main thread.
     */
    fun fillLanguages(batch: Int = 400, pause: () -> Unit = { Thread.sleep(15) }): Int {
        var done = 0
        val db = writableDatabase
        while (true) {
            val rows = db.rawQuery("SELECT rowid, n, c FROM title WHERE lr < 0 LIMIT $batch", null).use { c ->
                val l = ArrayList<Triple<Long, String, String?>>(batch); while (c.moveToNext()) l.add(Triple(c.getLong(0), c.getString(1), c.getString(2))); l
            }
            if (rows.isEmpty()) return done
            db.beginTransaction()
            try {
                changed(db)
                val st = db.compileStatement("UPDATE title SET lr = ? WHERE rowid = ?")
                for ((id, n, cat) in rows) { st.clearBindings(); st.bindLong(1, langRank(n, cat).toLong()); st.bindLong(2, id); st.executeUpdateDelete() }
                db.setTransactionSuccessful()
            } finally { db.endTransaction() }
            done += rows.size
            pause()
        }
    }

    /** True while some titles still wait for [fillLanguages]. */
    /**
     * Works out every title's normalized name again with today's rules ([Tmdb.normalize]), in short batches, and
     * returns how many changed. For catalogs saved before a rule changed (#14, 1.5.1); call off the main thread,
     * then [regroup].
     */
    fun renormalize(batch: Int = 2000): Int {
        var changed = 0
        var last = 0L
        val db = writableDatabase
        while (true) {
            val rows = db.rawQuery("SELECT rowid, n, nn FROM title WHERE rowid > ? ORDER BY rowid LIMIT $batch", arrayOf(last.toString())).use { c ->
                val l = ArrayList<Triple<Long, String, String>>(batch); while (c.moveToNext()) l.add(Triple(c.getLong(0), c.getString(1), c.getString(2))); l
            }
            if (rows.isEmpty()) return changed
            last = rows.last().first
            val updates = rows.mapNotNull { (id, n, nn) -> Tmdb.normalize(n).takeIf { it != nn }?.let { id to it } }
            if (updates.isNotEmpty()) {
                db.beginTransaction()
                try {
                    changed(db)
                    val st = db.compileStatement("UPDATE title SET nn = ? WHERE rowid = ?")
                    updates.forEach { (id, nn) -> st.clearBindings(); st.bindString(1, nn); st.bindLong(2, id); st.executeUpdateDelete() }
                    db.setTransactionSuccessful()
                } finally { db.endTransaction() }
                changed += updates.size
            }
        }
    }

    fun needsLanguages(): Boolean = readableDatabase.rawQuery("SELECT 1 FROM title WHERE lr < 0 LIMIT 1", null).use { it.moveToFirst() }

    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }

    companion object {
        fun group(kind: String) = if (kind == "series") "series" else "movie"
        fun cat(v: VodItem) = v.category.ifBlank { "Other" }
        fun langRank(name: String, category: String?) = Language.rank(Language.of(name, category))
        /** Language rank × this + position orders a title's copies: English first, then list order. */
        private const val RANK = 100_000_000_000_000L
        private const val PER_PLAYLIST = 10_000_000_000L
        /** What folds copies together: the normalized name (a title with no usable name stays on its own). */
        private const val GROUP_KEY = "(CASE WHEN nn = '' THEN k ELSE nn END)"
        private const val BY_NAME = "INDEXED BY title_name"
        /** A title's key in the genre tables: its kind group and [GROUP_KEY]. Matches [genreKeyOf]. */
        private const val GENRE_KEY = "(title.g || '|' || (CASE WHEN title.nn = '' THEN title.k ELSE title.nn END))"
        const val SORT_AZ = "az"
        const val SORT_RATING = "rating"
        const val SORT_ADDED = "added"
        const val GENRE_OTHER = -1
        const val GENRE_PENDING = -2
        /** This week's TMDB trending titles that are on the user's playlists. */
        const val GENRE_TRENDING = -3
        /** The best-rated titles on the user's playlists (TMDB rating, enough votes), best first. */
        const val GENRE_TOP = -4
        const val TOP_LIMIT = 100
        private const val TOP_VOTES = 250
        private const val TOP_RATING = 7.0
        private const val COLS = "k, p, t, c, n, l, u, s, a, r, y"
        fun read(c: Cursor) = VodItem(
            key = c.getString(0), playlistId = c.getString(1), kind = c.getString(2), category = c.getString(3),
            name = c.getString(4), logo = c.getString(5), url = c.getString(6), seriesId = c.getString(7),
            added = c.getLong(8), rating = c.getString(9), year = c.getString(10),
        )
    }

    /** When this playlist's titles were last saved (0 = never). */
    fun savedAt(pid: String): Long = readableDatabase.rawQuery("SELECT saved FROM source WHERE p = ?", arrayOf(pid)).use { if (it.moveToFirst()) it.getLong(0) else 0L }

    fun has(pid: String): Boolean = savedAt(pid) > 0L

    /**
     * Replaces a playlist's titles, in batches inside one transaction (readers see the old list until it
     * commits). [hidden] says which titles the user has hidden.
     */
    fun replace(pid: String, items: Sequence<VodItem>, hidden: (VodItem) -> Boolean) {
        replacing(pid, hidden) { add -> items.forEach(add) }
    }

    /**
     * Replaces a playlist's titles with what [fill] hands to `add`, as it reads them (a download can
     * stream straight in, nothing is collected in memory). One transaction: readers keep seeing the old
     * titles until it commits, and if [fill] throws (a failed download) the old titles stay.
     * The first title with a given key wins, as before. [keep] decides, once [fill] is done, whether
     * the new titles replace the old (false keeps the old ones, e.g. when part of a download failed).
     */
    fun <T> replacing(
        pid: String,
        hidden: (VodItem) -> Boolean,
        keep: (result: T, added: Int) -> Boolean = { _, _ -> true },
        fill: ((VodItem) -> Unit) -> T,
    ): Ingest<T> {
        val db = writableDatabase
        db.beginTransaction()
        try {
            changed(db)
            db.delete("title", "p = ?", arrayOf(pid))
            val st = db.compileStatement("INSERT OR IGNORE INTO title (k, p, t, g, c, n, nn, l, u, s, a, r, y, o, h, tk, lr) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")
            var o = 0L
            var added = 0
            val result = fill { v ->
                st.clearBindings()
                st.bindString(1, v.key); st.bindString(2, pid); st.bindString(3, v.kind); st.bindString(4, group(v.kind)); st.bindString(5, cat(v))
                st.bindString(6, v.name); st.bindString(7, Tmdb.normalize(v.name))
                if (v.logo != null) st.bindString(8, v.logo) else st.bindNull(8)
                st.bindString(9, v.url)
                if (v.seriesId != null) st.bindString(10, v.seriesId) else st.bindNull(10)
                st.bindLong(11, v.added); st.bindString(12, v.rating); st.bindString(13, v.year); st.bindLong(14, o++); st.bindLong(15, if (hidden(v)) 1 else 0)
                st.bindString(16, ChannelKeys.token(v.url))
                st.bindLong(17, langRank(v.name, cat(v)).toLong())
                if (st.executeInsert() != -1L) added++
            }
            if (!keep(result, added)) return Ingest(result, added, committed = false)
            db.insertWithOnConflict("source", null, ContentValues().apply { put("p", pid); put("saved", System.currentTimeMillis()) }, SQLiteDatabase.CONFLICT_REPLACE)
            db.setTransactionSuccessful()
            return Ingest(result, added, committed = true)
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Old key → new key for titles the user's choices point at, looked up in the newly saved titles:
     * same stream address first, then name + category, then a name that appears only once
     * (the same rules as [ChannelKeys.remap], without loading the whole new list).
     */
    fun remap(pid: String, old: List<ChannelKeys.Ref>): Map<String, String> {
        if (old.isEmpty()) return emptyMap()
        val db = readableDatabase
        val out = HashMap<String, String>()
        val taken = HashSet<String>()
        val unmatched = ArrayList<ChannelKeys.Ref>()
        fun keys(sql: String, args: Array<String>): List<String> =
            db.rawQuery(sql, args).use { c -> val l = ArrayList<String>(); while (c.moveToNext()) l.add(c.getString(0)); l }
        // Same key, same address: nothing moved.
        for (o in old) {
            if (keys("SELECT k FROM title WHERE p = ? AND k = ? AND tk = ?", arrayOf(pid, o.key, o.token)).isNotEmpty()) taken.add(o.key)
            else unmatched.add(o)
        }
        val byToken = HashMap<ChannelKeys.Ref, List<String>>()
        for (o in unmatched) byToken[o] = keys("SELECT k FROM title WHERE p = ? AND tk = ? ORDER BY o LIMIT 8", arrayOf(pid, o.token))
        // Name fallbacks: one pass over the playlist, keeping only rows whose name one of the refs needs.
        val wantedNames = unmatched.filter { byToken[it].isNullOrEmpty() }.mapTo(HashSet()) { ChannelKeys.norm(it.name) }
        val byName = HashMap<String, MutableList<Pair<String, String>>>()   // norm name → (key, norm category), in list order
        if (wantedNames.isNotEmpty()) db.rawQuery("SELECT k, n, c FROM title WHERE p = ? ORDER BY o", arrayOf(pid)).use { c ->
            while (c.moveToNext()) {
                val n = ChannelKeys.norm(c.getString(1))
                if (n in wantedNames) byName.getOrPut(n) { ArrayList() }.add(c.getString(0) to ChannelKeys.norm(c.getString(2)))
            }
        }
        for (o in unmatched) {
            val n = ChannelKeys.norm(o.name)
            val named = byName[n].orEmpty()
            val hit = byToken[o].orEmpty().firstOrNull { it !in taken }
                ?: named.filter { it.second == ChannelKeys.norm(o.group.ifBlank { "Other" }) }.map { it.first }.firstOrNull { it !in taken }
                ?: named.takeIf { it.size == 1 }?.first()?.first?.takeIf { it !in taken }
            if (hit != null) { taken.add(hit); if (hit != o.key) out[o.key] = hit }
        }
        return out
    }

    /** Makes the next sync download this playlist's titles again (they stay visible meanwhile). */
    fun markStale(pid: String) { writableDatabase.execSQL("UPDATE source SET saved = 1 WHERE p = ?", arrayOf(pid)) }

    /** Drops titles of playlists that no longer exist. */
    fun retainOnly(pids: Collection<String>) {
        val keep = pids.toSet()
        val all = readableDatabase.rawQuery("SELECT p FROM source", null).use { c -> val out = ArrayList<String>(); while (c.moveToNext()) out.add(c.getString(0)); out }
        all.filter { it !in keep }.forEach { delete(it) }
    }

    fun delete(pid: String) {
        val db = writableDatabase
        changed(db)
        db.delete("title", "p = ?", arrayOf(pid))
        db.delete("source", "p = ?", arrayOf(pid))
    }

    /** Recomputes the hidden flag from the user's hidden categories ("movie|pid|cat") and titles. */
    fun applyHidden(hiddenCats: Set<String>, hiddenTitles: Set<String>, onlyCats: Set<String>? = null) {
        noteWrite()
        val db = writableDatabase
        db.beginTransaction()
        try {
            changed(db)
            db.execSQL("UPDATE title SET h = 0, rep = 1, repc = 1, rept = 1 WHERE h = 1")
            // A Kids profile: everything is hidden except its chosen categories ("movie|playlistId|category").
            if (onlyCats != null) {
                db.execSQL("UPDATE title SET h = 1")
                for (key in onlyCats) {
                    val parts = key.split('|', limit = 3)
                    if (parts.size == 3) db.execSQL("UPDATE title SET h = 0 WHERE g = ? AND p = ? AND c = ?", arrayOf(parts[0], parts[1], parts[2]))
                }
            }
            for (key in hiddenCats) {
                val parts = key.split('|', limit = 3)
                if (parts.size == 3) db.execSQL("UPDATE title SET h = 1 WHERE g = ? AND p = ? AND c = ?", arrayOf(parts[0], parts[1], parts[2]))
            }
            hiddenTitles.chunked(400).forEach { chunk ->
                db.execSQL("UPDATE title SET h = 1 WHERE k IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray())
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Applies only what changed in the hidden categories and titles (fast enough to run as the user
     * presses the button, so lists are right immediately).
     */
    fun applyHiddenChange(beforeCats: Set<String>, afterCats: Set<String>, beforeTitles: Set<String>, afterTitles: Set<String>) {
        noteWrite()
        val db = writableDatabase
        fun catArgs(key: String) = key.split('|', limit = 3).takeIf { it.size == 3 }?.toTypedArray()
        db.beginTransaction()
        try {
            changed(db)
            for (k in afterCats - beforeCats) catArgs(k)?.let { db.execSQL("UPDATE title SET h = 1 WHERE g = ? AND p = ? AND c = ?", it) }
            for (k in beforeCats - afterCats) catArgs(k)?.let { a ->
                db.execSQL("UPDATE title SET h = 0, rep = 1, repc = 1, rept = 1 WHERE g = ? AND p = ? AND c = ?", a)
                afterTitles.chunked(400).forEach { ch -> db.execSQL("UPDATE title SET h = 1 WHERE g = ? AND p = ? AND c = ? AND k IN (${ch.joinToString(",") { "?" }})", a + ch) }
            }
            (afterTitles - beforeTitles).chunked(400).forEach { ch -> db.execSQL("UPDATE title SET h = 1 WHERE k IN (${ch.joinToString(",") { "?" }})", ch.toTypedArray()) }
            val shown = (beforeTitles - afterTitles).toList()
            shown.chunked(400).forEach { ch ->
                db.execSQL("UPDATE title SET h = 0, rep = 1, repc = 1, rept = 1 WHERE k IN (${ch.joinToString(",") { "?" }})", ch.toTypedArray())
                for (k in afterCats) catArgs(k)?.let { a -> db.execSQL("UPDATE title SET h = 1 WHERE g = ? AND p = ? AND c = ? AND k IN (${ch.joinToString(",") { "?" }})", a + ch) }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Which rows a list shows. */
    data class Query(
        val group: String,
        val playlists: List<String>,
        val includeHidden: Boolean = false,
        val category: String? = null,
        val nameContains: String? = null,
        val newestFirst: Boolean = false,
        val limit: Int? = null,
        /** Only this exact kind (e.g. "episode" within the movie group). */
        val kind: String? = null,
        /** Each title once (copies with the same name in other languages, qualities or playlists folded in). */
        val grouped: Boolean = false,
        /** A TMDB genre id, or [GENRE_OTHER] (looked up, no genre) or [GENRE_PENDING] (not looked up yet). */
        val genre: Int? = null,
        /** Nov 22, 2026: [SORT_AZ], [SORT_RATING] or [SORT_ADDED] (null: the playlists' and provider's order). */
        val sort: String? = null,
        /**
         * Nov 24, 2026 (owner): English only: titles marked English or not marked at all (also those not worked out
         * yet); titles marked as another language or multi-language are left out. With [grouped], a title with an
         * English copy is kept (that copy is the one shown).
         */
        val englishOnly: Boolean = false,
    ) {
        /** Ranked or sorted by TMDB: a genre (Trending, Top rated included) or the rating order. */
        fun byTmdb() = category == null && (genre != null && genre != GENRE_PENDING || sort == SORT_RATING)
        fun where(): Pair<String, Array<String>> {
            val sb = StringBuilder("g = ?")
            val args = ArrayList<String>(); args.add(group)
            if (!includeHidden) sb.append(" AND h = 0")
            // Each title once: the copy [regroup] marked (within the category when one is chosen).
            // The lists TMDB ranks show each TMDB title once (rept); the others each name once (rep).
            if (grouped) sb.append(if (category != null) " AND repc = 1" else if (byTmdb()) " AND rept = 1" else " AND rep = 1")
            if (category != null) { sb.append(" AND c = ?"); args.add(category) }
            if (kind != null) { sb.append(" AND t = ?"); args.add(kind) }
            if (englishOnly) sb.append(" AND lr < 2")
            when (genre) {
                null -> {}
                GENRE_PENDING -> sb.append(" AND NOT EXISTS (SELECT 1 FROM genre_done d WHERE d.gk = $GENRE_KEY)")
                GENRE_OTHER -> sb.append(" AND EXISTS (SELECT 1 FROM genre_done d WHERE d.gk = $GENRE_KEY) AND NOT EXISTS (SELECT 1 FROM title_genre x WHERE x.gk = $GENRE_KEY)")
                GENRE_TRENDING -> sb.append(" AND EXISTS (SELECT 1 FROM trending t WHERE t.gk = $GENRE_KEY)")
                GENRE_TOP -> sb.append(" AND EXISTS (SELECT 1 FROM genre_done d WHERE d.gk = $GENRE_KEY AND d.v >= $TOP_VOTES AND d.r >= $TOP_RATING)")
                else -> { sb.append(" AND EXISTS (SELECT 1 FROM title_genre x WHERE x.genre = ? AND x.gk = $GENRE_KEY)"); args.add(genre.toString()) }
            }
            sb.append(" AND p IN (${playlists.joinToString(",") { "?" }})"); args.addAll(playlists)
            // Every word typed, in any order ("news fargo" finds "Fargo News").
            nameContains?.takeIf { it.isNotBlank() }?.let { q ->
                for (w in SearchText.words(q).ifEmpty { listOf(q.trim()) }) {
                    sb.append(" AND n LIKE ? ESCAPE '\\'"); args.add("%" + w.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%")
                }
            }
            return sb.toString() to args.toTypedArray()
        }
        // Playlists in the user's order, then the provider's order within each.
        fun order(): String = when {
            genre == GENRE_TRENDING -> "(SELECT pos FROM trending t WHERE t.gk = $GENRE_KEY), o"
            genre == GENRE_TOP -> "(SELECT r FROM genre_done d WHERE d.gk = $GENRE_KEY) DESC, o"
            newestFirst -> "a DESC, o"
            sort == SORT_AZ -> "(CASE WHEN nn = '' THEN 1 ELSE 0 END), nn, n COLLATE NOCASE"
            // TMDB's rating where the genre lookups found one (with votes), else the provider's; unrated last.
            sort == SORT_RATING -> "COALESCE((SELECT d.r FROM genre_done d WHERE d.gk = $GENRE_KEY AND d.v > 0), " +
                "CASE WHEN CAST(title.r AS REAL) > 0 THEN CAST(title.r AS REAL) END, -1) DESC, ${plIndex()}, o"
            sort == SORT_ADDED -> "a DESC, ${plIndex()}, o"
            else -> "${plIndex()}, o"
        }
        private fun plIndex() = "CASE p ${playlists.mapIndexed { i, p -> "WHEN '${p.replace("'", "''")}' THEN $i" }.joinToString(" ")} END"
    }

    /**
     * Nov 24, 2026 (#42): counts and pages read on the screen's thread. The poster lists now read in the
     * background, so this stays 0 in normal use; tests check it.
     */
    val mainThreadReads = java.util.concurrent.atomic.AtomicInteger()
    /** Where the first few of those came from (tests). */
    val mainThreadReadsFrom = java.util.concurrent.ConcurrentLinkedQueue<String>()
    /** #47 (Nov 28, 2026): catalog writes on the screen's thread (tests check it stays 0). */
    val mainThreadWrites = java.util.concurrent.atomic.AtomicInteger()
    private fun noteWrite() { if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) mainThreadWrites.incrementAndGet() }

    private fun noteThread() {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) return
        if (mainThreadReads.incrementAndGet() <= 5 && android.os.Build.FINGERPRINT == "robolectric")
            mainThreadReadsFrom.add(Throwable().stackTrace.filter { it.className.startsWith("com.avidviewer") }.take(8).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
    }

    fun count(q: Query): Int {
        noteThread()
        if (q.playlists.isEmpty()) return 0
        val (w, a) = q.where()
        val n = readableDatabase.rawQuery("SELECT COUNT(*) FROM title WHERE $w", a).use { if (it.moveToFirst()) it.getInt(0) else 0 }
        return q.limit?.let { minOf(it, n) } ?: n
    }

    fun page(q: Query, offset: Int, size: Int): List<VodItem> {
        noteThread()
        if (q.playlists.isEmpty()) return emptyList()
        val (w, a) = q.where()
        val lim = q.limit?.let { minOf(size, it - offset) } ?: size
        if (lim <= 0) return emptyList()
        val sql = "SELECT $COLS FROM title WHERE $w ORDER BY ${q.order()} LIMIT $lim OFFSET $offset"
        return readableDatabase.rawQuery(sql, a, QueryCancel.signal()).use { c ->
            val out = ArrayList<VodItem>(c.count); while (c.moveToNext()) out.add(read(c)); out
        }
    }

    /**
     * Titles a forgiving search for [q]'s name may accept ([SearchText.score]: a typo, or a word left out),
     * best first: read by the letters a typo usually leaves whole, at most [scan] rows.
     */
    fun near(q: Query, limit: Int, scan: Int = 2000): List<VodItem> {
        if (q.playlists.isEmpty()) return emptyList()
        val sq = SearchText.prepare(q.nameContains ?: return emptyList())
        val pats = SearchText.nearPatterns(sq)
        if (pats.isEmpty()) return emptyList()
        val (w, a) = q.copy(nameContains = null, limit = null).where()
        val like = pats.joinToString(" OR ") { "n LIKE ? ESCAPE '\\'" }
        val sql = "SELECT $COLS FROM title WHERE $w AND ($like) ORDER BY ${q.order()} LIMIT $scan"
        val rows = readableDatabase.rawQuery(sql, a + pats, QueryCancel.signal()).use { c ->
            val out = ArrayList<VodItem>(c.count); while (c.moveToNext()) out.add(read(c)); out
        }
        return rows.map { it to SearchText.score(it.name, sq) }.filter { it.second > 0 }
            .sortedByDescending { it.second }.take(limit).map { it.first }
    }

    /** Categories with title counts, per playlist, in the provider's order: (playlist, category, count). */
    fun categories(group: String, playlists: List<String>, includeHidden: Boolean): List<Triple<String, String, Int>> {
        if (playlists.isEmpty()) return emptyList()
        val q = Query(group, playlists, includeHidden)
        val (w, a) = q.where()
        return readableDatabase.rawQuery("SELECT p, c, COUNT(*), MIN(o) FROM title WHERE $w GROUP BY p, c", a).use { c ->
            val rows = ArrayList<Pair<Triple<String, String, Int>, Long>>()
            while (c.moveToNext()) rows.add(Triple(c.getString(0), c.getString(1), c.getInt(2)) to c.getLong(3))
            rows.sortedWith(compareBy({ playlists.indexOf(it.first.first) }, { it.second })).map { it.first }
        }
    }

    // ---------------- TMDB genres (Nov 21, 2026) ----------------
    /** A title to look up: its genre key, kind group, name and year (from the copy that stands for it). */
    data class GenreLookup(val gk: String, val group: String, val name: String, val year: String)

    /** Titles not looked up yet, newest first (one per title, from the copies that stand for them). */
    fun pendingGenres(playlists: List<String>, limit: Int): List<GenreLookup> {
        if (playlists.isEmpty()) return emptyList()
        val inP = playlists.joinToString(",") { "?" }
        return readableDatabase.rawQuery(
            "SELECT $GENRE_KEY, g, n, y FROM title WHERE h = 0 AND rep = 1 AND p IN ($inP) AND NOT EXISTS (SELECT 1 FROM genre_done d WHERE d.gk = $GENRE_KEY AND NOT (d.matched = 1 AND d.tid = 0)) " +
                // Lookups done again for their TMDB id (version 7): Top rated's titles first, so it shows each title once soonest.
                "ORDER BY (SELECT CASE WHEN d.v >= $TOP_VOTES AND d.r >= $TOP_RATING THEN 0 ELSE 1 END FROM genre_done d WHERE d.gk = $GENRE_KEY) IS NOT 0, a DESC LIMIT $limit",
            playlists.toTypedArray(),
        ).use { c -> val out = ArrayList<GenreLookup>(); val seen = HashSet<String>(); while (c.moveToNext()) if (seen.add(c.getString(0))) out.add(GenreLookup(c.getString(0), c.getString(1), c.getString(2), c.getString(3))); out }
    }

    /** What TMDB says about a title: its genres, rating and number of votes. */
    data class GenreFound(val genres: List<Int>, val rating: Double = 0.0, val votes: Int = 0, val tmdbId: Int = 0)

    /** Saves a lookup: [found] null = TMDB had no match. */
    fun saveGenres(gk: String, found: GenreFound?, now: Long = System.currentTimeMillis()) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            regroupMark.incrementAndGet()
            db.execSQL("DELETE FROM grouped WHERE what = 'tmdb'")
            db.execSQL("INSERT OR REPLACE INTO genre_done (gk, at, matched, r, v, tid) VALUES (?, ?, ?, ?, ?, ?)",
                arrayOf<Any>(gk, now, if (found == null) 0 else 1, found?.rating ?: 0.0, found?.votes ?: 0, if (found == null) 0 else found.tmdbId.takeIf { it > 0 } ?: -1))
            db.execSQL("DELETE FROM title_genre WHERE gk = ?", arrayOf(gk))
            found?.genres?.distinct()?.forEach { db.execSQL("INSERT OR IGNORE INTO title_genre (gk, genre) VALUES (?, ?)", arrayOf<Any>(gk, it)) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** This week's trending titles ("movie|" or "series|" plus the normalized name), in TMDB's order. */
    fun saveTrending(keys: List<String>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM trending")
            keys.distinct().forEachIndexed { i, k -> db.execSQL("INSERT OR IGNORE INTO trending (gk, pos) VALUES (?, ?)", arrayOf<Any>(k, i)) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** Titles shown in each genre ([GENRE_OTHER], [GENRE_PENDING], [GENRE_TRENDING], [GENRE_TOP] included), each title once. */
    fun genreCounts(group: String, playlists: List<String>): Map<Int, Int> {
        if (playlists.isEmpty()) return emptyMap()
        val (w, a) = Query(group, playlists, grouped = true).where()
        val out = HashMap<Int, Int>()
        readableDatabase.rawQuery("SELECT x.genre, COUNT(*) FROM title JOIN title_genre x ON x.gk = $GENRE_KEY WHERE $w GROUP BY x.genre", a).use { c ->
            while (c.moveToNext()) out[c.getInt(0)] = c.getInt(1)
        }
        out[GENRE_OTHER] = count(Query(group, playlists, grouped = true, genre = GENRE_OTHER))
        out[GENRE_PENDING] = count(Query(group, playlists, grouped = true, genre = GENRE_PENDING))
        out[GENRE_TRENDING] = count(Query(group, playlists, grouped = true, genre = GENRE_TRENDING))
        out[GENRE_TOP] = count(Query(group, playlists, grouped = true, genre = GENRE_TOP, limit = TOP_LIMIT))
        return out
    }

    /** (looked up, all) titles of both kinds, each title once: for "Sorting into genres… 4,200 of 18,000". */
    fun genreProgress(playlists: List<String>): Pair<Int, Int> {
        var done = 0; var all = 0
        for (g in listOf("movie", "series")) {
            val n = count(Query(g, playlists, grouped = true))
            all += n; done += n - count(Query(g, playlists, grouped = true, genre = GENRE_PENDING))
        }
        return done to all
    }

    fun byKeys(keys: Collection<String>): List<VodItem> {
        val out = ArrayList<VodItem>()
        keys.toList().chunked(400).forEach { chunk ->
            readableDatabase.rawQuery("SELECT $COLS FROM title WHERE k IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray()).use { c ->
                while (c.moveToNext()) out.add(read(c))
            }
        }
        val pos = keys.withIndex().associate { it.value to it.index }
        return out.sortedBy { pos[it.key] ?: Int.MAX_VALUE }
    }

    /** The first title of this kind whose normalized name matches (Discover's "On your provider"). */
    fun findByName(group: String, normalized: String, playlists: List<String>): VodItem? {
        if (playlists.isEmpty() || normalized.isBlank()) return null
        val q = Query(group, playlists, includeHidden = true)
        val (w, a) = q.where()
        return byNameQuery("SELECT $COLS FROM title $BY_NAME WHERE nn = ? AND $w ORDER BY ${q.order()} LIMIT 1", arrayOf(normalized) + a).use { c ->
            if (c.moveToFirst()) read(c) else null
        }
    }

    /** Every title with this name in these playlists (all versions: languages, qualities, categories), list order. */
    fun findAllByName(group: String, normalized: String, playlists: List<String>, includeHidden: Boolean = false, limit: Int = 60): List<VodItem> {
        if (playlists.isEmpty() || normalized.isBlank()) return emptyList()
        val q = Query(group, playlists, includeHidden = includeHidden)
        val (w, a) = q.where()
        return byNameQuery("SELECT $COLS FROM title $BY_NAME WHERE nn = ? AND $w ORDER BY ${q.order()} LIMIT $limit", arrayOf(normalized) + a).use { c ->
            val out = ArrayList<VodItem>(); while (c.moveToNext()) out.add(read(c)); out
        }
    }

    /**
     * Nov 21, 2026: a lookup by name always uses the name index. Without table statistics SQLite chose the
     * (kind, hidden, playlist) index instead whenever several playlists were asked for, so each lookup read every
     * movie or series of every playlist: seconds per title with five playlists, on the screen's thread in Discover
     * (crash reports AVR-3f2f65bc, AVR-eb092ea6) and once per My List and history entry in the account sync.
     */
    private fun byNameQuery(sql: String, args: Array<String>): android.database.Cursor =
        try { readableDatabase.rawQuery(sql, args) } catch (e: android.database.sqlite.SQLiteException) {
            readableDatabase.rawQuery(sql.replace(BY_NAME, ""), args) // the index missing: the old way
        }

    /** The query plan for a lookup by name (tests). */
    internal fun byNamePlan(group: String, playlists: List<String>): String {
        val (w, a) = Query(group, playlists).where()
        return readableDatabase.rawQuery("EXPLAIN QUERY PLAN SELECT $COLS FROM title $BY_NAME WHERE nn = ? AND $w", arrayOf("x") + a).use { c ->
            val out = StringBuilder(); while (c.moveToNext()) out.append(c.getString(c.columnCount - 1)).append('\n'); out.toString()
        }
    }

    /** Playlists that have a category of this kind (to hide it everywhere). */
    fun playlistsWithCategory(group: String, category: String): List<String> =
        readableDatabase.rawQuery("SELECT DISTINCT p FROM title WHERE g = ? AND c = ?", arrayOf(group, category)).use { c ->
            val out = ArrayList<String>(); while (c.moveToNext()) out.add(c.getString(0)); out
        }

    /** What's needed to find a playlist's titles again after its list changes (see [ChannelKeys]). */
    fun refs(pid: String, keys: Collection<String>? = null): List<ChannelKeys.Ref> {
        val sql = "SELECT k, u, n, c FROM title WHERE p = ?"
        val out = ArrayList<ChannelKeys.Ref>()
        fun collect(c: Cursor) { while (c.moveToNext()) out.add(ChannelKeys.Ref(c.getString(0), ChannelKeys.token(c.getString(1)), c.getString(2), c.getString(3), null, isVod = true)) }
        if (keys == null) readableDatabase.rawQuery(sql, arrayOf(pid)).use(::collect)
        else keys.toList().chunked(400).forEach { chunk ->
            readableDatabase.rawQuery("$sql AND k IN (${chunk.joinToString(",") { "?" }})", arrayOf(pid) + chunk).use(::collect)
        }
        return out
    }
}

/**
 * A list of titles that reads pages from the [Catalog] as they're shown: a 15,000-title category costs
 * a few pages of memory, not 15,000 objects. Snapshot semantics: it describes one query; a changed
 * catalog makes a new list.
 */
class PagedTitles(private val catalog: Catalog, val query: Catalog.Query, private val pageSize: Int = 100) : AbstractList<VodItem>(), RandomAccess {
    private val counted = lazy { runCatching { catalog.count(query) }.getOrDefault(0) }
    override val size: Int get() = counted.value

    // Compared by identity. A list's usual equals/hashCode walk every item, which here means reading
    // every page from the database; Compose compares a state's old and new value with equals, so
    // replacing one paged list with another (each catalog update, each screen recomposition) read
    // whole catalogs on the main thread and froze the screen (Discover, Movies).
    override fun equals(other: Any?) = this === other
    override fun hashCode() = System.identityHashCode(this)
    private val pages = object : LinkedHashMap<Int, List<VodItem>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<VodItem>>?) = size > 12
    }
    private val requested = HashSet<Int>()

    /** Bumped when a page read in the background arrives, so the posters that showed a blank tile draw again. */
    private val arrived = androidx.compose.runtime.mutableIntStateOf(0)

    /**
     * Nov 24, 2026 (#42): the count and the first page, read now. Called off the screen's thread before the list is
     * shown, so the screen never waits for the database (on a Fire TV Cube with big catalogs the count took long
     * enough for Fire OS to close the app).
     */
    fun warm(): PagedTitles { if (size > 0) synchronized(this) { load(0) }; return this }
    val warmed: Boolean get() = counted.isInitialized() && (size == 0 || synchronized(this) { pages.containsKey(0) })

    private fun load(p: Int): List<VodItem> =
        pages[p] ?: runCatching { catalog.page(query, p * pageSize, pageSize) }.getOrDefault(emptyList()).also { pages[p] = it }

    /** Reads page [p] in the background (once), then lets the screen draw it. */
    private fun request(p: Int) {
        if (p < 0 || p * pageSize >= size) return
        synchronized(this) { if (pages.containsKey(p) || !requested.add(p)) return }
        LOADER.execute {
            val page = runCatching { catalog.page(query, p * pageSize, pageSize) }.getOrDefault(emptyList())
            synchronized(this) { pages[p] = page; requested.remove(p) }
            MAIN.post { arrived.intValue++ }
        }
    }

    override fun get(index: Int): VodItem {
        arrived.intValue // a poster drawn as a blank tile draws again when its page arrives
        if (index < 0 || index >= size) throw IndexOutOfBoundsException("$index of $size")
        val p = index / pageSize
        val onScreenThread = asyncPages && android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
        val page = synchronized(this) {
            pages[p] ?: if (onScreenThread) null else load(p)
        }
        if (onScreenThread) {
            // Read ahead: the next page once past the middle of this one (Dec 3, 2026, #52: was the last 30 titles,
            // too late when Down is held), and the one before when near its start.
            if (index - p * pageSize >= pageSize / 2) request(p + 1)
            if (index - p * pageSize < 20) request(p - 1)
            if (page == null) { request(p); return VodItem("loading:$index", "", query.group, "", null, "") }
        }
        // The catalog changed under this list (a refresh just finished): show an empty tile until the
        // screen picks up the new list, rather than failing.
        return page?.getOrNull(index - p * pageSize) ?: VodItem("gone:$index", "", query.group, "", null, "")
    }

    companion object {
        /** Pages missing on the screen's thread are read in the background (off in tests, which read straight away). */
        @Volatile var asyncPages = android.os.Build.FINGERPRINT != "robolectric"
        private val LOADER = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "avid-pages").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
        private val MAIN by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    }
}
