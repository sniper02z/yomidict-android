package com.yomidict.app.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class DictInfo(
    val id: Long,
    val title: String,
    val revision: String,
    val description: String,
    val priority: Int,
    val enabled: Boolean,
    val termCount: Int,
    val kanjiCount: Int,
    val hasMeta: Boolean,
    val stylesCss: String
)

data class TermRow(
    val id: Long,
    val dictId: Long,
    val dictTitle: String,
    val expression: String,
    val reading: String,
    val defTags: String,
    val rules: String,
    val score: Int,
    val glossJson: String,
    val seq: Int,
    val termTags: String
)

data class KanjiRow(
    val dictId: Long,
    val dictTitle: String,
    val character: String,
    val onyomi: String,
    val kunyomi: String,
    val tags: String,
    val meaningsJson: String,
    val statsJson: String
)

data class TermMetaRow(
    val dictId: Long,
    val dictTitle: String,
    val expression: String,
    val mode: String,
    val dataJson: String
)

data class SuggestionItem(
    val expression: String,
    val reading: String,
    val preview: String
)

class DictDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "yomidict.db"
        private const val DB_VERSION = 2

        @Volatile
        private var instance: DictDbHelper? = null

        fun getInstance(context: Context): DictDbHelper =
            instance ?: synchronized(this) {
                instance ?: DictDbHelper(context.applicationContext).also { instance = it }
            }
    }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE dictionaries (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                revision TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                priority INTEGER NOT NULL DEFAULT 0,
                enabled INTEGER NOT NULL DEFAULT 1,
                term_count INTEGER NOT NULL DEFAULT 0,
                kanji_count INTEGER NOT NULL DEFAULT 0,
                has_meta INTEGER NOT NULL DEFAULT 0,
                styles_css TEXT NOT NULL DEFAULT ''
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE terms (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                dict_id INTEGER NOT NULL,
                expression TEXT NOT NULL,
                reading TEXT NOT NULL,
                reading_hira TEXT NOT NULL,
                def_tags TEXT NOT NULL DEFAULT '',
                rules TEXT NOT NULL DEFAULT '',
                score INTEGER NOT NULL DEFAULT 0,
                gloss_json TEXT NOT NULL,
                seq INTEGER NOT NULL DEFAULT 0,
                term_tags TEXT NOT NULL DEFAULT '',
                plain_text TEXT NOT NULL DEFAULT ''
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX idx_terms_expr ON terms(expression)")
        db.execSQL("CREATE INDEX idx_terms_read ON terms(reading_hira)")
        db.execSQL("CREATE INDEX idx_terms_dict ON terms(dict_id)")
        db.execSQL("CREATE INDEX idx_terms_dict_expr ON terms(dict_id, expression)")
        db.execSQL("CREATE INDEX idx_terms_dict_read ON terms(dict_id, reading_hira)")

        db.execSQL("""
            CREATE VIRTUAL TABLE terms_fts USING fts4(
                dict_id INTEGER,
                expression TEXT,
                reading TEXT,
                plain_text TEXT,
                tokenize=unicode61
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE kanji (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                dict_id INTEGER NOT NULL,
                character TEXT NOT NULL,
                onyomi TEXT NOT NULL DEFAULT '',
                kunyomi TEXT NOT NULL DEFAULT '',
                tags TEXT NOT NULL DEFAULT '',
                meanings_json TEXT NOT NULL DEFAULT '[]',
                stats_json TEXT NOT NULL DEFAULT '{}'
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX idx_kanji_char ON kanji(character)")
        db.execSQL("CREATE INDEX idx_kanji_dict ON kanji(dict_id)")

        db.execSQL("""
            CREATE TABLE term_meta (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                dict_id INTEGER NOT NULL,
                expression TEXT NOT NULL,
                mode TEXT NOT NULL,
                data_json TEXT NOT NULL
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX idx_meta_expr ON term_meta(expression)")
        db.execSQL("CREATE INDEX idx_meta_dict ON term_meta(dict_id)")

        db.execSQL("""
            CREATE TABLE tags (
                dict_id INTEGER NOT NULL,
                name TEXT NOT NULL,
                category TEXT NOT NULL DEFAULT '',
                notes TEXT NOT NULL DEFAULT '',
                score INTEGER NOT NULL DEFAULT 0
            )
        """.trimIndent())
        db.execSQL("CREATE INDEX idx_tags_dict ON tags(dict_id)")

        db.execSQL("""
            CREATE TABLE history (
                query TEXT PRIMARY KEY,
                updated_at INTEGER NOT NULL
            )
        """.trimIndent())

        db.execSQL("""
            CREATE TABLE bookmarks (
                query TEXT PRIMARY KEY,
                note TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL
            )
        """.trimIndent())
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_terms_dict_expr ON terms(dict_id, expression)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_terms_dict_read ON terms(dict_id, reading_hira)")
        }
    }

    fun getDictionaries(): List<DictInfo> {
        val list = mutableListOf<DictInfo>()
        readableDatabase.rawQuery(
            "SELECT id, title, revision, description, priority, enabled, term_count, kanji_count, has_meta, styles_css " +
                "FROM dictionaries ORDER BY priority ASC, id ASC",
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    DictInfo(
                        id = c.getLong(0),
                        title = c.getString(1),
                        revision = c.getString(2),
                        description = c.getString(3),
                        priority = c.getInt(4),
                        enabled = c.getInt(5) != 0,
                        termCount = c.getInt(6),
                        kanjiCount = c.getInt(7),
                        hasMeta = c.getInt(8) != 0,
                        stylesCss = c.getString(9)
                    )
                )
            }
        }
        return list
    }

    fun getNextPriority(): Int {
        readableDatabase.rawQuery("SELECT COALESCE(MAX(priority), -1) + 1 FROM dictionaries", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    fun setDictionaryEnabled(dictId: Long, enabled: Boolean) {
        val cv = ContentValues().apply { put("enabled", if (enabled) 1 else 0) }
        writableDatabase.update("dictionaries", cv, "id = ?", arrayOf(dictId.toString()))
    }

    fun reorderDictionaries(orderedIds: List<Long>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            orderedIds.forEachIndexed { idx, id ->
                db.execSQL("UPDATE dictionaries SET priority = ? WHERE id = ?", arrayOf<Any>(idx, id))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun swapDictionaryPriority(idA: Long, prioA: Int, idB: Long, prioB: Int) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE dictionaries SET priority = ? WHERE id = ?", arrayOf<Any>(prioB, idA))
            db.execSQL("UPDATE dictionaries SET priority = ? WHERE id = ?", arrayOf<Any>(prioA, idB))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteDictionary(dictId: Long) {
        val db = writableDatabase
        val arg = arrayOf(dictId.toString())
        db.beginTransaction()
        try {
            db.delete("terms", "dict_id = ?", arg)
            db.delete("terms_fts", "dict_id = ?", arg)
            db.delete("kanji", "dict_id = ?", arg)
            db.delete("term_meta", "dict_id = ?", arg)
            db.delete("tags", "dict_id = ?", arg)
            db.delete("dictionaries", "id = ?", arg)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun addHistory(query: String) {
        val q = query.trim()
        if (q.isEmpty()) return
        val cv = ContentValues().apply {
            put("query", q)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        writableDatabase.execSQL(
            "DELETE FROM history WHERE query NOT IN (SELECT query FROM history ORDER BY updated_at DESC LIMIT 200)"
        )
    }

    fun getHistory(limit: Int = 100): List<String> {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT query FROM history ORDER BY updated_at DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    fun clearHistory() {
        writableDatabase.delete("history", null, null)
    }

    fun isBookmarked(query: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM bookmarks WHERE query = ? LIMIT 1",
            arrayOf(query.trim())
        ).use { c ->
            return c.moveToFirst()
        }
    }

    fun toggleBookmark(query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return false
        return if (isBookmarked(q)) {
            writableDatabase.delete("bookmarks", "query = ?", arrayOf(q))
            false
        } else {
            val cv = ContentValues().apply {
                put("query", q)
                put("note", "")
                put("created_at", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict("bookmarks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            true
        }
    }

    fun getBookmarks(): List<String> {
        val out = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT query FROM bookmarks ORDER BY created_at DESC",
            null
        ).use { c ->
            while (c.moveToNext()) out.add(c.getString(0))
        }
        return out
    }

    fun findTermsExact(
        candidates: Collection<String>,
        enabledDictIds: List<Long>,
        perDictLimit: Int = 15
    ): List<TermRow> {
        if (candidates.isEmpty() || enabledDictIds.isEmpty()) return emptyList()
        val uniq = candidates.distinct().take(60)
        val dictMap = getDictionaries().associateBy { it.id }

        // Query dictionaries strictly in user priority order (enabledDictIds is already sorted by priority ASC)
        // using composite indexes (dict_id, expression) and (dict_id, reading_hira).
        // This guarantees top-priority dictionaries ALWAYS appear first and are never crowded out by JMnedict.
        val out = ArrayList<TermRow>(64)
        val seenIds = HashSet<Long>()

        fun queryDictCol(dictId: Long, dictTitle: String, col: String, value: String, lim: Int) {
            val sql = """
                SELECT id, expression, reading, def_tags, rules, score, gloss_json, seq, term_tags
                FROM terms
                WHERE dict_id = ? AND $col = ?
                LIMIT $lim
            """.trimIndent()
            readableDatabase.rawQuery(sql, arrayOf(dictId.toString(), value)).use { c ->
                while (c.moveToNext()) {
                    val rowId = c.getLong(0)
                    if (!seenIds.add(rowId)) continue
                    out.add(
                        TermRow(
                            id = rowId,
                            dictId = dictId,
                            dictTitle = dictTitle,
                            expression = c.getString(1),
                            reading = c.getString(2),
                            defTags = c.getString(3),
                            rules = c.getString(4),
                            score = c.getInt(5),
                            glossJson = c.getString(6),
                            seq = c.getInt(7),
                            termTags = c.getString(8)
                        )
                    )
                }
            }
        }

        for (dictId in enabledDictIds) {
            val dictTitle = dictMap[dictId]?.title ?: ""
            var addedForDict = 0
            for (cand in uniq) {
                val before = out.size
                queryDictCol(dictId, dictTitle, "expression", cand, perDictLimit)
                queryDictCol(dictId, dictTitle, "reading_hira", cand, perDictLimit)
                addedForDict += (out.size - before)
                if (addedForDict >= 40) break
            }
        }

        out.sortWith(
            compareBy<TermRow> { dictMap[it.dictId]?.priority ?: 999 }
                .thenByDescending { it.score }
                .thenBy { it.id }
        )
        return out
    }

    fun findPrefixSuggestions(prefix: String, prefixHira: String, enabledDictIds: List<Long>, limit: Int = 25): List<SuggestionItem> {
        if (prefix.isEmpty() || enabledDictIds.isEmpty()) return emptyList()
        val dictPrio = getDictionaries().associate { it.id to it.priority }
        val hiExpr = prefix.dropLast(1) + (prefix.last() + 1)
        val hiRead = prefixHira.dropLast(1) + (prefixHira.last() + 1)

        val collected = ArrayList<Pair<Int, SuggestionItem>>(64)
        val seen = HashSet<String>()

        fun scanDictIndex(dictId: Long, col: String, lo: String, hi: String, maxRows: Int) {
            val prio = dictPrio[dictId] ?: 999
            val sql = """
                SELECT expression, reading, plain_text
                FROM terms
                WHERE dict_id = ? AND $col >= ? AND $col < ?
                ORDER BY $col ASC
                LIMIT ?
            """.trimIndent()
            readableDatabase.rawQuery(sql, arrayOf(dictId.toString(), lo, hi, maxRows.toString())).use { c ->
                while (c.moveToNext()) {
                    val expr = c.getString(0)
                    val read = c.getString(1)
                    val key = "$expr|$read"
                    if (seen.add(key)) {
                        collected.add(prio to SuggestionItem(expr, read, c.getString(2).take(80)))
                    }
                }
            }
        }

        for (dictId in enabledDictIds) {
            scanDictIndex(dictId, "expression", prefix, hiExpr, 20)
            scanDictIndex(dictId, "reading_hira", prefixHira, hiRead, 20)
            if (collected.size >= limit * 3) break
        }

        return collected
            .sortedWith(
                compareBy<Pair<Int, SuggestionItem>> { it.second.expression != prefix && it.second.reading != prefixHira }
                    .thenBy { it.first }
                    .thenBy { it.second.expression.length }
            )
            .map { it.second }
            .take(limit)
    }

    fun findReverseFts(query: String, enabledDictIds: List<Long>, limit: Int = 40): List<SuggestionItem> {
        if (query.isBlank() || enabledDictIds.isEmpty()) return emptyList()
        val cleaned = query.trim().replace(Regex("[\"'*():]"), " ").trim()
        if (cleaned.isEmpty()) return emptyList()
        val ftsQuery = cleaned.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ") { "$it*" }
        val enabledSet = enabledDictIds.toHashSet()
        val dictPrio = getDictionaries().associate { it.id to it.priority }

        // Avoid ORDER BY on FTS4 virtual table so SQLite doesn't materialize 30,000+ matches!
        val sql = """
            SELECT dict_id, expression, reading, plain_text
            FROM terms_fts
            WHERE plain_text MATCH ?
            LIMIT 250
        """.trimIndent()

        val seen = HashSet<String>()
        val collected = ArrayList<Pair<Int, SuggestionItem>>(64)
        try {
            readableDatabase.rawQuery(sql, arrayOf(ftsQuery)).use { c ->
                while (c.moveToNext()) {
                    val dId = c.getLong(0)
                    if (dId !in enabledSet) continue
                    val expr = c.getString(1)
                    val read = c.getString(2)
                    val key = "$expr|$read"
                    if (seen.add(key)) {
                        collected.add((dictPrio[dId] ?: 999) to SuggestionItem(expr, read, c.getString(3).take(100)))
                    }
                }
            }
        } catch (_: Exception) {
            // Ignore malformed FTS syntax
        }
        return collected
            .sortedWith(compareBy<Pair<Int, SuggestionItem>> { it.first }.thenBy { it.second.preview.length })
            .map { it.second }
            .take(limit)
    }

    fun findKanji(chars: List<String>, enabledDictIds: List<Long>): List<KanjiRow> {
        if (chars.isEmpty() || enabledDictIds.isEmpty()) return emptyList()
        val uniq = chars.distinct()
        val dictMap = getDictionaries().associateBy { it.id }
        val inChars = uniq.joinToString(",") { "?" }
        val inDict = enabledDictIds.joinToString(",") { "?" }
        val sql = """
            SELECT k.dict_id, k.character, k.onyomi, k.kunyomi, k.tags, k.meanings_json, k.stats_json
            FROM kanji k
            JOIN dictionaries d ON d.id = k.dict_id
            WHERE k.dict_id IN ($inDict) AND k.character IN ($inChars)
            ORDER BY d.priority ASC
        """.trimIndent()
        val args = ArrayList<String>()
        enabledDictIds.forEach { args.add(it.toString()) }
        uniq.forEach { args.add(it) }
        val out = mutableListOf<KanjiRow>()
        readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val dId = c.getLong(0)
                out.add(
                    KanjiRow(
                        dictId = dId,
                        dictTitle = dictMap[dId]?.title ?: "",
                        character = c.getString(1),
                        onyomi = c.getString(2),
                        kunyomi = c.getString(3),
                        tags = c.getString(4),
                        meaningsJson = c.getString(5),
                        statsJson = c.getString(6)
                    )
                )
            }
        }
        // Keep original order of kanji in query
        val order = uniq.withIndex().associate { it.value to it.index }
        return out.sortedBy { order[it.character] ?: Int.MAX_VALUE }
    }

    fun findTermMeta(expressions: Collection<String>, enabledDictIds: List<Long>): Map<String, List<TermMetaRow>> {
        if (expressions.isEmpty() || enabledDictIds.isEmpty()) return emptyMap()
        val uniq = expressions.distinct()
        val dictMap = getDictionaries().associateBy { it.id }
        val inExpr = uniq.joinToString(",") { "?" }
        val inDict = enabledDictIds.joinToString(",") { "?" }
        val sql = """
            SELECT m.dict_id, m.expression, m.mode, m.data_json
            FROM term_meta m
            JOIN dictionaries d ON d.id = m.dict_id
            WHERE m.dict_id IN ($inDict) AND m.expression IN ($inExpr)
            ORDER BY d.priority ASC
        """.trimIndent()
        val args = ArrayList<String>()
        enabledDictIds.forEach { args.add(it.toString()) }
        uniq.forEach { args.add(it) }
        val map = LinkedHashMap<String, MutableList<TermMetaRow>>()
        readableDatabase.rawQuery(sql, args.toTypedArray()).use { c ->
            while (c.moveToNext()) {
                val dId = c.getLong(0)
                val expr = c.getString(1)
                map.getOrPut(expr) { mutableListOf() }.add(
                    TermMetaRow(
                        dictId = dId,
                        dictTitle = dictMap[dId]?.title ?: "",
                        expression = expr,
                        mode = c.getString(2),
                        dataJson = c.getString(3)
                    )
                )
            }
        }
        return map
    }
}
