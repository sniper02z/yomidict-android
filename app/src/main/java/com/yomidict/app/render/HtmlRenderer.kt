package com.yomidict.app.render

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.yomidict.app.db.KanjiRow
import com.yomidict.app.db.TermMetaRow
import com.yomidict.app.search.JapaneseUtils
import com.yomidict.app.search.LookupResult
import com.yomidict.app.search.MatchedTerm
import java.net.URLEncoder

object HtmlRenderer {

    private val ALLOWED_TAGS = setOf(
        "span", "div", "ol", "ul", "li", "details", "summary",
        "ruby", "rt", "rp", "table", "thead", "tbody", "tfoot", "tr", "td", "th",
        "br", "a"
    )

    fun renderLookup(result: LookupResult, darkMode: Boolean, showKanjiSection: Boolean = true): String {
        val sb = StringBuilder(4096)
        sb.append(htmlHeader(darkMode))

        if (result.query.isEmpty()) {
            sb.append("""<div class="empty">Введите японское слово, чтение, ромадзи или русское слово для поиска.</div>""")
            sb.append(htmlFooter())
            return sb.toString()
        }

        // Reverse search results (Russian/English -> Japanese)
        if (result.reverseMatches.isNotEmpty() && result.matchedTerms.isEmpty()) {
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

        if (result.matchedTerms.isEmpty() && result.kanjiRows.isEmpty()) {
            sb.append("""<div class="empty">Ничего не найдено по запросу «${esc(result.query)}».</div>""")
            sb.append(htmlFooter())
            return sb.toString()
        }

        // Group matched terms by (expression, reading) preserving best-match order
        val groups = LinkedHashMap<Pair<String, String>, MutableList<MatchedTerm>>()
        for (mt in result.matchedTerms) {
            val key = mt.row.expression to mt.row.reading
            groups.getOrPut(key) { mutableListOf() }.add(mt)
        }

        for ((pair, items) in groups) {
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

            // Frequency badges from term_meta
            val metas = result.metaByExpr[expr].orEmpty()
            if (metas.isNotEmpty()) {
                sb.append("""<div class="meta-row">""")
                renderMetaBadges(sb, metas)
                sb.append("</div>")
            }
            sb.append("</div>")

            // Deinflection badge
            if (first.reasons.isNotEmpty()) {
                val chain = first.reasons.joinToString(" ← ")
                sb.append("""<div class="deinflect">${esc(first.matchedSource)} → ${esc(chain)}</div>""")
            }

            // Dictionary definitions inside this headword card
            for (mt in items) {
                sb.append("""<div class="dict-block">""")
                sb.append("""<span class="dict-badge">${esc(mt.row.dictTitle)}</span>""")
                sb.append("""<div class="gloss-body">""")
                renderGlossArray(sb, mt.row.glossJson)
                sb.append("</div></div>")
            }
            sb.append("</div>")
        }

        // Kanji breakdown section
        if (showKanjiSection && result.kanjiRows.isNotEmpty()) {
            sb.append("""<div class="section-title">Кандзи (${result.kanjiRows.size})</div>""")
            for (kr in result.kanjiRows) {
                renderKanjiCard(sb, kr)
            }
        }

        sb.append(htmlFooter())
        return sb.toString()
    }

    fun renderKanjiOnly(kanjiRows: List<KanjiRow>, charQuery: String, darkMode: Boolean): String {
        val sb = StringBuilder(2048)
        sb.append(htmlHeader(darkMode))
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

    private fun htmlHeader(dark: Boolean): String {
        val bg = if (dark) "#121316" else "#F6F7FA"
        val card = if (dark) "#1C1E24" else "#FFFFFF"
        val fg = if (dark) "#E8EAF0" else "#1A1C22"
        val muted = if (dark) "#9AA0AE" else "#646B7A"
        val border = if (dark) "#2C303A" else "#E3E6EE"
        val link = if (dark) "#6EA8FE" else "#1D5FD1"
        val badgeBg = if (dark) "#2B3A55" else "#E6EEF9"
        val badgeFg = if (dark) "#9EC5FE" else "#1F4E8C"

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
