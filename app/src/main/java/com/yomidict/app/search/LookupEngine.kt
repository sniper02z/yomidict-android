package com.yomidict.app.search

import com.yomidict.app.db.DictDbHelper
import com.yomidict.app.db.KanjiRow
import com.yomidict.app.db.SuggestionItem
import com.yomidict.app.db.TermMetaRow
import com.yomidict.app.db.TermRow

data class MatchedTerm(
    val row: TermRow,
    val matchedSource: String,
    val reasons: List<String>
)

data class LookupResult(
    val query: String,
    val matchedTerms: List<MatchedTerm>,
    val kanjiRows: List<KanjiRow>,
    val metaByExpr: Map<String, List<TermMetaRow>>,
    val reverseMatches: List<SuggestionItem> = emptyList()
)

class LookupEngine(private val db: DictDbHelper) {

    fun lookup(rawQuery: String): LookupResult {
        val query = rawQuery.trim()
        if (query.isEmpty()) return LookupResult("", emptyList(), emptyList(), emptyMap())

        val dicts = db.getDictionaries().filter { it.enabled }
        val enabledIds = dicts.map { it.id }
        if (enabledIds.isEmpty()) return LookupResult(query, emptyList(), emptyList(), emptyMap())

        val dictPrio = dicts.associate { it.id to it.priority }

        // Reverse search if Cyrillic
        if (JapaneseUtils.isCyrillic(query)) {
            val rev = db.findReverseFts(query, enabledIds, 50)
            return LookupResult(query, emptyList(), emptyList(), emptyMap(), reverseMatches = rev)
        }

        // Convert Romaji if pure ASCII letters
        val effectiveQuery = if (JapaneseUtils.isAsciiLetters(query)) {
            JapaneseUtils.romajiToHiragana(query) ?: query
        } else {
            query
        }

        val maxScan = minOf(effectiveQuery.length, 18)
        val candMap = LinkedHashMap<String, MutableList<Pair<String, Deinflector.Candidate>>>()
        val allTermsToQuery = LinkedHashSet<String>()

        for (len in maxScan downTo 1) {
            val sub = effectiveQuery.substring(0, len)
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

        val rawRows = db.findTermsExact(allTermsToQuery, enabledIds)
        val matched = ArrayList<MatchedTerm>()
        val seenRowIds = HashSet<Long>()

        for (row in rawRows) {
            if (!seenRowIds.add(row.id)) continue
            val rowRuleMask = Deinflector.parseRuleMask(row.rules)
            val readHira = JapaneseUtils.katakanaToHiragana(row.reading.ifEmpty { row.expression })
            val hits = (candMap[row.expression].orEmpty() + candMap[readHira].orEmpty())
                .filter { (_, cand) ->
                    cand.rules == Deinflector.R_NONE || (rowRuleMask and cand.rules) != 0
                }
            if (hits.isEmpty()) continue
            val best = hits.maxByOrNull { it.first.length }!!
            matched.add(MatchedTerm(row, best.first, best.second.reasons))
        }

        // Sort: longest matched prefix first, then dictionary priority, then score
        val sorted = matched.sortedWith(
            compareByDescending<MatchedTerm> { it.matchedSource.length }
                .thenBy { dictPrio[it.row.dictId] ?: 999 }
                .thenByDescending { it.row.score }
                .thenBy { it.reasons.size }
        ).take(45)

        val kanjiList = JapaneseUtils.extractKanji(effectiveQuery.take(12))
        val kanjiRows = db.findKanji(kanjiList, enabledIds)
        val exprs = sorted.map { it.row.expression }.distinct().take(30)
        val meta = db.findTermMeta(exprs, enabledIds)

        // If pure Latin didn't match as romaji, try reverse FTS as English
        val reverse = if (sorted.isEmpty() && JapaneseUtils.isAsciiLetters(query)) {
            db.findReverseFts(query, enabledIds, 40)
        } else {
            emptyList()
        }

        return LookupResult(query, sorted, kanjiRows, meta, reverse)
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
