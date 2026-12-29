package cn.nynu.campusdemo.feature.cats

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject

/** A scope-local persistent public album. Cache membership is not a device identity or auth claim. */
internal class NativeCatAlbumCache(
    private val albums: AlbumRecords,
    private val thumbAllowed: (String) -> Boolean,
    private val browseAllowed: (String) -> Boolean,
) {
    data class Slot(val generation: Long, val revision: Long, val snapshot: String?) {
        val lease: String get() = "$generation:$revision"

        fun json() = JSONObject().put("lease", lease)
            .put("importArchive", generation == 0L && revision == 0L)
            .apply { if (snapshot != null) put("snapshot", JSONObject(snapshot)) }.toString()
    }

    interface AlbumRecords {
        fun get(scope: String, album: String): Slot
        fun write(scope: String, album: String, current: Slot, snapshot: String?): Slot?
        fun clear(scope: String): Boolean
    }

    fun load(scope: String, album: String): String = albums.get(scope, album).json()

    /** Only a vacant slot can adopt old public bytes. Empty activation is a durable tombstone. */
    fun activate(scope: String, album: String, lease: String, publicArchive: String?): String {
        val current = albums.get(scope, album)
        if (lease != current.generation.toString() + ":0") return ""
        if (current.revision != 0L) return current.json()
        return albums.write(scope, album, current, publicArchive.takeIf { current.generation == 0L })?.json().orEmpty()
    }

    fun save(scope: String, album: String, lease: String, publicSnapshot: String): String {
        val current = albums.get(scope, album)
        if (current.revision == 0L || current.lease != lease) return ""
        return albums.write(scope, album, current, publicSnapshot)?.json().orEmpty()
    }

    fun clear(scope: String): Boolean = albums.clear(scope)

    /**
     * Persist only already-public derivatives and their public album metadata. Never persist
     * device personalization or an archive cursor. The live authorized reader still owns both.
     */
    fun publicSnapshot(album: String, raw: String): String? {
        if (!validPublicAlbumId(album) || raw.isEmpty() || raw.length > MAX_CHARS) return null
        return runCatching {
            val data = JSONObject(raw)
            if (data.opt("cat_id") != album) return null
            val input = data.optJSONArray("photos") ?: return null
            if (input.length() > 1500) return null
            val ids = HashSet<String>()
            val rows = JSONArray()
            for (i in 0 until input.length()) {
                val row = input.optJSONObject(i) ?: continue
                val id = row.opt("id") as? String ?: continue
                if (!validPublicAlbumId(id)) continue
                val thumb = row.opt("url") as? String ?: continue
                val browse = row.opt("browse") as? String ?: ""
                if (!thumbAllowed(thumb)) continue
                if (!ids.add(id)) return null
                val photo = JSONObject().put("id", id).put("url", thumb)
                    .put("browse", browse.takeIf { browseAllowed(it) || thumbAllowed(it) }.orEmpty())
                val caption = row.opt("caption") as? String
                if (caption != null && acceptedText(caption, 900)) photo.put("caption", caption)
                safeCount(row.opt("likes"))?.let { photo.put("likes", it) }
                val marks = JSONArray()
                val labels = row.optJSONArray("identities")
                for (j in 0 until minOf(labels?.length() ?: 0, 32)) {
                    val mark = labels?.optJSONObject(j) ?: continue
                    val catId = mark.opt("cat_id") as? String ?: continue
                    val name = mark.opt("name") as? String ?: continue
                    if (!validPublicAlbumId(catId) || !acceptedText(name, 200)) continue
                    val keep = JSONObject().put("cat_id", catId).put("name", name)
                    val x = mark.opt("x") as? Number
                    val y = mark.opt("y") as? Number
                    if (x != null && y != null && x.toDouble() in 0.0..1.0 && y.toDouble() in 0.0..1.0)
                        keep.put("x", x.toDouble()).put("y", y.toDouble())
                    marks.put(keep)
                }
                photo.put("identities", marks).put("unknownCats", row.opt("unknownCats") == true)
                rows.put(photo)
            }
            if (input.length() != 0 && rows.length() == 0) return null
            val result = JSONObject().put("cat_id", album).put("photos", rows)
                .put("total", maxOf(rows.length().toLong(), safeCount(data.opt("total")) ?: 0L))
            val note = data.opt("note") as? String
            if (note != null && acceptedText(note, 8000)) result.put("note", note)
            val serverRev = data.opt("revision") as? String
            if (serverRev != null && acceptedText(serverRev, 256)) result.put("revision", serverRev)
            result.toString().takeIf { it.length <= MAX_CHARS }
        }.getOrNull()
    }

    companion object {
        const val MAX_CHARS = 750_000
        private fun safeCount(value: Any?): Long? = when (value) {
            is Int, is Long -> (value as Number).toLong().takeIf { it in 0L..Int.MAX_VALUE.toLong() }
            else -> null
        }
        private fun acceptedText(value: String, max: Int) =
            value.length <= max && value.none { it.code < 32 && it !in "\n\r\t" || it.code == 127 }
    }
}

