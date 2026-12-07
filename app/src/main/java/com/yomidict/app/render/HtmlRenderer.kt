package com.yomidict.app.render

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.yomidict.app.db.KanjiRow
import com.yomidict.app.db.TermMetaRow
import com.yomidict.app.search.JapaneseUtils
import com.yomidict.app.search.LookupResult
import com.yomidict.app.search.MatchedTerm
import com.yomidict.app.search.SentenceToken
import java.net.URLEncoder

object HtmlRenderer {

    private val ALLOWED_TAGS = setOf(
        "span", "div", "ol", "ul", "li", "details", "summary",
        "ruby", "rt", "rp", "table", "thead", "tbody", "tfoot", "tr", "td", "th",
        "br", "a"
    )

    fun renderLookup(
        result: LookupResult,
        darkMode: Boolean,
        showKanjiSection: Boolean = true,
        selectedTokenIndex: Int? = null
    ): String {
        val sb = StringBuilder(4096)
        sb.append(htmlHeader(darkMode, result.customCss))

        if (result.query.isEmpty()) {
            sb.append("""<div class="empty">Введите японское слово, предложение, ромадзи или русское слово для поиска.</div>""")
            sb.append(htmlFooter())
            return sb.toString()
        }

        // Reverse search results (Russian/English -> Japanese)
        if (result.reverseMatches.isNotEmpty() && result.matchedTerms.isEmpty() && result.sentenceTokens.isEmpty()) {
            sb.append("""<div class="section-title">Найдено по переводу (${result.reverseMatches.size})</div>""")
            for (item in result.reverseMatches) {
                val qEnc = urlEnc(item.expression)
                sb.append("""<a class="rev-card" href="?query=$qEnc">""")
                sb.append("""<div class="rev-head"><span class="rev-expr">${esc(item.expression)}</span>""")
                if (item.reading.isNotEmpty() && item.reading != item.expression) {
                    sb.append(""" <span class="rev-read">${esc(item.reading)}</span>""")
                }
                sb.append("</div>")
                if (item.preview.isNotEmpty()) {
                    sb.append("""<div class="rev-prev">${esc(item.preview)}</div>""")
                }
                sb.append("</a>")
            }
            sb.append(htmlFooter())
            return sb.toString()
        }

        // If user clicked a specific token chip inside a sentence
        if (selectedTokenIndex != null && selectedTokenIndex in result.sentenceTokens.indices) {
            val tok = result.sentenceTokens[selectedTokenIndex]
            renderTermGroups(sb, tok.matches, result.metaByExpr, result.dictPriorities)
            if (tok.matches.isEmpty()) {
                sb.append("""<div class="empty">Нет словарных статей для «${esc(tok.surface)}».</div>""")
            }
            sb.append(htmlFooter())
            return sb.toString()
        }

        // Full sentence breakdown mode (all words, particles, and grammar!)
        if (result.showSentenceOverview && result.sentenceTokens.size >= 2) {
            renderSentenceBreakdown(sb, result, showKanjiSection)
            sb.append(htmlFooter())
            return sb.toString()
        }

        // Single-word / phrase mode
        if (result.matchedTerms.isEmpty() && result.grammarMatches.isEmpty() && result.kanjiRows.isEmpty()) {
            sb.append("""<div class="empty">Ничего не найдено по запросу «${esc(result.query)}».</div>""")
            sb.append(htmlFooter())
            return sb.toString()
        }

        renderTermGroups(sb, result.matchedTerms, result.metaByExpr, result.dictPriorities)

        // Grammar breakdown (e.g. Naminori entries for suffixes of a conjugated verb)
        val shownIds = result.matchedTerms.map { it.row.id }.toHashSet()
        val extraGrammar = result.grammarMatches.filter { it.row.id !in shownIds }
        if (extraGrammar.isNotEmpty()) {
            sb.append("""<div class="section-title">Грамматика и конструкции (${extraGrammar.size})</div>""")
            renderGrammarCards(sb, extraGrammar, result.dictPriorities)
        }

        if (showKanjiSection && result.kanjiRows.isNotEmpty()) {
            sb.append("""<div class="section-title">Кандзи (${result.kanjiRows.size})</div>""")
            for (kr in result.kanjiRows) {
                renderKanjiCard(sb, kr)
            }
        }

        sb.append(htmlFooter())
        return sb.toString()
    }

