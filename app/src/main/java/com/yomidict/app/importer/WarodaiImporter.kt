package com.yomidict.app.importer

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.yomidict.app.db.DictDbHelper
import com.yomidict.app.search.JapaneseUtils
import java.io.InputStream
import java.net.URLEncoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Native on-device importer for unmodified WARODAI (warodai.txt, UTF-16 or UTF-8).
 * Produces Jitendex-style structured-content articles directly in SQLite:
 *  - colored register/field/grammar pills with tap tooltips,
 *  - framed example boxes and orange-framed ◇ idiom boxes,
 *  - headword & ～ highlighted in orange, /ヨミ/ rendered as <ruby><rt>,
 *  - extra examples (>1 per sense) collapsed in <details>,
 *  - clickable cross-references with inline previews,
 *  - separate searchable entries for set phrases / idioms.
 */
class WarodaiImporter(private val dbHelper: DictDbHelper) {

    private data class ParsedItem(
        val num: Int?,
        val sub: String?,
        val colon: Boolean,
        val labels: List<String>,
        val idiom: Boolean,
        val isPhrase: Boolean,
        val text: String,
        val jp: String,
        val ru: String
    )

    private data class Sense(val num: Int, val items: MutableList<ParsedItem>)

    private class Entry(
        val id: String,
        val seq: Int,
        val kana: List<String>,
        val kanji: List<List<String>>,
        val num: String,
        val rom: String,
        val extra: String,
        val lines: List<String>,
        val forms: MutableList<Pair<String, String>>,
        val hw: String,
        val hwReading: String,
        var hlForms: List<String> = emptyList(),
        var pre: List<ParsedItem> = emptyList(),
        var senses: List<Sense> = emptyList()
    ) {
        fun label(): String {
            val sb = StringBuilder(kana.joinToString("・"))
            if (kanji.isNotEmpty()) {
                sb.append('【').append(kanji.flatten().joinToString("･")).append('】')
            }
            if (num.isNotEmpty()) sb.append(num)
            return sb.toString()
        }
    }

    private sealed class JpTok {
        data class Text(val s: String) : JpTok()
        object Tilde : JpTok()
        data class Ruby(val base: String, val rt: String) : JpTok()
        data class Note(val s: String) : JpTok()
        data class Opt(val inner: List<JpTok>) : JpTok()
        data class Alt(val inner: List<JpTok>) : JpTok()
    }

    companion object {
        private val HDR_RE = Regex(
            """^([^【(〔]+?)\s*(?:【([^】]*)】)?\s*([IVX]+)?\s*\(([^)]*)\)([^〔]*)〔([\d-]+)〕\s*$"""
        )
        private val ROMAN_TAIL = Regex("[IVX]+$")
        private val SENSE_RE = Regex("""^(\d+)\)\s*(:?)\s*""")
        private val SUB_RE = Regex("""^([а-и])\)\s*(:?)\s*""")
        private val LABEL_RE = Regex("""^<i>([^<]*)</i>\s*""")
        private val ABBR_END = Regex("""(?:\b[а-яё]{1,4}\.|т\. ?[пд]\.|-л\.|\.\.)$""")
        private val CYR_RE = Regex("[А-Яа-яЁё]")
        private val CYR_OR_TAG = Regex("[А-Яа-яЁё]|<")
        private val MARKUP_RE = Regex("""<i>(.*?)</i>|<a href="#([\d-]+)">(.*?)</a>""")
        private val JP_SPLIT_RE = Regex("""([\u3040-\u30ff\u3400-\u9fff\uf900-\ufaff々～…]+(?:/[^/]+/)?)+|[^\u3040-\u30ff\u3400-\u9fff\uf900-\ufaff々～]+""")
        private val RU_VERB_RE = Regex("(ть|ться|ти|тись|чь|чься)$")
        private val RU_ADJ_RE = Regex("(ый|ий|ой|ая|яя|ое|ее|ые|ие)$")
        private val I_ROW = "いきぎしじちぢにひびぴみりえけげせぜてでねへべぺめれ".toSet()
        private val PARTICLES = "をがにはへでともの".toSet()

        private val PILL_COLORS = mapOf(
            "reg" to "#565656",
            "field" to "#7a4fa3",
            "lang" to "#2e7d6b",
            "gram" to "#b5651d",
            "geo" to "#3b6ea8"
        )

        private val NON_PILL = setOf(
            "см.", "ср.", "тж.", "букв.", "напр.", "т.", "п.", "д.", "и", "др.", "л.", "тк.", "г.", "гг.", "вм.", "о", "от", "в", "к"
        )

        private val ABBR: Map<String, Pair<String, String>> = mapOf(
            "кн." to ("reg" to "книжный стиль"), "разг." to ("reg" to "разговорное"), "прост." to ("reg" to "просторечие"),
            "уст." to ("reg" to "устаревшее"), "поэт." to ("reg" to "поэтическое"), "вежл." to ("reg" to "вежливое"),
            "эпист." to ("reg" to "эпистолярный стиль"), "обр." to ("reg" to "образное выражение"),
            "перен." to ("reg" to "переносное значение"), "прям." to ("reg" to "прямое значение"),
            "погов." to ("reg" to "поговорка"), "посл." to ("reg" to "пословица"), "диал." to ("reg" to "диалектное"),
            "жарг." to ("reg" to "жаргон"), "сл." to ("reg" to "сленг"), "дет." to ("reg" to "детская речь"),
            "презр." to ("reg" to "презрительно"), "вульг." to ("reg" to "вульгарно"), "ирон." to ("reg" to "иронически"),
            "бран." to ("reg" to "бранное"), "пренебр." to ("reg" to "пренебрежительно"), "груб." to ("reg" to "грубое"),
            "шутл." to ("reg" to "шутливо"), "ономат." to ("reg" to "ономатопея"), "редко" to ("reg" to "редко"),
            "ант." to ("reg" to "антоним"), "противоп." to ("reg" to "противоположное"),
            "связ." to ("gram" to "в связанном употреблении"), "сущ." to ("gram" to "существительное"),
            "гл." to ("gram" to "глагол"), "прил." to ("gram" to "прилагательное"), "нареч." to ("gram" to "наречие"),
            "межд." to ("gram" to "междометие"), "числ." to ("gram" to "числительное"), "мест." to ("gram" to "местоимение"),
            "преф." to ("gram" to "префикс"), "суф." to ("gram" to "суффикс"), "сокр." to ("gram" to "сокращение"),
            "перех." to ("gram" to "переходный"), "неперех." to ("gram" to "непереходный"), "грам." to ("gram" to "грамматика"),
            "англ." to ("lang" to "английский"), "фр." to ("lang" to "французский"), "нем." to ("lang" to "немецкий"),
            "голл." to ("lang" to "голландский"), "португ." to ("lang" to "португальский"), "кит." to ("lang" to "китайский"),
            "санскр." to ("lang" to "санскрит"), "лат." to ("lang" to "латинский"), "ит." to ("lang" to "итальянский"),
            "исп." to ("lang" to "испанский"), "русск." to ("lang" to "русский"), "амер." to ("lang" to "американизм"),
            "бот." to ("field" to "ботаника"), "мед." to ("field" to "медицина"), "воен." to ("field" to "военное дело"),
            "спорт." to ("field" to "спорт"), "юр." to ("field" to "юриспруденция"), "тех." to ("field" to "техника"),
            "мор." to ("field" to "морское дело"), "эл." to ("field" to "электротехника"), "мин." to ("field" to "минералогия"),
            "физ." to ("field" to "физика"), "бирж." to ("field" to "биржевое"), "геол." to ("field" to "геология"),
            "муз." to ("field" to "музыка"), "мат." to ("field" to "математика"), "ком." to ("field" to "коммерция"),
            "хим." to ("field" to "химия"), "театр." to ("field" to "театр"), "эк." to ("field" to "экономика"),
            "астр." to ("field" to "астрономия"), "анат." to ("field" to "анатомия"), "филос." to ("field" to "философия"),
            "ав." to ("field" to "авиация"), "орнит." to ("field" to "орнитология"), "биол." to ("field" to "биология"),
            "лит." to ("field" to "литература"), "зоол." to ("field" to "зоология"), "ихт." to ("field" to "ихтиология"),
            "стр." to ("field" to "строительство"), "полигр." to ("field" to "полиграфия"), "фин." to ("field" to "финансы"),
            "полит." to ("field" to "политика"), "энт." to ("field" to "энтомология"), "лог." to ("field" to "логика"),
            "горн." to ("field" to "горное дело"), "геом." to ("field" to "геометрия"), "фарм." to ("field" to "фармакология"),
            "архит." to ("field" to "архитектура"), "метеор." to ("field" to "метеорология"), "иск." to ("field" to "искусство"),
            "шахм." to ("field" to "шахматы"), "психол." to ("field" to "психология"), "лингв." to ("field" to "лингвистика"),
            "рел." to ("field" to "религия"), "ист." to ("field" to "история"), "буд." to ("field" to "буддизм"),
            "фото" to ("field" to "фотография"), "геогр." to ("geo" to "география")
        )
    }

