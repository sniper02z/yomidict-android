package com.yomidict.app.importer

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.yomidict.app.db.DictDbHelper
import com.yomidict.app.search.JapaneseUtils
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.zip.ZipInputStream

data class ImportProgress(
    val fileName: String,
    val dictTitle: String,
    val termsImported: Int,
    val kanjiImported: Int,
    val downloadFraction: Float? = null,
    val statusText: String? = null
)

class YomitanImporter(private val context: Context, private val dbHelper: DictDbHelper) {

    fun importZip(uri: Uri, onProgress: (ImportProgress) -> Unit): String {
        // Check magic bytes: PK\x03\x04 => ZIP archive; otherwise try plain warodai.txt
        val isZip = context.contentResolver.openInputStream(uri)?.use { raw ->
            val magic = ByteArray(4)
            val n = raw.read(magic)
            n >= 2 && magic[0] == 0x50.toByte() && magic[1] == 0x4B.toByte()
        } ?: throw IllegalStateException("Cannot open file")

        if (!isZip) {
            return context.contentResolver.openInputStream(uri)?.use { raw ->
                WarodaiImporter(dbHelper).importStream(raw, onProgress)
            } ?: throw IllegalStateException("Cannot open file")
        }

        // Pass 1: read index.json, styles.css, or detect warodai.txt inside zip
        var title = "Imported Dictionary"
        var revision = ""
        var description = ""
        var stylesCss = ""
        var foundIndex = false
        var warodaiEntryName: String? = null

        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw.buffered(65536)).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val base = entry.name.substringAfterLast('/')
                    val lower = base.lowercase()
                    when {
                        base == "index.json" -> {
                            val json = zis.readBytes().toString(StandardCharsets.UTF_8)
                            val obj = JsonParser.parseString(json).asJsonObject
                            title = obj.get("title")?.asString ?: title
                            revision = obj.get("revision")?.asString ?: ""
                            description = obj.get("description")?.asString ?: ""
                            foundIndex = true
                        }
                        base == "styles.css" -> {
                            stylesCss = zis.readBytes().toString(StandardCharsets.UTF_8)
                        }
                        lower.endsWith(".txt") && (lower.contains("warodai") || warodaiEntryName == null) -> {
                            warodaiEntryName = entry.name
                        }
                    }
                    entry = zis.nextEntry
                }
            }
        } ?: throw IllegalStateException("Cannot open file")

        if (!foundIndex && warodaiEntryName != null) {
            return context.contentResolver.openInputStream(uri)?.use { raw ->
                ZipInputStream(raw.buffered(65536)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (entry.name == warodaiEntryName) {
                            return@use WarodaiImporter(dbHelper).importStream(zis, onProgress)
                        }
                        entry = zis.nextEntry
                    }
                    throw IllegalStateException("Не удалось прочитать $warodaiEntryName")
                }
            } ?: throw IllegalStateException("Cannot open file")
        }

        if (!foundIndex) {
            throw IllegalArgumentException("Файл не является словарём Yomitan (нет index.json) или warodai.txt")
        }

        val db = dbHelper.writableDatabase
        val priority = dbHelper.getNextPriority()
        val dictCv = ContentValues().apply {
            put("title", title)
            put("revision", revision)
            put("description", description)
            put("priority", priority)
            put("enabled", 1)
            put("styles_css", stylesCss)
        }
        val dictId = db.insertOrThrow("dictionaries", null, dictCv)

        var termCount = 0
        var kanjiCount = 0
        var hasMeta = false

        try {
            // Pass 2: stream all banks into SQLite in batches
            context.contentResolver.openInputStream(uri)?.use { raw ->
                ZipInputStream(raw.buffered(65536)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val name = entry.name.substringAfterLast('/')
                        when {
                            name.startsWith("term_bank_") && name.endsWith(".json") -> {
                                termCount += importTermBank(db, dictId, zis) { added ->
                                    onProgress(ImportProgress(name, title, termCount + added, kanjiCount))
                                }
                            }
                            name.startsWith("kanji_bank_") && name.endsWith(".json") -> {
                                kanjiCount += importKanjiBank(db, dictId, zis)
                                onProgress(ImportProgress(name, title, termCount, kanjiCount))
                            }
                            name.startsWith("term_meta_bank_") && name.endsWith(".json") -> {
                                hasMeta = true
                                importTermMetaBank(db, dictId, zis)
                                onProgress(ImportProgress(name, title, termCount, kanjiCount))
                            }
                            name.startsWith("tag_bank_") && name.endsWith(".json") -> {
                                importTagBank(db, dictId, zis)
                            }
                        }
                        entry = zis.nextEntry
                    }
                }
            }

            val upd = ContentValues().apply {
                put("term_count", termCount)
                put("kanji_count", kanjiCount)
                put("has_meta", if (hasMeta) 1 else 0)
            }
            db.update("dictionaries", upd, "id = ?", arrayOf(dictId.toString()))
        } catch (e: Exception) {
            dbHelper.deleteDictionary(dictId)
            throw e
        }

        return title
    }

    private fun importTermBank(
        db: SQLiteDatabase,
        dictId: Long,
        zis: ZipInputStream,
        onBatch: (Int) -> Unit
    ): Int {
        val reader = JsonReader(InputStreamReader(zis, StandardCharsets.UTF_8))
        val insertTerm = db.compileStatement(
            "INSERT INTO terms (dict_id, expression, reading, reading_hira, def_tags, rules, score, gloss_json, seq, term_tags, plain_text) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
        )
        val insertFts = db.compileStatement(
            "INSERT INTO terms_fts (dict_id, expression, reading, plain_text) VALUES (?, ?, ?, ?)"
        )
        var count = 0
        reader.beginArray()
        db.beginTransactionNonExclusive()
        try {
            while (reader.hasNext()) {
                reader.beginArray()
                val expression = nextStringSafe(reader)
                val reading = nextStringSafe(reader)
                val defTags = nextStringSafe(reader)
                val rules = nextStringSafe(reader)
                val score = nextIntSafe(reader)
                val glossElem = JsonParser.parseReader(reader)
                val glossJson = glossElem.toString()
                val seq = if (reader.hasNext()) nextIntSafe(reader) else 0
                val termTags = if (reader.hasNext()) nextStringSafe(reader) else ""
                while (reader.hasNext()) reader.skipValue()
                reader.endArray()

                val effectiveReading = reading.ifEmpty { expression }
                val cleanReading = effectiveReading.trim('～', '〜', '~', '…', '・', ' ')
                val readingHira = JapaneseUtils.katakanaToHiragana(cleanReading.ifEmpty { effectiveReading })
                val plain = extractPlainText(glossElem, 220)

                insertTerm.clearBindings()
                insertTerm.bindLong(1, dictId)
                insertTerm.bindString(2, expression)
                insertTerm.bindString(3, reading)
                insertTerm.bindString(4, readingHira)
                insertTerm.bindString(5, defTags)
                insertTerm.bindString(6, rules)
                insertTerm.bindLong(7, score.toLong())
                insertTerm.bindString(8, glossJson)
                insertTerm.bindLong(9, seq.toLong())
                insertTerm.bindString(10, termTags)
                insertTerm.bindString(11, plain)
                insertTerm.executeInsert()

                if (plain.isNotEmpty()) {
                    insertFts.clearBindings()
                    insertFts.bindLong(1, dictId)
                    insertFts.bindString(2, expression)
                    insertFts.bindString(3, reading)
                    insertFts.bindString(4, plain)
                    insertFts.executeInsert()
                }

                count++
                if (count % 4000 == 0) {
                    db.setTransactionSuccessful()
                    db.endTransaction()
                    onBatch(count)
                    db.beginTransactionNonExclusive()
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            insertTerm.close()
            insertFts.close()
        }
        reader.endArray()
        onBatch(count)
        return count
    }

    private fun importKanjiBank(db: SQLiteDatabase, dictId: Long, zis: ZipInputStream): Int {
        val reader = JsonReader(InputStreamReader(zis, StandardCharsets.UTF_8))
        val stmt = db.compileStatement(
            "INSERT INTO kanji (dict_id, character, onyomi, kunyomi, tags, meanings_json, stats_json) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?)"
        )
        var count = 0
        reader.beginArray()
        db.beginTransactionNonExclusive()
        try {
            while (reader.hasNext()) {
                reader.beginArray()
                val ch = nextStringSafe(reader)
                val on = nextStringSafe(reader)
                val kun = nextStringSafe(reader)
                val tags = nextStringSafe(reader)
                val meanings = JsonParser.parseReader(reader).toString()
                val stats = if (reader.hasNext()) JsonParser.parseReader(reader).toString() else "{}"
                while (reader.hasNext()) reader.skipValue()
                reader.endArray()

                stmt.clearBindings()
                stmt.bindLong(1, dictId)
                stmt.bindString(2, ch)
                stmt.bindString(3, on)
                stmt.bindString(4, kun)
                stmt.bindString(5, tags)
                stmt.bindString(6, meanings)
                stmt.bindString(7, stats)
                stmt.executeInsert()
                count++
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            stmt.close()
        }
        reader.endArray()
        return count
    }

    private fun importTermMetaBank(db: SQLiteDatabase, dictId: Long, zis: ZipInputStream) {
        val reader = JsonReader(InputStreamReader(zis, StandardCharsets.UTF_8))
        val stmt = db.compileStatement(
            "INSERT INTO term_meta (dict_id, expression, mode, data_json) VALUES (?, ?, ?, ?)"
        )
        var count = 0
        reader.beginArray()
        db.beginTransactionNonExclusive()
        try {
            while (reader.hasNext()) {
                reader.beginArray()
                val expr = nextStringSafe(reader)
                val mode = nextStringSafe(reader)
                val data = JsonParser.parseReader(reader).toString()
                while (reader.hasNext()) reader.skipValue()
                reader.endArray()

                stmt.clearBindings()
                stmt.bindLong(1, dictId)
                stmt.bindString(2, expr)
                stmt.bindString(3, mode)
                stmt.bindString(4, data)
                stmt.executeInsert()
                count++
                if (count % 5000 == 0) {
                    db.setTransactionSuccessful()
                    db.endTransaction()
                    db.beginTransactionNonExclusive()
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            stmt.close()
        }
        reader.endArray()
    }

    private fun importTagBank(db: SQLiteDatabase, dictId: Long, zis: ZipInputStream) {
        val reader = JsonReader(InputStreamReader(zis, StandardCharsets.UTF_8))
        val stmt = db.compileStatement(
            "INSERT INTO tags (dict_id, name, category, notes, score) VALUES (?, ?, ?, ?, ?)"
        )
        reader.beginArray()
        db.beginTransactionNonExclusive()
        try {
            while (reader.hasNext()) {
                reader.beginArray()
                val name = nextStringSafe(reader)
                val cat = nextStringSafe(reader)
                val order = nextIntSafe(reader)
                val notes = nextStringSafe(reader)
                val score = if (reader.hasNext()) nextIntSafe(reader) else order
                while (reader.hasNext()) reader.skipValue()
                reader.endArray()

                stmt.clearBindings()
                stmt.bindLong(1, dictId)
                stmt.bindString(2, name)
                stmt.bindString(3, cat)
                stmt.bindString(4, notes)
                stmt.bindLong(5, score.toLong())
                stmt.executeInsert()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            stmt.close()
        }
        reader.endArray()
    }

    private fun nextStringSafe(r: JsonReader): String =
        if (r.peek() == JsonToken.NULL) {
            r.nextNull(); ""
        } else {
            r.nextString()
        }

    private fun nextIntSafe(r: JsonReader): Int =
        if (r.peek() == JsonToken.NULL) {
            r.nextNull(); 0
        } else {
            r.nextDouble().toInt()
        }

    private fun extractPlainText(el: JsonElement, maxLen: Int): String {
        val sb = StringBuilder()
        fun walk(node: JsonElement) {
            if (sb.length >= maxLen) return
            when {
                node.isJsonPrimitive && node.asJsonPrimitive.isString -> {
                    val s = node.asString.trim()
                    if (s.isNotEmpty()) {
                        if (sb.isNotEmpty()) sb.append(' ')
                        sb.append(s)
                    }
                }
                node.isJsonArray -> {
                    for (child in node.asJsonArray) {
                        walk(child)
                        if (sb.length >= maxLen) return
                    }
                }
                node.isJsonObject -> {
                    val obj = node.asJsonObject
                    // Skip example sentences and header pills from short preview / FTS
                    val data = obj.getAsJsonObject("data")
                    val dc = data?.get("content")?.asString
                    if (dc == "header" || dc == "example-sentence" || dc == "extra-examples" || dc == "xref") return
                    val tag = obj.get("tag")?.asString
                    if (tag == "rt" || tag == "details") return
                    val content = obj.get("content")
                    if (content != null) walk(content)
                    val text = obj.get("text")
                    if (text != null) walk(text)
                }
            }
        }
        walk(el)
        return sb.toString().replace(Regex("\\s+"), " ").trim().take(maxLen)
    }
}