/** Private SQLite is the only Debug album writer. Revisions and the clear mark commit atomically. */
internal class NativeCatAlbumDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "mimi_public_album_v1.db", null, 1),
    NativeCatAlbumCache.AlbumRecords {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE gallery_scope(scope TEXT PRIMARY KEY, generation INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE public_album(scope TEXT NOT NULL, album TEXT NOT NULL, revision INTEGER NOT NULL, " +
            "snapshot TEXT, last_write INTEGER NOT NULL, PRIMARY KEY(scope, album))")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("Unrecognized Mimi album cache layout")
    }

    override fun get(scope: String, album: String): NativeCatAlbumCache.Slot =
        readSlot(readableDatabase, scope, album).also { publishObservedGeneration(scope,it.generation) }

    private val seenGenerations = java.util.concurrent.ConcurrentHashMap<String,Long>()

    private fun publishObservedGeneration(scope: String, value: Long) {
        seenGenerations.merge(scope,value) { a,b -> maxOf(a,b) }
    }

    fun cacheGeneration(scope: String): Long =
        generation(readableDatabase, scope).also { publishObservedGeneration(scope,it) }

    fun observedGeneration(scope: String): Long? = seenGenerations[scope]

    fun observedGenerationMatches(scope: String, expected: Long): Boolean = observedGeneration(scope) == expected

    private fun generation(db: SQLiteDatabase, scope: String): Long =
        db.query("gallery_scope", arrayOf("generation"), "scope=?", arrayOf(scope), null, null, null)
            .use { if (it.moveToFirst()) it.getLong(0) else 0L }

    private fun readSlot(db: SQLiteDatabase, scope: String, album: String): NativeCatAlbumCache.Slot {
        val generation = generation(db, scope)
        return db.query("public_album", arrayOf("revision", "snapshot"), "scope=? AND album=?",
            arrayOf(scope, album), null, null, null).use {
            if (it.moveToFirst()) NativeCatAlbumCache.Slot(generation, it.getLong(0), it.getString(1))
            else NativeCatAlbumCache.Slot(generation, 0L, null)
        }
    }

    override fun write(scope: String, album: String, current: NativeCatAlbumCache.Slot, snapshot: String?):
        NativeCatAlbumCache.Slot? {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val stored = readSlot(db, scope, album)
            if (current.lease != stored.lease || stored.revision == Long.MAX_VALUE) return null
            val revised = current.revision + 1
            db.replaceOrThrow("public_album", null, ContentValues().apply {
                put("scope", scope)
                put("album", album)
                put("revision", revised)
                put("snapshot", snapshot)
                put("last_write", System.currentTimeMillis())
            })
            // Bound retained bodies across scopes, but retain tombstones so eviction never revives the archive.
            db.execSQL("UPDATE public_album SET snapshot=NULL WHERE rowid IN (" +
                "SELECT rowid FROM public_album WHERE snapshot IS NOT NULL AND NOT(scope=? AND album=?) " +
                "ORDER BY last_write DESC, rowid DESC LIMIT -1 OFFSET 95)", arrayOf(scope, album))
            db.setTransactionSuccessful()
            return NativeCatAlbumCache.Slot(stored.generation, revised, snapshot)
        } finally {
            db.endTransaction()
        }
    }

    override fun clear(scope: String): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        val next = try {
            val old = generation(db, scope)
            if (old == Long.MAX_VALUE) return false
            db.replaceOrThrow("gallery_scope", null, ContentValues().apply {
                put("scope", scope)
                put("generation", old + 1)
            })
            db.delete("public_album", "scope=?", arrayOf(scope))
            db.setTransactionSuccessful()
            old + 1
        } finally {
            db.endTransaction()
        }
        publishObservedGeneration(scope,next)
        return true
    }

    companion object {
        @Volatile private var instance: NativeCatAlbumDatabase? = null
        fun inApp(context: Context): NativeCatAlbumDatabase = instance ?: synchronized(this) {
            instance ?: NativeCatAlbumDatabase(context).also { instance = it }
        }
    }
}