    private fun renderSentenceBreakdown(sb: StringBuilder, result: LookupResult, showKanjiSection: Boolean) {
        val wordTokens = result.sentenceTokens.filter { !it.isParticle }
        val particleTokens = LinkedHashMap<String, SentenceToken>().apply {
            for (t in result.sentenceTokens) {
                if (t.isParticle && t.surface !in this) put(t.surface, t)
            }
        }.values.toList()

        // 1. Content words in sentence order
        if (wordTokens.isNotEmpty()) {
            sb.append("""<div class="section-title">Слова предложения (${wordTokens.size})</div>""")
            for (tok in wordTokens) {
                renderTokenCard(sb, tok, result.dictPriorities)
            }
        }

        // 2. Grammar constructions detected across the sentence (e.g., from Naminori / DOJG)
        if (result.grammarMatches.isNotEmpty()) {
            sb.append("""<div class="section-title">Грамматика и конструкции (${result.grammarMatches.size})</div>""")
            renderGrammarCards(sb, result.grammarMatches, result.dictPriorities)
        }

        // 3. Dedicated category for grammatical particles (は, が, を, に, で, の, ので...)
        if (particleTokens.isNotEmpty()) {
            sb.append("""<div class="section-title">Грамматические частицы (${particleTokens.size})</div>""")
            for (tok in particleTokens) {
                renderTokenCard(sb, tok, result.dictPriorities)
            }
        }

        // 4. Kanji in sentence
        if (showKanjiSection && result.kanjiRows.isNotEmpty()) {
            sb.append("""<div class="section-title">Кандзи (${result.kanjiRows.size})</div>""")
            for (kr in result.kanjiRows) {
                renderKanjiCard(sb, kr)
            }
        }
    }

    private fun renderTokenCard(sb: StringBuilder, tok: SentenceToken, dictPrio: Map<Long, Int>) {
        val sortedMatches = tok.matches.sortedWith(
            compareBy<MatchedTerm> { dictPrio[it.row.dictId] ?: 999 }
                .thenByDescending { it.row.score }
                .thenBy { it.reasons.size }
        )
        val first = sortedMatches.firstOrNull()
        val cardClass = if (tok.isParticle) "entry-card particle-card" else "entry-card"
        sb.append("""<div class="$cardClass">""")
        sb.append("""<div class="headword-row">""")
        sb.append("""<div class="headword-main">""")
        if (first != null && first.row.reading.isNotEmpty() && first.row.reading != first.row.expression) {
            sb.append("""<div class="reading">${esc(first.row.reading)}</div>""")
        }
        sb.append("""<div class="expression token-expr">""")
        sb.append(renderClickableExpression(tok.surface))
        val targetQ = first?.row?.expression ?: tok.surface
        if (first != null && first.row.expression != tok.surface) {
            sb.append(""" <a class="base-form" href="?query=${urlEnc(targetQ)}">(${esc(first.row.expression)})</a>""")
        } else {
            sb.append(""" <a class="base-form" href="?query=${urlEnc(targetQ)}">↗</a>""")
        }
        sb.append("</div></div>")
        if (tok.isParticle) {
            sb.append("""<span class="prt-pill">частица</span>""")
        }
        sb.append("</div>")

        if (first != null && first.reasons.isNotEmpty()) {
            sb.append("""<div class="deinflect">${esc(tok.surface)} → ${esc(first.reasons.joinToString(" ← "))}</div>""")
        }

        if (sortedMatches.isEmpty()) {
            sb.append("""<div class="muted-note">Нет словарной статьи</div>""")
        } else {
            // Show up to 1 top entry per dictionary (ordered strictly by dictionary priority)
            val seenDicts = HashSet<Long>()
            for (mt in sortedMatches) {
                if (!seenDicts.add(mt.row.dictId)) continue
                sb.append("""<div class="dict-block">""")
                sb.append("""<span class="dict-badge">${esc(mt.row.dictTitle)}</span>""")
                sb.append("""<div class="gloss-body">""")
                renderGlossArray(sb, mt.row.glossJson)
                sb.append("</div></div>")
            }
        }
        sb.append("</div>")
    }

