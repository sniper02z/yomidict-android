package com.yomidict.app.search

import com.yomidict.app.db.DictDbHelper
import com.yomidict.app.db.DictInfo
import com.yomidict.app.db.KanjiRow
import com.yomidict.app.db.SuggestionItem
import com.yomidict.app.db.TermMetaRow
import com.yomidict.app.db.TermRow

data class MatchedTerm(
    val row: TermRow,
    val matchedSource: String,
    val reasons: List<String>
)

data class SentenceToken(
    val surface: String,
    val startIndex: Int,
    val matches: List<MatchedTerm>,
    val isParticle: Boolean
)

data class LookupResult(
    val query: String,
    val matchedTerms: List<MatchedTerm>,
    val kanjiRows: List<KanjiRow>,
    val metaByExpr: Map<String, List<TermMetaRow>>,
    val reverseMatches: List<SuggestionItem> = emptyList(),
    val dictPriorities: Map<Long, Int> = emptyMap(),
    val customCss: String = "",
    val sentenceTokens: List<SentenceToken> = emptyList(),
    val grammarMatches: List<MatchedTerm> = emptyList(),
    val showSentenceOverview: Boolean = false
)

class LookupEngine(private val db: DictDbHelper) {

    companion object {
        private val SKIP_CHARS = " \t\n\r　、。，．！？「」『』（）()［］[]【】〈〉《》・…―ー-—:;,.!?\"'".toSet()
        private val COMMON_PARTICLES = setOf(
            "は", "が", "を", "に", "へ", "で", "と", "も", "の", "や", "か", "よ", "ね", "わ", "さ", "ぞ", "ぜ", "な",
            "から", "まで", "より", "だけ", "しか", "ほど", "くらい", "ぐらい", "など", "ので", "のに", "けど", "けれど",
            "けれども", "ても", "でも", "ながら", "ばかり", "つつ", "って", "とは", "には", "では", "へと", "かも"
        )
        private val GRAMMAR_DICT_HINT = Regex("naminori|grammar|dojg|bunpro|文法|文型|граммат", RegexOption.IGNORE_CASE)
    }

    private fun isGrammarLikeDict(d: DictInfo): Boolean =
        GRAMMAR_DICT_HINT.containsMatchIn(d.title) ||
            GRAMMAR_DICT_HINT.containsMatchIn(d.description) ||
            (d.termCount in 1..15000 && d.kanjiCount == 0 && !d.hasMeta)