    fun importStream(stream: InputStream, onProgress: (ImportProgress) -> Unit): String {
        val raw = stream.readBytes()
        val text = decodeWarodai(raw)
        onProgress(ImportProgress("warodai.txt", "WARODAI", 0, 0))

        val entries = parseEntries(text)
        if (entries.isEmpty()) {
            throw IllegalArgumentException("Файл не похож на warodai.txt (не найдено статей)")
        }
        val byId = HashMap<String, Entry>(entries.size * 2)
        for (e in entries) {
            byId[e.id] = e
            parseBody(e)
            extractExtraForms(e)
            val hl = LinkedHashSet<String>()
            for ((t, r) in e.forms) {
                if (t.isNotEmpty()) hl.add(t)
                if (r.isNotEmpty()) hl.add(r)
                var k = t.length
                while (k > 0 && isKana(t[k - 1])) k--
                if (k in 1 until t.length && t.substring(0, k).any { isKanji(it) }) {
                    hl.add(t.substring(0, k))
                }
            }
            e.hlForms = hl.sortedByDescending { it.length }
        }

        val db = dbHelper.writableDatabase
        val priority = dbHelper.getNextPriority()
        val title = "WARODAI"
        val dictCv = ContentValues().apply {
            put("title", title)
            put("revision", "warodai-native")
            put("description", "Большой японско-русский словарь WARODAI (импортирован напрямую из warodai.txt)")
            put("priority", priority)
            put("enabled", 1)
            put("styles_css", "")
        }
        val dictId = db.insertOrThrow("dictionaries", null, dictCv)

        var termCount = 0
        try {
            val insertTerm = db.compileStatement(
                "INSERT INTO terms (dict_id, expression, reading, reading_hira, def_tags, rules, score, gloss_json, seq, term_tags, plain_text) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
            )
            val insertFts = db.compileStatement(
                "INSERT INTO terms_fts (dict_id, expression, reading, plain_text) VALUES (?, ?, ?, ?)"
            )
            var sinceFlush = 0
            db.beginTransactionNonExclusive()
            try {
                for (e in entries) {
                    val glossArr = JsonArray().apply { add(renderEntry(e, byId)) }
                    val glossJson = glossArr.toString()
                    val firstRu = firstGlossText(e)
                    val rules = guessRules(e.forms.first().first, e.forms.first().second, firstRu)
                    val plain = stripHtml(firstRu).take(220)

                    for ((term, rd) in e.forms) {
                        val effRd = if (rd != term) rd else ""
                        val rdHira = JapaneseUtils.katakanaToHiragana(effRd.ifEmpty { term })
                        bindAndInsert(insertTerm, insertFts, dictId, term, effRd, rdHira, rules, glossJson, e.seq, plain)
                        termCount++
                        sinceFlush++
                    }

                    // Phrase / idiom entries
                    val phrRows = buildPhraseRows(e, byId)
                    for (pr in phrRows) {
                        val rdHira = JapaneseUtils.katakanaToHiragana(pr.term)
                        bindAndInsert(insertTerm, insertFts, dictId, pr.term, "", rdHira, pr.rules, pr.glossJson, -1, pr.plain)
                        termCount++
                        sinceFlush++
                    }

                    if (sinceFlush >= 4000) {
                        db.setTransactionSuccessful()
                        db.endTransaction()
                        onProgress(ImportProgress("warodai.txt", title, termCount, 0))
                        db.beginTransactionNonExclusive()
                        sinceFlush = 0
                    }
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
                insertTerm.close()
                insertFts.close()
            }

            val upd = ContentValues().apply { put("term_count", termCount) }
            db.update("dictionaries", upd, "id = ?", arrayOf(dictId.toString()))
            onProgress(ImportProgress("warodai.txt", title, termCount, 0))
        } catch (ex: Exception) {
            dbHelper.deleteDictionary(dictId)
            throw ex
        }
        return title
    }

    private fun bindAndInsert(
        insertTerm: android.database.sqlite.SQLiteStatement,
        insertFts: android.database.sqlite.SQLiteStatement,
        dictId: Long,
        term: String,
        reading: String,
        readingHira: String,
        rules: String,
        glossJson: String,
        seq: Int,
        plain: String
    ) {
        insertTerm.clearBindings()
        insertTerm.bindLong(1, dictId)
        insertTerm.bindString(2, term)
        insertTerm.bindString(3, reading)
        insertTerm.bindString(4, readingHira)
        insertTerm.bindString(5, "")
        insertTerm.bindString(6, rules)
        insertTerm.bindLong(7, 0L)
        insertTerm.bindString(8, glossJson)
        insertTerm.bindLong(9, seq.toLong())
        insertTerm.bindString(10, "")
        insertTerm.bindString(11, plain)
        insertTerm.executeInsert()

        if (plain.isNotEmpty()) {
            insertFts.clearBindings()
            insertFts.bindLong(1, dictId)
            insertFts.bindString(2, term)
            insertFts.bindString(3, reading)
            insertFts.bindString(4, plain)
            insertFts.executeInsert()
        }
    }

    private fun decodeWarodai(raw: ByteArray): String {
        val text = when {
            raw.size >= 2 && raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte() ->
                String(raw, 2, raw.size - 2, Charset.forName("UTF-16LE"))
            raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte() ->
                String(raw, 2, raw.size - 2, Charset.forName("UTF-16BE"))
            raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte() ->
                String(raw, 3, raw.size - 3, StandardCharsets.UTF_8)
            else -> String(raw, StandardCharsets.UTF_8)
        }
        return text.replace("\r\n", "\n").replace("\r", "\n")
    }

    private fun parseEntries(text: String): List<Entry> {
        val out = ArrayList<Entry>(100000)
        val blocks = text.split(Regex("\n\\s*\n"))
        for (block in blocks) {
            val lines = block.split('\n').filter { it.isNotBlank() }
            if (lines.isEmpty()) continue
            val m = HDR_RE.matchEntire(lines[0].trim()) ?: continue
            var kanaS = m.groupValues[1].trim()
            val kanjiS = m.groupValues[2]
            var num = m.groupValues[3]
            val rom = m.groupValues[4]
            val extra = m.groupValues[5].trim()
            val id = m.groupValues[6]
            val seq = id.replace("-", "").toIntOrNull() ?: 0

            if (num.isEmpty()) {
                val rm = Regex("""\s*([IVX]+)$""").find(kanaS)
                if (rm != null) {
                    num = rm.groupValues[1]
                    kanaS = kanaS.substring(0, rm.range.first)
                }
            }
            val kana = kanaS.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            val kanji = if (kanjiS.isNotEmpty()) {
                kanjiS.split(',').map { grp ->
                    grp.split('･').map { ROMAN_TAIL.replace(it.trim(), "") }.filter { it.isNotEmpty() }
                }.filter { it.isNotEmpty() }
            } else emptyList()

            val rawForms = mutableListOf<Pair<String, String>>()
            val hw: String
            if (kanji.isNotEmpty()) {
                val pairs = when {
                    kanji.size == kana.size -> kanji.zip(kana)
                    kanji.size == 1 -> kana.map { kanji[0] to it }
                    else -> kanji.map { it to kana[0] }
                }
                for ((grp, kn) in pairs) {
                    for (f in grp) rawForms.add(stripDots(f) to stripDots(kn))
                }
                hw = stripDots(kanji[0][0])
            } else {
                for (kn in kana) rawForms.add(stripDots(kn) to stripDots(kn))
                hw = stripDots(kana[0])
            }
            val forms = rawForms.filter { it.first.isNotEmpty() }.distinct().toMutableList()
            if (forms.isEmpty()) continue
            out.add(Entry(id, seq, kana, kanji, num, rom, extra, lines.drop(1), forms, hw, stripDots(kana[0])))
        }
        return out
    }

    private fun parseBody(e: Entry) {
        val pre = mutableListOf<ParsedItem>()
        val senses = mutableListOf<Sense>()
        var cur: MutableList<ParsedItem> = pre
        for (line in e.lines) {
            val it = parseLine(line)
            if (it.num != null) {
                val s = Sense(it.num, mutableListOf())
                senses.add(s)
                cur = s.items
            }
            cur.add(it)
        }
        e.pre = pre
        e.senses = senses
    }

    private fun parseLine(line: String): ParsedItem {
        var s = line.trim()
        var num: Int? = null
        var sub: String? = null
        var colon = false
        SENSE_RE.find(s)?.let {
            num = it.groupValues[1].toInt()
            colon = it.groupValues[2].isNotEmpty()
            s = s.substring(it.range.last + 1)
        }
        SUB_RE.find(s)?.let {
            sub = it.groupValues[1]
            colon = colon || it.groupValues[2].isNotEmpty()
            s = s.substring(it.range.last + 1)
        }
        if (s.startsWith(':')) {
            colon = true
            s = s.substring(1).trim()
        }
        var tmp = s
        val labels = mutableListOf<String>()
        var idiom = false
        while (true) {
            val lm = LABEL_RE.find(tmp)
            if (lm != null) {
                labels.add(lm.groupValues[1])
                tmp = tmp.substring(lm.range.last + 1)
                continue
            }
            if (tmp.startsWith(':')) {
                tmp = tmp.substring(1).trimStart()
                continue
            }
            if (tmp.startsWith('◇')) {
                idiom = true
                tmp = tmp.substring(1).trimStart()
                continue
            }
            break
        }
        val ph = if (tmp.isNotEmpty()) splitPhrase(tmp) else null
        return if (ph != null) {
            ParsedItem(num, sub, colon, labels, idiom, true, "", ph.first, stripTail(ph.second))
        } else {
            var body = s
            if (body.startsWith('◇')) {
                idiom = true
                body = body.substring(1).trimStart()
            }
            ParsedItem(num, sub, colon, emptyList(), idiom, false, stripTail(body), "", "")
        }
    }

    private fun splitPhrase(s: String): Pair<String, String>? {
        val m = CYR_OR_TAG.find(s)
        val idx = m?.range?.first ?: s.length
        val prefix = s.substring(0, idx)
        if (prefix.isBlank() || !prefix.any { isJpCore(it) }) return null
        val c0 = prefix.trimStart()[0]
        if (!(isJpCore(c0) || c0 in "…『「[(" || (c0.code < 128 && c0.isLetter()))) return null
        var jp = prefix.trimEnd()
        while (jp.isNotEmpty() && jp.last() in "([«") {
            val op = jp.last()
            val cl = when (op) { '(' -> ')'; '[' -> ']'; else -> '»' }
            if (jp.count { it == op } > jp.count { it == cl }) jp = jp.dropLast(1).trimEnd() else break
        }
        val ru = s.substring(jp.length).trim()
        return jp.trim() to ru
    }

    private fun extractExtraForms(e: Entry) {
        val candidates = e.pre + e.senses.mapNotNull { it.items.firstOrNull() }
        for (it in candidates) {
            val list = when {
                it.isPhrase && it.ru.isEmpty() && !it.colon && it.labels.isNotEmpty() -> splitAlternatives(it.jp)
                !it.isPhrase -> {
                    val m = Regex("""^\(<i>тж\.</i>\s*([^)<А-Яа-я]+)\)""").find(it.text)
                    if (m != null) splitAlternatives(m.groupValues[1]) else emptyList()
                }
                else -> emptyList()
            }
            for (c in list) {
                if (c.isNotEmpty() && c.length <= 10 && c.all { isKanji(it) || isKana(it) }) {
                    val pair = c to e.hwReading
                    if (pair !in e.forms) e.forms.add(pair)
                }
            }
        }
    }

    // --------------------------------------------------------------------------- rendering

    private fun renderEntry(e: Entry, byId: Map<String, Entry>): JsonObject {
        val top = JsonArray()
        if (e.extra.isNotEmpty()) {
            val ex = e.extra.trim('[', ']')
            top.add(pillNode(ex, ex, PILL_COLORS["geo"]!!))
        }
        top.add(spanNode(
            "[" + e.rom + "]" + (if (e.num.isNotEmpty()) " ${e.num}" else ""),
            style("fontSize" to "0.85em", "color" to "#8c8c8c")
        ))
        val content = JsonArray()
        content.add(divNode(top, data = "header"))
        for (node in renderBody(e, byId, depth = 0)) content.add(node)
        return JsonObject().apply {
            addProperty("type", "structured-content")
            add("content", content)
        }
    }

    private fun renderBody(e: Entry, byId: Map<String, Entry>, depth: Int, skipPreForms: Boolean = false): List<JsonElement> {
        val out = mutableListOf<JsonElement>()
        val pre = if (skipPreForms) e.pre.filterNot { it.isPhrase && it.colon && it.ru.isEmpty() } else e.pre
        out.addAll(renderItems(pre, e, byId, depth))
        if (e.senses.isNotEmpty()) {
            val lis = JsonArray()
            for (s in e.senses) {
                val liContent = JsonArray()
                for (n in renderItems(s.items, e, byId, depth)) liContent.add(n)
                lis.add(tagNode("li", liContent, style = style("marginBottom" to "0.15em"), data = "sense"))
            }
            out.add(tagNode("ol", lis, style = style("marginTop" to "0.1em", "marginBottom" to "0.1em", "paddingLeft" to "1.4em")))
        }
        return out
    }

    private fun renderItems(items: List<ParsedItem>, e: Entry, byId: Map<String, Entry>, depth: Int): List<JsonElement> {
        val out = mutableListOf<JsonElement>()
        val exBuf = mutableListOf<List<JsonElement>>()

        fun flushExamples() {
            if (exBuf.isEmpty()) return
            if (exBuf.size <= 1) {
                for (u in exBuf) out.addAll(u)
            } else {
                out.addAll(exBuf[0])
                val rest = JsonArray()
                rest.add(tagNode(
                    "summary",
                    JsonPrimitive(pluralExamples(exBuf.size - 1)),
                    style = style("cursor" to "pointer", "fontSize" to "0.85em", "color" to "#8c8c8c")
                ))
                for (u in exBuf.drop(1)) for (n in u) rest.add(n)
                out.add(tagNode(
                    "details",
                    rest,
                    style = style("marginTop" to "0.2em", "marginBottom" to "0.2em"),
                    data = "extra-examples"
                ))
            }
            exBuf.clear()
        }

        for (it in items) {
            val refs = mutableListOf<Pair<String, String>>()
            val prefix = mutableListOf<JsonElement>()
            if (it.sub != null) {
                flushExamples()
                prefix.add(spanNode("${it.sub}) ", style("fontWeight" to "bold")))
            }
            if (it.isPhrase) {
                val jaArr = JsonArray()
                for (p in prefix) jaArr.add(p)
                if (it.idiom) jaArr.add(spanNode("◇ ", style("color" to "rgba(230,140,30,1)")))
                for (n in renderJp(tokenizeJp(it.jp), e)) jaArr.add(n)
                val boxContent = JsonArray()
                boxContent.add(tagNode("div", jaArr, style = style("fontSize" to "1.05em"), data = "example-sentence-a", lang = "ja"))

                val ruArr = JsonArray()
                for (lb in it.labels) {
                    if (lb.trimEnd(':') == "связ.") continue
                    for (n in renderItalic(lb, e)) ruArr.add(n)
                    ruArr.add(" ")
                }
                if (it.ru.isNotEmpty()) {
                    for (n in renderMarkup(it.ru, e, byId, refs)) ruArr.add(n)
                }
                if (ruArr.size() > 0) {
                    boxContent.add(tagNode("div", ruArr, data = "example-sentence-b"))
                }
                val boxStyle = if (it.idiom) idiomBoxStyle() else exBoxStyle()
                val box = tagNode("div", boxContent, style = boxStyle, data = if (it.idiom) "idiom" else "example-sentence")
                val xrefs = if (depth == 0 && refs.isNotEmpty()) renderPreviews(refs, byId, isPureRef(it.ru)) else emptyList()

                if ((it.colon && it.ru.isEmpty()) || it.sub != null) {
                    flushExamples()
                    out.add(box)
                    out.addAll(xrefs)
                } else {
                    exBuf.add(listOf(box) + xrefs)
                }
            } else {
                if (it.text.isEmpty()) continue
                flushExamples()
                val gArr = JsonArray()
                for (p in prefix) gArr.add(p)
                for (n in renderMarkup(it.text, e, byId, refs)) gArr.add(n)
                out.add(divNode(gArr, data = "gloss"))
                if (depth == 0 && refs.isNotEmpty()) {
                    out.addAll(renderPreviews(refs, byId, isPureRef(it.text)))
                }
            }
        }
        flushExamples()
        return out
    }

    private fun renderPreviews(refs: List<Pair<String, String>>, byId: Map<String, Entry>, open: Boolean): List<JsonElement> {
        val out = mutableListOf<JsonElement>()
        val seen = HashSet<String>()
        for ((rid, _) in refs) {
            if (!seen.add(rid)) continue
            var target = byId[rid] ?: continue
            // follow pure-ref chain up to 2 hops
            repeat(2) {
                val all = target.pre + target.senses.flatMap { it.items }
                if (all.size == 1 && !all[0].isPhrase && isPureRef(all[0].text)) {
                    val nextId = Regex("""href="#([\d-]+)"""").find(all[0].text)?.groupValues?.get(1)
                    if (nextId != null && nextId != target.id && byId[nextId] != null) {
                        target = byId[nextId]!!
                    }
                }
            }
            val bodyNodes = renderBody(target, byId, depth = 1)
            if (bodyNodes.isEmpty()) continue
            val headArr = JsonArray().apply {
                add(spanNode("→ ", style("fontWeight" to "bold")))
                add(linkNode(target.hw, tagNode("span", JsonPrimitive(target.label()), lang = "ja")))
                add(spanNode(" (${target.rom})", style("fontSize" to "0.85em", "color" to "#8c8c8c")))
            }
            val boxArr = JsonArray()
            if (open) {
                boxArr.add(divNode(headArr))
                for (n in bodyNodes) boxArr.add(n)
                out.add(tagNode("div", boxArr, style = refBoxStyle(), data = "xref"))
            } else {
                boxArr.add(tagNode("summary", headArr))
                for (n in bodyNodes) boxArr.add(n)
                out.add(tagNode("details", boxArr, style = refBoxStyle(), data = "xref"))
            }
        }
        return out
    }

    private fun renderMarkup(s: String, e: Entry, byId: Map<String, Entry>, refs: MutableList<Pair<String, String>>?): List<JsonElement> {
        val out = mutableListOf<JsonElement>()
        var pos = 0
        for (m in MARKUP_RE.findAll(s)) {
            if (m.range.first > pos) out.addAll(renderPlain(s.substring(pos, m.range.first), e))
            if (m.groups[1] != null) {
                out.addAll(renderItalic(m.groupValues[1], e))
            } else {
                val rid = m.groupValues[2]
                val txt = m.groupValues[3]
                refs?.add(rid to txt)
                val q = byId[rid]?.hw ?: extractLinkQuery(txt)
                out.add(linkNode(q, JsonPrimitive(txt)))
            }
            pos = m.range.last + 1
        }
        if (pos < s.length) out.addAll(renderPlain(s.substring(pos), e))
        return out
    }

    private fun renderPlain(s: String, e: Entry): List<JsonElement> {
        val out = mutableListOf<JsonElement>()
        for (m in JP_SPLIT_RE.findAll(s)) {
            val frag = m.value
            if (frag.any { isJpCore(it) }) {
                val arr = JsonArray()
                for (n in renderJp(tokenizeJp(frag), e)) arr.add(n)
                out.add(tagNode("span", arr, lang = "ja"))
            } else {
                out.add(JsonPrimitive(frag))
            }
        }
        return out
    }

    private fun renderItalic(s: String, e: Entry): List<JsonElement> {
        val toks = s.trim().trimEnd(':').split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (toks.isNotEmpty() && toks.all { it in ABBR } && toks.none { it in NON_PILL }) {
            val out = mutableListOf<JsonElement>()
            for (t in toks) {
                val (cat, title) = ABBR[t]!!
                out.add(pillNode(t.trimEnd('.'), title, PILL_COLORS[cat]!!))
            }
            if (s.trim().endsWith(':')) out.add(JsonPrimitive(": "))
            return out
        }
        val arr = JsonArray()
        for (n in renderPlain(s, e)) arr.add(n)
        return listOf(tagNode("span", arr, style = style("fontStyle" to "italic", "color" to "#8c8c8c")))
    }

    private fun renderJp(toks: List<JpTok>, e: Entry): List<JsonElement> {
        val out = mutableListOf<JsonElement>()
        for (t in toks) {
            when (t) {
                is JpTok.Text -> out.addAll(highlightText(t.s, e))
                is JpTok.Tilde -> out.add(spanNode(e.hw, style("color" to "#e0663a", "fontWeight" to "bold"), data = "example-keyword"))
                is JpTok.Ruby -> {
                    val arr = JsonArray().apply {
                        add(t.base)
                        add(tagNode("rt", JsonPrimitive(t.rt)))
                    }
                    out.add(tagNode("ruby", arr))
                }
                is JpTok.Note -> out.add(spanNode("(${t.s})", style("fontSize" to "0.85em", "color" to "#8c8c8c")))
                is JpTok.Opt -> {
                    out.add(spanNode("[", style("fontSize" to "0.85em", "color" to "#8c8c8c")))
                    out.addAll(renderJp(t.inner, e))
                    out.add(spanNode("]", style("fontSize" to "0.85em", "color" to "#8c8c8c")))
                }
                is JpTok.Alt -> {
                    out.add(spanNode("(", style("fontSize" to "0.85em", "color" to "#8c8c8c")))
                    out.addAll(renderJp(t.inner, e))
                    out.add(spanNode(")", style("fontSize" to "0.85em", "color" to "#8c8c8c")))
                }
            }
        }
        return out
    }

    private fun highlightText(s: String, e: Entry): List<JsonElement> {
        if (s.isEmpty()) return emptyList()
        val out = mutableListOf<JsonElement>()
        val buf = StringBuilder()
        var i = 0
        while (i < s.length) {
            var hit: String? = null
            for (f in e.hlForms) {
                if (s.startsWith(f, i)) {
                    hit = f
                    break
                }
            }
            if (hit != null && (hit.length > 1 || isKanji(hit[0]))) {
                if (buf.isNotEmpty()) {
                    out.add(JsonPrimitive(buf.toString()))
                    buf.setLength(0)
                }
                out.add(spanNode(hit, style("color" to "#e0663a", "fontWeight" to "bold"), data = "example-keyword"))
                i += hit.length
            } else {
                buf.append(s[i])
                i++
            }
        }
        if (buf.isNotEmpty()) out.add(JsonPrimitive(buf.toString()))
        return out
    }

    // --------------------------------------------------------------------------- phrase entries

    private data class PhraseRow(val term: String, val rules: String, val glossJson: String, val plain: String)

    private fun buildPhraseRows(e: Entry, byId: Map<String, Entry>): List<PhraseRow> {
        val out = mutableListOf<PhraseRow>()
        val pairs = mutableListOf<Pair<ParsedItem, Pair<Int, String?>?>>()
        for (it in e.pre) pairs.add(it to null)
        for (s in e.senses) {
            val g = s.items.firstOrNull { !it.isPhrase && it.text.isNotEmpty() }?.text
            for (it in s.items) pairs.add(it to (s.num to g))
        }
        for ((it, ctx) in pairs) {
            if (!it.isPhrase || it.ru.isEmpty()) continue
            val refs = mutableListOf<Pair<String, String>>()
            val content = JsonArray()
            if (it.idiom) {
                content.add(divNode(JsonArray().apply { add(pillNode("◇ идиома", "идиома", "#c77a1a")) }))
            }
            val ruArr = JsonArray()
            for (lb in it.labels) {
                if (lb.trimEnd(':') == "связ.") continue
                for (n in renderItalic(lb, e)) ruArr.add(n)
                ruArr.add(" ")
            }
            for (n in renderMarkup(it.ru, e, byId, refs)) ruArr.add(n)
            content.add(divNode(ruArr, data = "gloss"))
            if (refs.isNotEmpty()) {
                for (p in renderPreviews(refs, byId, isPureRef(it.ru))) content.add(p)
            }
            val srcArr = JsonArray().apply {
                add(spanNode("из статьи ", style("fontSize" to "0.85em", "color" to "#8c8c8c")))
                add(linkNode(e.hw, tagNode("span", JsonPrimitive(e.label()), lang = "ja")))
                if (ctx != null) {
                    add(spanNode(" — ${ctx.first})", style("fontSize" to "0.85em", "color" to "#8c8c8c")))
                }
            }
            content.add(tagNode("div", srcArr, style = exBoxStyle().apply { addProperty("marginTop", "0.4em") }, data = "source"))
            val glossJson = JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("type", "structured-content")
                    add("content", content)
                })
            }.toString()
            val plain = stripHtml(it.ru).take(180)
            val seen = HashSet<String>()
            for (alt in splitAlternatives(it.jp)) {
                for (surf in expandVariants(tokenizeJp(alt), e.hw)) {
                    val term = cleanTerm(surf)
                    if (term.isEmpty() || term.length > 32 || !term.any { isJpCore(it) }) continue
                    if (seen.add(term)) {
                        out.add(PhraseRow(term, guessRules(term, term, it.ru), glossJson, plain))
                    }
                }
            }
        }
        return out
    }

    // --------------------------------------------------------------------------- JP tokenizer & helpers

    private fun tokenizeJp(s: String): List<JpTok> {
        val toks = mutableListOf<JpTok>()
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotEmpty()) {
                toks.add(JpTok.Text(buf.toString()))
                buf.setLength(0)
            }
        }
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '～') {
                flush(); toks.add(JpTok.Tilde); i++
            } else if (c == '/') {
                val j = s.indexOf('/', i + 1)
                val r = if (j > 0) s.substring(i + 1, j) else ""
                if (j > 0 && r.isNotEmpty() && r.all { isKana(it) || it in "ー・" }) {
                    val b = buf.toString()
                    var k = b.length
                    while (k > 0 && isKanji(b[k - 1])) k--
                    if (k < b.length) {
                        buf.setLength(k)
                        flush()
                        toks.add(JpTok.Ruby(b.substring(k), JapaneseUtils.katakanaToHiragana(r)))
                    } else {
                        flush()
                        toks.add(JpTok.Note(JapaneseUtils.katakanaToHiragana(r)))
                    }
                    i = j + 1
                } else {
                    buf.append(c); i++
                }
            } else if (c == '[' || c == '(') {
                val cl = if (c == '[') ']' else ')'
                val j = matchClose(s, i, c, cl)
                val inner = if (j > 0) s.substring(i + 1, j) else ""
                if (j > 0 && !CYR_RE.containsMatchIn(inner) && inner.any { isJpCore(it) }) {
                    flush()
                    val sub = tokenizeJp(inner)
                    toks.add(if (c == '[') JpTok.Opt(sub) else JpTok.Alt(sub))
                    i = j + 1
                } else {
                    buf.append(c); i++
                }
            } else {
                buf.append(c); i++
            }
        }
        flush()
        return toks
    }

    private fun matchClose(s: String, start: Int, op: Char, cl: Char): Int {
        var depth = 0
        for (j in start until s.length) {
            if (s[j] == op) depth++
            else if (s[j] == cl) {
                depth--
                if (depth == 0) return j
            }
        }
        return -1
    }

    private fun expandVariants(toks: List<JpTok>, hw: String, limit: Int = 6): List<String> {
        var res = listOf("")
        for (t in toks) {
            when (t) {
                is JpTok.Note -> Unit
                is JpTok.Text -> res = res.map { it + t.s }
                is JpTok.Tilde -> res = res.map { it + hw }
                is JpTok.Ruby -> res = res.map { it + t.base }
                is JpTok.Opt -> {
                    val opts = expandVariants(t.inner, hw, limit) + ""
                    res = res.flatMap { s -> opts.map { s + it } }.take(limit)
                }
                is JpTok.Alt -> {
                    val alts = expandVariants(t.inner, hw, limit)
                    val next = mutableListOf<String>()
                    for (s in res) {
                        next.add(s)
                        for (a in alts) {
                            replaceTail(s, a)?.let { next.add(it) }
                        }
                    }
                    res = next.take(limit)
                }
            }
        }
        return res
    }

    private fun replaceTail(surf: String, alt: String): String? {
        val n = alt.length
        for (l in listOf(n, n - 1, n + 1, n - 2, n + 2)) {
            if (l <= 0 || l > surf.length) continue
            val seg = surf.substring(surf.length - l)
            if (seg[0] in PARTICLES && alt[0] !in PARTICLES) continue
            if (isKanji(seg[0]) || JapaneseUtils.isKatakana(seg[0]) || l == surf.length || surf[surf.length - l - 1] in PARTICLES) {
                return surf.substring(0, surf.length - l) + alt
            }
        }
        return null
    }

    private fun splitAlternatives(jp: String): List<String> {
        val out = mutableListOf<String>()
        val cur = StringBuilder()
        var depth = 0
        var i = 0
        while (i < jp.length) {
            val c = jp[i]
            if (c == '[' || c == '(') depth++
            else if (c == ']' || c == ')') depth--
            if (c == ',' && depth == 0 && i + 1 < jp.length && jp[i + 1] == ' ') {
                out.add(cur.toString().trim()); cur.setLength(0); i += 2; continue
            }
            cur.append(c); i++
        }
        out.add(cur.toString().trim())
        return out.filter { it.isNotEmpty() }
    }

    private fun cleanTerm(s: String): String {
        var r = s.trim()
        val lead = r.startsWith('…')
        r = r.trim('…').trim()
        if (lead) {
            for (p in listOf("から", "より", "まで", "の", "を", "に", "へ", "が", "と", "で", "は", "も")) {
                if (r.startsWith(p) && r.length > p.length + 1) {
                    r = r.substring(p.length)
                    break
                }
            }
        }
        return r.replace(Regex("[『』「」]"), "").trimEnd('、', ',').trim()
    }

    private fun isPureRef(s: String): Boolean {
        if (!s.contains("<a ")) return false
        var t = s.replace(Regex("""<a [^>]*>.*?</a>"""), "")
        t = t.replace(Regex("</?i>"), "")
        t = t.replace(Regex("""\b(см|ср|тж|кн|уст|прост|разг|связ|поэт|вежл|обр|перен|ист|буд|эпист)\."""), "")
        t = t.replace(Regex("""[\s,.;:]|и т\. п"""), "")
        return t.isEmpty()
    }

    private fun extractLinkQuery(txt: String): String {
        val m = Regex("【([^】]*)】").find(txt)
        val q = if (m != null) m.groupValues[1].split('･', ',')[0] else txt.split('(', ',', '【')[0]
        return stripDots(ROMAN_TAIL.replace(q.trim(), "")).ifEmpty { txt }
    }

    private fun firstGlossText(e: Entry): String {
        for (s in e.senses) for (it in s.items) {
            if (!it.isPhrase && it.text.isNotEmpty()) return it.text
            if (it.isPhrase && it.ru.isNotEmpty()) return it.ru
        }
        for (it in e.pre) {
            if (!it.isPhrase && it.text.isNotEmpty()) return it.text
            if (it.isPhrase && it.ru.isNotEmpty()) return it.ru
        }
        return ""
    }

    private fun guessRules(term: String, reading: String, ru: String): String {
        if (term.endsWith("する") || term.endsWith("為る")) return "vs"
        if (term == "くる" || term == "来る" || term.endsWith("てくる") || term.endsWith("て来る")) return "vk"
        if (term.endsWith("ずる")) return "vz"
        val cleanRu = ru.replace(Regex("<i>.*?</i>"), " ").replace(Regex("<[^>]+>"), " ")
            .replace(Regex("""\([^)]*\)|\[[^\]]*]"""), " ").replace("\u0301", "")
        val w = Regex("[А-Яа-яЁё-]+").find(cleanRu)?.value?.lowercase().orEmpty()
        val last = term.lastOrNull() ?: return ""
        if (last in "うくぐすつぬぶむる" && RU_VERB_RE.containsMatchIn(w)) {
            if (last == 'る') {
                val src = if (reading.isNotEmpty() && isKana(reading.last())) reading else term
                if (src.length >= 2 && (src[src.length - 2] in I_ROW || isKanji(src[src.length - 2]))) {
                    return "v1 v5"
                }
            }
            return "v5"
        }
        if (last == 'い' && (term.endsWith("ない") || term.endsWith("しい") || RU_ADJ_RE.containsMatchIn(w))) {
            return "adj-i"
        }
        return ""
    }

    private fun pluralExamples(n: Int): String {
        val m10 = n % 10
        val m100 = n % 100
        val w = when {
            m10 == 1 && m100 != 11 -> "пример"
            m10 in 2..4 && m100 !in 12..14 -> "примера"
            else -> "примеров"
        }
        return "Ещё $n $w"
    }

    private fun stripDots(s: String) = s.replace("…", "").trim()

    private fun stripTail(s: String): String {
        val t = s.trimEnd()
        return when {
            t.endsWith(';') -> t.dropLast(1).trimEnd()
            t.endsWith('.') && !ABBR_END.containsMatchIn(t) -> t.dropLast(1).trimEnd()
            else -> t
        }
    }

    private fun stripHtml(s: String): String =
        s.replace(Regex("<[^>]+>"), "").replace(Regex("\\s+"), " ").trim()

    private fun isKanji(c: Char) = JapaneseUtils.isKanji(c) || c in "々〆〇ヶ"
    private fun isKana(c: Char) = JapaneseUtils.isHiragana(c) || JapaneseUtils.isKatakana(c)
    private fun isJpCore(c: Char) = isKanji(c) || isKana(c) || c == '～'

    // --------------------------------------------------------------------------- JSON node builders

    private fun style(vararg pairs: Pair<String, String>) = JsonObject().apply {
        for ((k, v) in pairs) addProperty(k, v)
    }

    private fun exBoxStyle() = style(
        "borderStyle" to "none none none solid",
        "borderWidth" to "0 0 0 3px",
        "borderColor" to "rgba(127,127,127,0.6)",
        "backgroundColor" to "rgba(127,127,127,0.09)",
        "borderRadius" to "0.3em",
        "padding" to "0.15em 0.5em",
        "marginTop" to "0.2em",
        "marginBottom" to "0.2em"
    )

    private fun idiomBoxStyle() = exBoxStyle().apply {
        addProperty("borderColor", "rgba(230,140,30,0.85)")
        addProperty("backgroundColor", "rgba(230,140,30,0.09)")
    }

    private fun refBoxStyle() = style(
        "borderStyle" to "solid",
        "borderWidth" to "1px",
        "borderColor" to "rgba(60,130,220,0.55)",
        "borderRadius" to "0.3em",
        "padding" to "0.15em 0.5em",
        "marginTop" to "0.25em",
        "marginBottom" to "0.25em",
        "backgroundColor" to "rgba(60,130,220,0.06)"
    )

    private fun pillNode(text: String, title: String, bg: String) = JsonObject().apply {
        addProperty("tag", "span")
        addProperty("title", title)
        add("style", style(
            "fontSize" to "0.75em", "fontWeight" to "bold", "padding" to "0.1em 0.35em",
            "borderRadius" to "0.3em", "color" to "white", "marginRight" to "0.25em",
            "verticalAlign" to "text-bottom", "cursor" to "help", "wordBreak" to "keep-all",
            "fontStyle" to "normal", "backgroundColor" to bg
        ))
        addProperty("content", text)
    }

    private fun spanNode(text: String, st: JsonObject? = null, data: String? = null) =
        tagNode("span", JsonPrimitive(text), style = st, data = data)

    private fun divNode(content: JsonElement, data: String? = null) =
        tagNode("div", content, data = data)

    private fun linkNode(query: String, content: JsonElement) = JsonObject().apply {
        addProperty("tag", "a")
        addProperty("href", "?query=" + URLEncoder.encode(query, "UTF-8") + "&wildcards=off")
        add("content", content)
    }

    private fun tagNode(
        tag: String,
        content: JsonElement,
        style: JsonObject? = null,
        data: String? = null,
        lang: String? = null
    ) = JsonObject().apply {
        addProperty("tag", tag)
        if (lang != null) addProperty("lang", lang)
        if (style != null) add("style", style)
        if (data != null) add("data", JsonObject().apply { addProperty("content", data) })
        add("content", content)
    }
}