    private fun renderGrammarCards(sb: StringBuilder, matches: List<MatchedTerm>, dictPrio: Map<Long, Int>) {
        val sorted = matches.sortedWith(
            compareBy<MatchedTerm> { dictPrio[it.row.dictId] ?: 999 }
                .thenByDescending { it.matchedSource.length }
                .thenByDescending { it.row.score }
        )
        for (mt in sorted) {
            sb.append("""<div class="entry-card grammar-card">""")
            sb.append("""<div class="headword-row">""")
            sb.append("""<div class="headword-main">""")
            if (mt.row.reading.isNotEmpty() && mt.row.reading != mt.row.expression) {
                sb.append("""<div class="reading">${esc(mt.row.reading)}</div>""")
            }
            sb.append("""<div class="expression grammar-expr"><a class="token-link" href="?query=${urlEnc(mt.row.expression)}">${esc(mt.row.expression)}</a></div>""")
            sb.append("</div>")
            sb.append("""<span class="grammar-pill">${esc(mt.row.dictTitle)}</span>""")
            sb.append("</div>")
            sb.append("""<div class="gloss-body">""")
            renderGlossArray(sb, mt.row.glossJson)
            sb.append("</div></div>")
        }
    }

    private fun renderTermGroups(
        sb: StringBuilder,
        matchedTerms: List<MatchedTerm>,
        metaByExpr: Map<String, List<TermMetaRow>>,
        dictPrio: Map<Long, Int>
    ) {
        // Group matched terms by (expression, reading) and respect strict dictionary priority
        val groups = LinkedHashMap<Pair<String, String>, MutableList<MatchedTerm>>()
        for (mt in matchedTerms) {
            val key = mt.row.expression to mt.row.reading
            groups.getOrPut(key) { mutableListOf() }.add(mt)
        }

        val orderedGroups = groups.entries.sortedWith(
            compareByDescending<Map.Entry<Pair<String, String>, MutableList<MatchedTerm>>> { e ->
                e.value.maxOf { it.matchedSource.length }
            }.thenBy { e ->
                e.value.minOf { dictPrio[it.row.dictId] ?: 999 }
            }.thenByDescending { e ->
                e.value.maxOf { it.row.score }
            }
        )

        for ((pair, rawItems) in orderedGroups) {
            val items = rawItems.sortedWith(
                compareBy<MatchedTerm> { dictPrio[it.row.dictId] ?: 999 }
                    .thenByDescending { it.row.score }
                    .thenBy { it.row.id }
            )
            val (expr, read) = pair
            val first = items.first()
            sb.append("""<div class="entry-card">""")
            sb.append("""<div class="headword-row">""")
            sb.append("""<div class="headword-main">""")
            if (read.isNotEmpty() && read != expr) {
                sb.append("""<div class="reading">${esc(read)}</div>""")
            }
            sb.append("""<div class="expression">${renderClickableExpression(expr)}</div>""")
            sb.append("</div>")

            val metas = metaByExpr[expr].orEmpty()
            if (metas.isNotEmpty()) {
                sb.append("""<div class="meta-row">""")
                renderMetaBadges(sb, metas)
                sb.append("</div>")
            }
            sb.append("</div>")

            if (first.reasons.isNotEmpty()) {
                val chain = first.reasons.joinToString(" ← ")
                sb.append("""<div class="deinflect">${esc(first.matchedSource)} → ${esc(chain)}</div>""")
            }

            for (mt in items) {
                sb.append("""<div class="dict-block">""")
                sb.append("""<span class="dict-badge">${esc(mt.row.dictTitle)}</span>""")
                sb.append("""<div class="gloss-body">""")
                renderGlossArray(sb, mt.row.glossJson)
                sb.append("</div></div>")
            }
            sb.append("</div>")
        }
    }