    /**
     * Looks up either a single word/prefix OR, when [allowSentenceAnalysis] is true and the input
     * is a multi-word Japanese sentence, segments the entire sentence into words, particles,
     * and grammar patterns (including dictionaries like Naminori).
     */
    fun lookup(rawQuery: String, allowSentenceAnalysis: Boolean = true): LookupResult {
        val query = rawQuery.trim()
        if (query.isEmpty()) return LookupResult("", emptyList(), emptyList(), emptyMap())

        val dicts = db.getDictionaries().filter { it.enabled }
        val enabledIds = dicts.map { it.id }
        if (enabledIds.isEmpty()) return LookupResult(query, emptyList(), emptyList(), emptyMap())

        val dictPrio = dicts.associate { it.id to it.priority }
        val customCss = dicts.mapNotNull { it.stylesCss.takeIf { css -> css.isNotBlank() } }.joinToString("\n")

        // Reverse search if Cyrillic
        if (JapaneseUtils.isCyrillic(query)) {
            val rev = db.findReverseFts(query, enabledIds, 50)
            return LookupResult(
                query = query,
                matchedTerms = emptyList(),
                kanjiRows = emptyList(),
                metaByExpr = emptyMap(),
                reverseMatches = rev,
                dictPriorities = dictPrio,
                customCss = customCss
            )
        }

        // Convert Romaji if pure ASCII letters
        val effectiveQuery = if (JapaneseUtils.isAsciiLetters(query)) {
            JapaneseUtils.romajiToHiragana(query) ?: query
        } else {
            query
        }

        val sorted = lookupAtPrefix(effectiveQuery, enabledIds, dictPrio, maxScan = 18)

        // Check if this is a multi-token Japanese sentence (longer than the best single match)
        val bestMatchLen = sorted.firstOrNull()?.matchedSource?.length ?: 0
        val cleanJpLen = effectiveQuery.count { it !in SKIP_CHARS }
        val shouldSegment = allowSentenceAnalysis &&
            JapaneseUtils.isJapanese(effectiveQuery) &&
            cleanJpLen >= 3 &&
            (bestMatchLen < cleanJpLen || effectiveQuery.any { it in "、。！？「」『』 \u3000" })

        val tokens = if (shouldSegment) {
            segmentSentence(effectiveQuery, enabledIds, dictPrio)
        } else {
            emptyList()
        }

        // Scan grammar patterns across the entire query/sentence (especially for Naminori / DOJG / grammar dicts)
        val grammarDictIds = dicts.filter { isGrammarLikeDict(it) }.map { it.id }
        val grammarHits = findGrammarMatches(effectiveQuery, sorted, tokens, grammarDictIds, enabledIds, dictPrio)

        val kanjiList = JapaneseUtils.extractKanji(effectiveQuery.take(20))
        val kanjiRows = db.findKanji(kanjiList, enabledIds)
        val exprs = (sorted.map { it.row.expression } + tokens.flatMap { t -> t.matches.take(2).map { it.row.expression } })
            .distinct().take(40)
        val meta = db.findTermMeta(exprs, enabledIds)

        val reverse = if (sorted.isEmpty() && tokens.isEmpty() && JapaneseUtils.isAsciiLetters(query)) {
            db.findReverseFts(query, enabledIds, 40)
        } else {
            emptyList()
        }

        val isMultiTokenSentence = tokens.size >= 2
        return LookupResult(
            query = query,
            matchedTerms = sorted,
            kanjiRows = kanjiRows,
            metaByExpr = meta,
            reverseMatches = reverse,
            dictPriorities = dictPrio,
            customCss = customCss,
            sentenceTokens = tokens,
            grammarMatches = grammarHits,
            showSentenceOverview = isMultiTokenSentence
        )
    }

    private fun isParticleGloss(row: TermRow): Boolean {
        val g = row.glossJson
        return g.contains("\"част.\"") ||
            g.contains("частиц", ignoreCase = true) ||
            g.contains("\"союз\"") ||
            g.contains("послелог", ignoreCase = true) ||
            row.defTags.contains("prt")
    }

    private fun lookupAtPrefix(
        text: String,
        enabledIds: List<Long>,
        dictPrio: Map<Long, Int>,
        maxScan: Int = 14,
        perDictLimit: Int = 15,
        maxResults: Int = 45
    ): List<MatchedTerm> {
        val scanLen = minOf(text.length, maxScan)
        val candMap = LinkedHashMap<String, MutableList<Pair<String, Deinflector.Candidate>>>()
        val allTermsToQuery = LinkedHashSet<String>()

        for (len in scanLen downTo 1) {
            val sub = text.substring(0, len)
            if (sub.any { it in SKIP_CHARS }) continue
            val subHira = JapaneseUtils.katakanaToHiragana(sub)
            val deinflected = Deinflector.deinflect(sub)
            for (c in deinflected) {
                allTermsToQuery.add(c.term)
                val h = JapaneseUtils.katakanaToHiragana(c.term)
                allTermsToQuery.add(h)
                candMap.getOrPut(c.term) { mutableListOf() }.add(sub to c)
                if (h != c.term) {
                    candMap.getOrPut(h) { mutableListOf() }.add(sub to c)
                }
            }
            if (subHira != sub) {
                for (c in Deinflector.deinflect(subHira)) {
                    allTermsToQuery.add(c.term)
                    candMap.getOrPut(c.term) { mutableListOf() }.add(sub to c)
                }
            }
        }

        if (allTermsToQuery.isEmpty()) return emptyList()
        val rawRows = db.findTermsExact(allTermsToQuery, enabledIds, perDictLimit = perDictLimit)
        val matched = ArrayList<MatchedTerm>()
        val seenRowIds = HashSet<Long>()

        for (row in rawRows) {
            if (!seenRowIds.add(row.id)) continue
            val rowRuleMask = Deinflector.parseRuleMask(row.rules)
            val cleanExpr = row.expression.trim('～', '〜', '~', '…', '・', ' ')
            val cleanRead = JapaneseUtils.katakanaToHiragana(
                row.reading.ifEmpty { cleanExpr }.trim('～', '〜', '~', '…', '・', ' ')
            )
            val hits = (candMap[row.expression].orEmpty() + candMap[cleanExpr].orEmpty() + candMap[cleanRead].orEmpty())
                .filter { (_, cand) ->
                    cand.rules == Deinflector.R_NONE || (rowRuleMask and cand.rules) != 0
                }
            if (hits.isEmpty()) continue
            val best = hits.maxByOrNull { it.first.length }!!
            matched.add(MatchedTerm(row, best.first, best.second.reasons))
        }

        return matched.sortedWith(
            compareByDescending<MatchedTerm> { it.matchedSource.length }
                .thenBy { dictPrio[it.row.dictId] ?: 999 }
                .thenByDescending { it.row.score }
                .thenBy { it.reasons.size }
        ).take(maxResults)
    }