    fun renderKanjiOnly(kanjiRows: List<KanjiRow>, charQuery: String, darkMode: Boolean): String {
        val sb = StringBuilder(2048)
        sb.append(htmlHeader(darkMode, ""))
        if (kanjiRows.isEmpty()) {
            sb.append("""<div class="empty">Нет данных по кандзи «${esc(charQuery)}». Импортируйте KANJIDIC2-RU.</div>""")
        } else {
            for (kr in kanjiRows) renderKanjiCard(sb, kr)
        }
        sb.append(htmlFooter())
        return sb.toString()
    }

    private fun renderKanjiCard(sb: StringBuilder, kr: KanjiRow) {
        sb.append("""<div class="kanji-card">""")
        sb.append("""<div class="kanji-top">""")
        sb.append("""<div class="kanji-char">${esc(kr.character)}</div>""")
        sb.append("""<div class="kanji-info">""")
        sb.append("""<span class="dict-badge">${esc(kr.dictTitle)}</span>""")
        val meanings = try {
            JsonParser.parseString(kr.meaningsJson).asJsonArray.map { it.asString }
        } catch (_: Exception) {
            emptyList()
        }
        if (meanings.isNotEmpty()) {
            sb.append("""<div class="kanji-meanings">${esc(meanings.joinToString("; "))}</div>""")
        }
        if (kr.onyomi.isNotEmpty()) {
            sb.append("""<div class="kanji-read"><b>Он:</b> ${esc(kr.onyomi)}</div>""")
        }
        if (kr.kunyomi.isNotEmpty()) {
            sb.append("""<div class="kanji-read"><b>Кун:</b> ${esc(kr.kunyomi)}</div>""")
        }
        sb.append("</div></div>")

        val stats = try {
            JsonParser.parseString(kr.statsJson).asJsonObject
        } catch (_: Exception) {
            JsonObject()
        }
        if (stats.size() > 0) {
            sb.append("""<div class="kanji-stats">""")
            val labels = mapOf(
                "strokes" to "Черт",
                "grade" to "Класс",
                "freq" to "Частота",
                "jlpt_old" to "JLPT",
                "radical" to "Ключ",
                "nanori" to "Нанори"
            )
            for ((k, v) in stats.entrySet()) {
                val lbl = labels[k] ?: k
                sb.append("""<span class="stat-chip">${esc(lbl)}: <b>${esc(v.asString)}</b></span>""")
            }
            sb.append("</div>")
        }
        sb.append("</div>")
    }

    private fun renderMetaBadges(sb: StringBuilder, metas: List<TermMetaRow>) {
        var shown = 0
        for (m in metas) {
            if (shown >= 4) break
            try {
                val el = JsonParser.parseString(m.dataJson)
                if (m.mode == "freq") {
                    val freqText = when {
                        el.isJsonPrimitive -> el.asString
                        el.isJsonObject -> {
                            val o = el.asJsonObject
                            val f = o.get("frequency")
                            when {
                                f == null -> o.get("displayValue")?.asString ?: ""
                                f.isJsonPrimitive -> f.asString
                                f.isJsonObject -> f.asJsonObject.get("displayValue")?.asString
                                    ?: f.asJsonObject.get("value")?.asString ?: ""
                                else -> ""
                            }
                        }
                        else -> ""
                    }
                    if (freqText.isNotEmpty()) {
                        sb.append("""<span class="freq-pill">${esc(m.dictTitle)}: ${esc(freqText)}</span>""")
                        shown++
                    }
                } else if (m.mode == "pitch" && el.isJsonObject) {
                    val pitches = el.asJsonObject.getAsJsonArray("pitches")
                    if (pitches != null && pitches.size() > 0) {
                        val pos = pitches[0].asJsonObject.get("position")?.asString ?: ""
                        if (pos.isNotEmpty()) {
                            sb.append("""<span class="pitch-pill">[$pos]</span>""")
                            shown++
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun renderClickableExpression(expr: String): String {
        val sb = StringBuilder()
        for (c in expr) {
            if (JapaneseUtils.isKanji(c)) {
                sb.append("""<a class="kanji-link" href="yomidict://kanji/${urlEnc(c.toString())}">${esc(c.toString())}</a>""")
            } else {
                sb.append(esc(c.toString()))
            }
        }
        return sb.toString()
    }

    private fun renderGlossArray(sb: StringBuilder, glossJson: String) {
        val root = try {
            JsonParser.parseString(glossJson)
        } catch (_: Exception) {
            sb.append(esc(glossJson))
            return
        }
        if (!root.isJsonArray) {
            renderGlossItem(sb, root)
            return
        }
        val arr = root.asJsonArray
        if (arr.size() == 1) {
            renderGlossItem(sb, arr[0])
        } else {
            sb.append("<ol class=\"gloss-list\">")
            for (item in arr) {
                sb.append("<li>")
                renderGlossItem(sb, item)
                sb.append("</li>")
            }
            sb.append("</ol>")
        }
    }

    private fun renderGlossItem(sb: StringBuilder, el: JsonElement) {
        when {
            el.isJsonPrimitive && el.asJsonPrimitive.isString -> {
                sb.append(esc(el.asString).replace("\n", "<br>"))
            }
            el.isJsonObject -> {
                val obj = el.asJsonObject
                val type = obj.get("type")?.asString
                when (type) {
                    "structured-content" -> {
                        obj.get("content")?.let { renderNode(sb, it) }
                    }
                    "text" -> {
                        sb.append(esc(obj.get("text")?.asString ?: "").replace("\n", "<br>"))
                    }
                    else -> {
                        obj.get("content")?.let { renderNode(sb, it) }
                    }
                }
            }
        }
    }

    private fun renderNode(sb: StringBuilder, node: JsonElement) {
        when {
            node.isJsonPrimitive && node.asJsonPrimitive.isString -> {
                sb.append(esc(node.asString).replace("\n", "<br>"))
            }
            node.isJsonArray -> {
                for (child in node.asJsonArray) renderNode(sb, child)
            }
            node.isJsonObject -> {
                val obj = node.asJsonObject
                val rawTag = obj.get("tag")?.asString ?: "span"
                val tag = if (rawTag in ALLOWED_TAGS) rawTag else "span"
                if (tag == "br") {
                    sb.append("<br>")
                    return
                }
                sb.append('<').append(tag)
                obj.get("lang")?.asString?.let {
                    sb.append(""" lang="${esc(it)}"""")
                }
                obj.get("title")?.asString?.let {
                    sb.append(""" title="${esc(it)}" data-tip="${esc(it)}"""")
                }
                if (tag == "a") {
                    val href = obj.get("href")?.asString ?: ""
                    if (href.startsWith("?") || href.startsWith("http://") || href.startsWith("https://")) {
                        sb.append(""" href="${esc(href)}"""")
                    }
                }
                if (tag == "details" && obj.get("open")?.asBoolean == true) {
                    sb.append(" open")
                }
                obj.getAsJsonObject("data")?.let { data ->
                    for ((k, v) in data.entrySet()) {
                        if (v.isJsonPrimitive) {
                            sb.append(""" data-${esc(k)}="${esc(v.asString)}"""")
                        }
                    }
                }
                obj.getAsJsonObject("style")?.let { style ->
                    val css = buildInlineCss(style)
                    if (css.isNotEmpty()) {
                        sb.append(""" style="$css"""")
                    }
                }
                sb.append('>')
                obj.get("content")?.let { renderNode(sb, it) }
                sb.append("</").append(tag).append('>')
            }
        }
    }

    private fun buildInlineCss(style: JsonObject): String {
        val sb = StringBuilder()
        for ((k, v) in style.entrySet()) {
            if (!v.isJsonPrimitive) continue
            val prop = camelToKebab(k)
            val valStr = v.asString.replace("\"", "").replace(";", "")
            sb.append(prop).append(':').append(valStr).append(';')
        }
        return sb.toString()
    }

    private fun camelToKebab(s: String): String {
        val sb = StringBuilder(s.length + 4)
        for (c in s) {
            if (c.isUpperCase()) {
                sb.append('-').append(c.lowercaseChar())
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun esc(s: String): String =
        s.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")

    private fun urlEnc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun htmlHeader(dark: Boolean, customCss: String): String {
        val bg = if (dark) "#121316" else "#F6F7FA"
        val card = if (dark) "#1C1E24" else "#FFFFFF"
        val fg = if (dark) "#E8EAF0" else "#1A1C22"
        val muted = if (dark) "#9AA0AE" else "#646B7A"
        val border = if (dark) "#2C303A" else "#E3E6EE"
        val link = if (dark) "#6EA8FE" else "#1D5FD1"
        val badgeBg = if (dark) "#2B3A55" else "#E6EEF9"
        val badgeFg = if (dark) "#9EC5FE" else "#1F4E8C"
        val grammarAccent = if (dark) "#A78BFA" else "#6D28D9"
        val prtBg = if (dark) "#233B34" else "#E6F4F0"
        val prtFg = if (dark) "#6EE7B7" else "#1E6B52"

        return """
<!DOCTYPE html>
<html lang="ru">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=2.0">
<style>
  * { box-sizing: border-box; }
  body {
    margin: 0;
    padding: 10px 12px 36px 12px;
    background: $bg;
    color: $fg;
    font-family: -apple-system, BlinkMacSystemFont, "Noto Sans", "Noto Sans JP", sans-serif;
    font-size: 15px;
    line-height: 1.5;
    word-wrap: break-word;
  }
  a { color: $link; text-decoration: none; }
  a:active { opacity: 0.65; }
  .empty {
    text-align: center;
    color: $muted;
    padding: 48px 16px;
    font-size: 15px;
  }
  .muted-note { color: $muted; font-size: 13px; }
  .section-title {
    font-size: 13px;
    font-weight: 700;
    text-transform: uppercase;
    letter-spacing: 0.04em;
    color: $muted;
    margin: 14px 4px 8px 4px;
  }
  .entry-card, .kanji-card {
    background: $card;
    border: 1px solid $border;
    border-radius: 12px;
    padding: 12px 14px;
    margin-bottom: 10px;
  }
  .grammar-card {
    border-left: 4px solid $grammarAccent;
  }
  .particle-card {
    border-left: 4px solid $prtFg;
  }
  .headword-row {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-end;
    justify-content: space-between;
    gap: 6px;
    margin-bottom: 6px;
  }
  .reading {
    font-size: 13px;
    color: $muted;
    line-height: 1.2;
  }
  .expression {
    font-size: 24px;
    font-weight: 700;
    line-height: 1.25;
  }
  .token-expr, .grammar-expr { font-size: 20px; }
  .base-form { font-size: 14px; font-weight: 400; color: $muted; }
  a.token-link { color: inherit; }
  a.kanji-link {
    color: inherit;
    border-bottom: 1px dotted $muted;
  }
  .deinflect {
    font-size: 12.5px;
    color: $muted;
    margin-bottom: 8px;
  }
  .meta-row {
    display: flex;
    flex-wrap: wrap;
    gap: 4px;
  }
  .freq-pill, .pitch-pill {
    font-size: 11px;
    font-weight: 700;
    padding: 2px 6px;
    border-radius: 5px;
    background: $badgeBg;
    color: $badgeFg;
  }
  .grammar-pill {
    font-size: 11px;
    font-weight: 700;
    padding: 2px 7px;
    border-radius: 5px;
    background: $grammarAccent;
    color: #fff;
  }
  .prt-pill {
    font-size: 11px;
    font-weight: 700;
    padding: 2px 7px;
    border-radius: 5px;
    background: $prtBg;
    color: $prtFg;
  }
  .dict-block {
    border-top: 1px solid $border;
    padding-top: 8px;
    margin-top: 8px;
  }
  .dict-block:first-of-type {
    border-top: none;
    padding-top: 2px;
    margin-top: 2px;
  }
  .dict-badge {
    display: inline-block;
    font-size: 11px;
    font-weight: 700;
    padding: 1px 7px;
    border-radius: 5px;
    background: $badgeBg;
    color: $badgeFg;
    margin-bottom: 5px;
  }
  .gloss-body ol, .gloss-body ul {
    margin: 4px 0;
    padding-left: 20px;
  }
  details > summary {
    cursor: pointer;
    user-select: none;
    padding: 2px 0;
  }
  ruby rt {
    font-size: 0.65em;
    color: $muted;
  }
  .kanji-top {
    display: flex;
    gap: 14px;
    align-items: flex-start;
  }
  .kanji-char {
    font-size: 46px;
    line-height: 1.1;
    font-weight: 500;
    min-width: 54px;
    text-align: center;
  }
  .kanji-meanings {
    font-size: 15px;
    font-weight: 600;
    margin: 4px 0;
  }
  .kanji-read {
    font-size: 13.5px;
    color: $fg;
  }
  .kanji-stats {
    display: flex;
    flex-wrap: wrap;
    gap: 6px;
    margin-top: 10px;
    padding-top: 8px;
    border-top: 1px solid $border;
  }
  .stat-chip {
    font-size: 12px;
    background: $bg;
    border: 1px solid $border;
    border-radius: 6px;
    padding: 2px 8px;
    color: $muted;
  }
  .stat-chip b { color: $fg; }
  .rev-card {
    display: block;
    background: $card;
    border: 1px solid $border;
    border-radius: 10px;
    padding: 10px 12px;
    margin-bottom: 8px;
    color: inherit;
  }
  .rev-expr { font-size: 18px; font-weight: 700; }
  .rev-read { font-size: 13px; color: $muted; margin-left: 6px; }
  .rev-prev { font-size: 13.5px; color: $muted; margin-top: 3px; }
  #tip-toast {
    position: fixed;
    left: 50%;
    bottom: 18px;
    transform: translateX(-50%);
    background: rgba(20,22,28,0.92);
    color: #fff;
    padding: 7px 14px;
    border-radius: 20px;
    font-size: 13px;
    max-width: 90%;
    text-align: center;
    opacity: 0;
    pointer-events: none;
    transition: opacity 0.2s;
    z-index: 999;
  }
  #tip-toast.show { opacity: 1; }
  $customCss
</style>
</head>
<body>
""".trimIndent()
    }

    private fun htmlFooter(): String = """
<div id="tip-toast"></div>
<script>
  var tipTimer;
  document.addEventListener('click', function(e) {
    var el = e.target.closest('[data-tip]');
    if (el) {
      var t = document.getElementById('tip-toast');
      t.textContent = el.getAttribute('data-tip');
      t.classList.add('show');
      clearTimeout(tipTimer);
      tipTimer = setTimeout(function(){ t.classList.remove('show'); }, 2200);
    }
  });
</script>
</body>
</html>
""".trimIndent()
}