    /**
     * Greedy longest-match Japanese sentence segmenter.
     * Covers every content word, conjugated verb/adjective, AND particle in order.
     */
    private fun segmentSentence(
        sentence: String,
        enabledIds: List<Long>,
        dictPrio: Map<Long, Int>
    ): List<SentenceToken> {
        val tokens = ArrayList<SentenceToken>()
        val n = minOf(sentence.length, 160)
        var pos = 0
        while (pos < n) {
            if (sentence[pos] in SKIP_CHARS) {
                pos++
                continue
            }
            val rest = sentence.substring(pos, n)
            val hits = lookupAtPrefix(rest, enabledIds, dictPrio, maxScan = 12, perDictLimit = 8, maxResults = 24)
            if (hits.isNotEmpty()) {
                val bestLen = hits.first().matchedSource.length
                val surf = rest.substring(0, bestLen)
                val isPrt = surf in COMMON_PARTICLES
                val rawMatches = hits.filter { it.matchedSource.length == bestLen }
                val topMatches = if (isPrt) {
                    // For grammatical particles (は, が, を, に, で, の...), prefer exact kana particle
                    // entries over kanji homophones like 歯/葉/野/荷!
                    val kanaExact = rawMatches.filter { mt ->
                        val clean = mt.row.expression.trim('～', '〜', '~', '…', '・', ' ')
                        clean == surf
                    }
                    val pool = kanaExact.ifEmpty { rawMatches }
                    pool.sortedWith(
                        compareByDescending<MatchedTerm> { isParticleGloss(it.row) }
                            .thenBy { dictPrio[it.row.dictId] ?: 999 }
                            .thenByDescending { it.row.score }
                    ).take(8)
                } else {
                    rawMatches.take(8)
                }
                tokens.add(SentenceToken(surf, pos, topMatches, isPrt))
                pos += bestLen
            } else {
                // Keep unrecognized char (or contiguous ASCII/number chunk)
                var end = pos + 1
                if (sentence[pos].code < 128) {
                    while (end < n && sentence[end].code < 128 && sentence[end] !in SKIP_CHARS) end++
                }
                tokens.add(SentenceToken(sentence.substring(pos, end), pos, emptyList(), false))
                pos = end
            }
        }
        return tokens
    }

    /**
     * Scans multi-char grammar patterns at actual token boundaries and inside conjugated verb suffixes.
     * Never slices arbitrary 1-character substrings out of words (e.g., never extracts で from です).
     */
    private fun findGrammarMatches(
        text: String,
        prefixMatches: List<MatchedTerm>,
        tokens: List<SentenceToken>,
        grammarDictIds: List<Long>,
        allEnabledIds: List<Long>,
        dictPrio: Map<Long, Int>
    ): List<MatchedTerm> {
        val candidates = LinkedHashSet<String>()

        // 1. Conjugated suffixes (length >= 2) inside deinflected verbs/adjectives
        fun addSuffixes(surface: String, baseLen: Int) {
            val start = maxOf(1, baseLen - 1)
            for (i in start until surface.length) {
                val suf = surface.substring(i)
                if (suf.length in 2..10 && suf.all { JapaneseUtils.isKana(it) }) {
                    candidates.add(suf)
                    candidates.add(JapaneseUtils.katakanaToHiragana(suf))
                }
            }
        }

        for (m in prefixMatches.take(6)) {
            if (m.reasons.isNotEmpty()) addSuffixes(m.matchedSource, m.row.expression.length)
        }
        for (tok in tokens) {
            val first = tok.matches.firstOrNull()
            if (first != null && first.reasons.isNotEmpty()) {
                addSuffixes(tok.surface, first.row.expression.length)
            }
        }

        // 2. Scan multi-token / token-boundary spans (length 2..10) starting ONLY at real token boundaries
        //    so substrings inside words like です/日本/もの never trigger phantom matches!
        val boundaryStarts = if (tokens.isNotEmpty()) {
            tokens.map { it.startIndex }.distinct()
        } else {
            listOf(0)
        }
        val scanLen = minOf(text.length, 160)
        if (grammarDictIds.isNotEmpty()) {
            for (startIdx in boundaryStarts) {
                val maxL = minOf(10, scanLen - startIdx)
                for (l in maxL downTo 2) {
                    val sub = text.substring(startIdx, startIdx + l)
                    if (sub.any { it in SKIP_CHARS }) continue
                    candidates.add(sub)
                    val h = JapaneseUtils.katakanaToHiragana(sub)
                    if (h != sub) candidates.add(h)
                }
            }
        } else {
            val commonGrammar = setOf(
                "ている", "てしまう", "ておく", "てみる", "てくる", "ていく", "てください", "てはいけない",
                "なければならない", "なければ", "なくてもいい", "かもしれない", "ことができる", "ことにする",
                "ことになる", "ようにする", "ようになる", "わけにはいかない", "ずにはいられない", "つつある",
                "ばかり", "ながら", "らしい", "ようだ", "そうだ", "はずだ", "わけだ", "つもり", "すぎる"
            )
            for (startIdx in boundaryStarts) {
                val rest = text.substring(startIdx, scanLen)
                for (g in commonGrammar) {
                    if (rest.startsWith(g)) candidates.add(g)
                }
            }
            // Also check suffixes already added against commonGrammar
            candidates.retainAll { it in commonGrammar || it.length >= 2 }
        }

        if (candidates.isEmpty()) return emptyList()
        val targetDicts = if (grammarDictIds.isNotEmpty()) grammarDictIds else allEnabledIds
        val rows = db.findTermsExact(candidates, targetDicts, perDictLimit = 6)

        // Exclude plain 1-char particles (already in dedicated Particles section) and already-shown exact word IDs
        val shownWordIds = tokens.flatMap { it.matches.map { m -> m.row.id } }.toHashSet()
        val out = ArrayList<MatchedTerm>()
        val seen = HashSet<Long>()
        for (row in rows) {
            if (!seen.add(row.id)) continue
            val cleanExpr = row.expression.trim('～', '〜', '~', '…', '・', ' ')
            val cleanRead = JapaneseUtils.katakanaToHiragana(row.reading.ifEmpty { cleanExpr }.trim('～', '〜', '~', '…', '・', ' '))
            val matched = when {
                cleanExpr.length >= 2 && cleanExpr in candidates -> cleanExpr
                cleanRead.length >= 2 && cleanRead in candidates -> cleanRead
                else -> continue
            }
            if (row.id in shownWordIds && row.dictId !in grammarDictIds) continue
            out.add(MatchedTerm(row, matched, emptyList()))
        }

        return out.sortedWith(
            compareBy<MatchedTerm> { dictPrio[it.row.dictId] ?: 999 }
                .thenByDescending { it.matchedSource.length }
                .thenByDescending { it.row.score }
        ).take(25)
    }

    fun suggest(rawQuery: String): List<SuggestionItem> {
        val query = rawQuery.trim()
        if (query.isEmpty()) return emptyList()
        val enabledIds = db.getDictionaries().filter { it.enabled }.map { it.id }
        if (enabledIds.isEmpty()) return emptyList()

        if (JapaneseUtils.isCyrillic(query)) {
            return db.findReverseFts(query, enabledIds, 25)
        }
        val eff = if (JapaneseUtils.isAsciiLetters(query)) {
            JapaneseUtils.romajiToHiragana(query) ?: return db.findReverseFts(query, enabledIds, 25)
        } else {
            query
        }
        val hira = JapaneseUtils.katakanaToHiragana(eff)
        return db.findPrefixSuggestions(eff, hira, enabledIds, 25)
    }
}
