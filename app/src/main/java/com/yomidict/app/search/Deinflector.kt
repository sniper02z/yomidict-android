package com.yomidict.app.search

/**
 * Compact Japanese deinflector inspired by Yomitan's rule-based deinflector.
 * Maps conjugated surface forms (e.g. 食べさせられなかった, 美しくなかった) back to
 * dictionary forms together with required POS rule flags (v1, v5, vs, vk, adj-i).
 */
object Deinflector {
    const val R_NONE = 0
    const val R_V1 = 1 shl 0
    const val R_V5 = 1 shl 1
    const val R_VS = 1 shl 2
    const val R_VK = 1 shl 3
    const val R_VZ = 1 shl 4
    const val R_ADJ_I = 1 shl 5
    const val R_IRU = 1 shl 6
    const val R_ANY_VERB = R_V1 or R_V5 or R_VS or R_VK or R_VZ

    data class Rule(
        val kanaIn: String,
        val kanaOut: String,
        val rulesIn: Int,
        val rulesOut: Int,
        val reason: String
    )

    data class Candidate(
        val term: String,
        val rules: Int,
        val reasons: List<String>
    )

    fun parseRuleMask(rulesStr: String): Int {
        if (rulesStr.isBlank()) return R_NONE
        var mask = 0
        for (tok in rulesStr.split(' ')) {
            when (tok) {
                "v1" -> mask = mask or R_V1
                "v5" -> mask = mask or R_V5
                "vs" -> mask = mask or R_VS
                "vk" -> mask = mask or R_VK
                "vz" -> mask = mask or R_VZ
                "adj-i" -> mask = mask or R_ADJ_I
                "iru" -> mask = mask or R_IRU
            }
        }
        return mask
    }

    private val RULES: List<Rule> = listOf(
        // Polite / Masu forms (chained)
        Rule("ません", "ます", R_NONE, R_NONE, "вежл. отриц."),
        Rule("ました", "ます", R_NONE, R_NONE, "вежл. прош."),
        Rule("ませんでした", "ます", R_NONE, R_NONE, "вежл. прош. отриц."),
        Rule("ましょう", "ます", R_NONE, R_NONE, "вежл. приглаш."),
        Rule("まして", "ます", R_NONE, R_NONE, "вежл. -тэ"),
        Rule("ます", "る", R_NONE, R_V1, "вежл."),
        Rule("います", "う", R_NONE, R_V5, "вежл."),
        Rule("きます", "く", R_NONE, R_V5, "вежл."),
        Rule("ぎます", "ぐ", R_NONE, R_V5, "вежл."),
        Rule("します", "す", R_NONE, R_V5, "вежл."),
        Rule("ちます", "つ", R_NONE, R_V5, "вежл."),
        Rule("にます", "ぬ", R_NONE, R_V5, "вежл."),
        Rule("びます", "ぶ", R_NONE, R_V5, "вежл."),
        Rule("みます", "む", R_NONE, R_V5, "вежл."),
        Rule("ります", "る", R_NONE, R_V5, "вежл."),
        Rule("します", "する", R_NONE, R_VS, "вежл."),
        Rule("きます", "くる", R_NONE, R_VK, "вежл."),
        Rule("来ます", "来る", R_NONE, R_VK, "вежл."),

        // Progressive / -te iru / -teru / -te shimau / -chau
        Rule("ている", "て", R_V1, R_NONE, "длит."),
        Rule("てる", "て", R_V1, R_NONE, "длит. разг."),
        Rule("でいる", "で", R_V1, R_NONE, "длит."),
        Rule("でる", "で", R_V1, R_NONE, "длит. разг."),
        Rule("ておく", "て", R_V5, R_NONE, "заранее"),
        Rule("とく", "て", R_V5, R_NONE, "заранее разг."),
        Rule("てしまう", "て", R_V5, R_NONE, "заверш."),
        Rule("ちゃう", "て", R_V5, R_NONE, "заверш. разг."),
        Rule("じゃう", "で", R_V5, R_NONE, "заверш. разг."),
        Rule("てみる", "て", R_V1, R_NONE, "попробовать"),
        Rule("てくる", "て", R_VK, R_NONE, "-тэ куру"),
        Rule("ていく", "て", R_V5, R_NONE, "-тэ ику"),
        Rule("てください", "て", R_NONE, R_NONE, "просьба"),
        Rule("でください", "で", R_NONE, R_NONE, "просьба"),
        Rule("ても", "て", R_NONE, R_NONE, "уступ."),
        Rule("でも", "で", R_NONE, R_NONE, "уступ."),

        // Negative (-nai -> adj-i chain!)
        Rule("ない", "る", R_ADJ_I, R_V1, "отриц."),
        Rule("わない", "う", R_ADJ_I, R_V5, "отриц."),
        Rule("かない", "く", R_ADJ_I, R_V5, "отриц."),
        Rule("がない", "ぐ", R_ADJ_I, R_V5, "отриц."),
        Rule("さない", "す", R_ADJ_I, R_V5, "отриц."),
        Rule("たない", "つ", R_ADJ_I, R_V5, "отриц."),
        Rule("なない", "ぬ", R_ADJ_I, R_V5, "отриц."),
        Rule("ばない", "ぶ", R_ADJ_I, R_V5, "отриц."),
        Rule("まない", "む", R_ADJ_I, R_V5, "отриц."),
        Rule("らない", "る", R_ADJ_I, R_V5, "отриц."),
        Rule("しない", "する", R_ADJ_I, R_VS, "отриц."),
        Rule("こない", "くる", R_ADJ_I, R_VK, "отриц."),
        Rule("来ない", "来る", R_ADJ_I, R_VK, "отриц."),
        Rule("ず", "ない", R_NONE, R_ADJ_I, "отриц. кн."),
        Rule("ずに", "ない", R_NONE, R_ADJ_I, "не делая"),
        Rule("ぬ", "ない", R_NONE, R_ADJ_I, "отриц. уст."),
        Rule("ん", "ない", R_NONE, R_ADJ_I, "отриц. разг."),
        Rule("なきゃ", "ない", R_NONE, R_ADJ_I, "нужно разг."),
        Rule("なくちゃ", "ない", R_NONE, R_ADJ_I, "нужно разг."),
        Rule("なければ", "ない", R_NONE, R_ADJ_I, "если не"),

        // Desire (-tai -> adj-i chain)
        Rule("たい", "ます", R_ADJ_I, R_NONE, "желание"),
        Rule("すぎる", "ます", R_V1, R_NONE, "слишком"),
        Rule("やすい", "ます", R_ADJ_I, R_NONE, "легко"),
        Rule("にくい", "ます", R_ADJ_I, R_NONE, "трудно"),
        Rule("ながら", "ます", R_NONE, R_NONE, "одновременно"),
        Rule("なさい", "ます", R_NONE, R_NONE, "повел. вежл."),

        // Past (-ta / -da) & -te / -de & -tara / -tari
        Rule("たら", "た", R_NONE, R_NONE, "если"),
        Rule("だら", "だ", R_NONE, R_NONE, "если"),
        Rule("たり", "た", R_NONE, R_NONE, "перечисл."),
        Rule("だり", "だ", R_NONE, R_NONE, "перечисл."),
        Rule("た", "る", R_NONE, R_V1, "прош."),
        Rule("て", "る", R_NONE, R_V1, "-тэ"),
        Rule("った", "う", R_NONE, R_V5, "прош."),
        Rule("って", "う", R_NONE, R_V5, "-тэ"),
        Rule("った", "つ", R_NONE, R_V5, "прош."),
        Rule("って", "つ", R_NONE, R_V5, "-тэ"),
        Rule("った", "る", R_NONE, R_V5, "прош."),
        Rule("って", "る", R_NONE, R_V5, "-тэ"),
        Rule("いた", "く", R_NONE, R_V5, "прош."),
        Rule("いて", "く", R_NONE, R_V5, "-тэ"),
        Rule("いった", "いく", R_NONE, R_V5, "прош."),
        Rule("いって", "いく", R_NONE, R_V5, "-тэ"),
        Rule("行った", "行く", R_NONE, R_V5, "прош."),
        Rule("行って", "行く", R_NONE, R_V5, "-тэ"),
        Rule("いだ", "ぐ", R_NONE, R_V5, "прош."),
        Rule("いで", "ぐ", R_NONE, R_V5, "-тэ"),
        Rule("した", "す", R_NONE, R_V5, "прош."),
        Rule("して", "す", R_NONE, R_V5, "-тэ"),
        Rule("んだ", "ぬ", R_NONE, R_V5, "прош."),
        Rule("んで", "ぬ", R_NONE, R_V5, "-тэ"),
        Rule("んだ", "ぶ", R_NONE, R_V5, "прош."),
        Rule("んで", "ぶ", R_NONE, R_V5, "-тэ"),
        Rule("んだ", "む", R_NONE, R_V5, "прош."),
        Rule("んで", "む", R_NONE, R_V5, "-тэ"),
        Rule("した", "する", R_NONE, R_VS, "прош."),
        Rule("して", "する", R_NONE, R_VS, "-тэ"),
        Rule("きた", "くる", R_NONE, R_VK, "прош."),
        Rule("きて", "くる", R_NONE, R_VK, "-тэ"),
        Rule("来た", "来る", R_NONE, R_VK, "прош."),
        Rule("来て", "来る", R_NONE, R_VK, "-тэ"),

        // Passive / Potential / Causative (produce v1 chains!)
        Rule("られる", "る", R_V1, R_V1, "страд./потенц."),
        Rule("れる", "る", R_V1, R_V1, "потенц. разг."),
        Rule("させる", "る", R_V1, R_V1, "побуд."),
        Rule("せる", "る", R_V1, R_V1, "побуд."),
        Rule("われる", "う", R_V1, R_V5, "страд."),
        Rule("かれる", "く", R_V1, R_V5, "страд."),
        Rule("がれる", "ぐ", R_V1, R_V5, "страд."),
        Rule("される", "す", R_V1, R_V5, "страд."),
        Rule("たれる", "つ", R_V1, R_V5, "страд."),
        Rule("なれる", "ぬ", R_V1, R_V5, "страд."),
        Rule("ばれる", "ぶ", R_V1, R_V5, "страд."),
        Rule("まれる", "む", R_V1, R_V5, "страд."),
        Rule("られる", "る", R_V1, R_V5, "страд."),
        Rule("える", "う", R_V1, R_V5, "потенц."),
        Rule("ける", "く", R_V1, R_V5, "потенц."),
        Rule("げる", "ぐ", R_V1, R_V5, "потенц."),
        Rule("せる", "す", R_V1, R_V5, "потенц."),
        Rule("てる", "つ", R_V1, R_V5, "потенц."),
        Rule("ねる", "ぬ", R_V1, R_V5, "потенц."),
        Rule("べる", "ぶ", R_V1, R_V5, "потенц."),
        Rule("める", "む", R_V1, R_V5, "потенц."),
        Rule("れる", "る", R_V1, R_V5, "потенц."),
        Rule("わせる", "う", R_V1, R_V5, "побуд."),
        Rule("かせる", "く", R_V1, R_V5, "побуд."),
        Rule("がせる", "ぐ", R_V1, R_V5, "побуд."),
        Rule("させる", "す", R_V1, R_V5, "побуд."),
        Rule("たせる", "つ", R_V1, R_V5, "побуд."),
        Rule("なせる", "ぬ", R_V1, R_V5, "побуд."),
        Rule("ばせる", "ぶ", R_V1, R_V5, "побуд."),
        Rule("ませる", "む", R_V1, R_V5, "побуд."),
        Rule("らせる", "る", R_V1, R_V5, "побуд."),
        Rule("される", "する", R_V1, R_VS, "страд."),
        Rule("させる", "する", R_V1, R_VS, "побуд."),
        Rule("できる", "する", R_V1, R_VS, "потенц."),
        Rule("こられる", "くる", R_V1, R_VK, "страд./потенц."),
        Rule("来られる", "来る", R_V1, R_VK, "страд./потенц."),
        Rule("こさせる", "くる", R_V1, R_VK, "побуд."),
        Rule("来させる", "来る", R_V1, R_VK, "побуд."),

        // Conditional (-ba) & Volitional (-ou / -you) & Imperative
        Rule("れば", "る", R_NONE, R_V1, "условн."),
        Rule("えば", "う", R_NONE, R_V5, "условн."),
        Rule("けば", "く", R_NONE, R_V5, "условн."),
        Rule("げば", "ぐ", R_NONE, R_V5, "условн."),
        Rule("せば", "す", R_NONE, R_V5, "условн."),
        Rule("てば", "つ", R_NONE, R_V5, "условн."),
        Rule("ねば", "ぬ", R_NONE, R_V5, "условн."),
        Rule("べば", "ぶ", R_NONE, R_V5, "условн."),
        Rule("めば", "む", R_NONE, R_V5, "условн."),
        Rule("れば", "る", R_NONE, R_V5, "условн."),
        Rule("すれば", "する", R_NONE, R_VS, "условн."),
        Rule("くれば", "くる", R_NONE, R_VK, "условн."),
        Rule("来れば", "来る", R_NONE, R_VK, "условн."),
        Rule("よう", "る", R_NONE, R_V1, "волеизъяв."),
        Rule("おう", "う", R_NONE, R_V5, "волеизъяв."),
        Rule("こう", "く", R_NONE, R_V5, "волеизъяв."),
        Rule("ごう", "ぐ", R_NONE, R_V5, "волеизъяв."),
        Rule("そう", "す", R_NONE, R_V5, "волеизъяв."),
        Rule("とう", "つ", R_NONE, R_V5, "волеизъяв."),
        Rule("のう", "ぬ", R_NONE, R_V5, "волеизъяв."),
        Rule("ぼう", "ぶ", R_NONE, R_V5, "волеизъяв."),
        Rule("もう", "む", R_NONE, R_V5, "волеизъяв."),
        Rule("ろう", "る", R_NONE, R_V5, "волеизъяв."),
        Rule("しよう", "する", R_NONE, R_VS, "волеизъяв."),
        Rule("こよう", "くる", R_NONE, R_VK, "волеизъяв."),
        Rule("来よう", "来る", R_NONE, R_VK, "волеизъяв."),
        Rule("ろ", "る", R_NONE, R_V1, "повел."),
        Rule("よ", "る", R_NONE, R_V1, "повел."),
        Rule("しろ", "する", R_NONE, R_VS, "повел."),
        Rule("せよ", "する", R_NONE, R_VS, "повел."),
        Rule("こい", "くる", R_NONE, R_VK, "повел."),
        Rule("来い", "来る", R_NONE, R_VK, "повел."),

        // i-adjectives
        Rule("く", "い", R_NONE, R_ADJ_I, "нареч."),
        Rule("くて", "い", R_NONE, R_ADJ_I, "-тэ"),
        Rule("かった", "い", R_NONE, R_ADJ_I, "прош."),
        Rule("かったら", "い", R_NONE, R_ADJ_I, "если"),
        Rule("かったり", "い", R_NONE, R_ADJ_I, "перечисл."),
        Rule("くない", "い", R_ADJ_I, R_ADJ_I, "отриц."),
        Rule("ければ", "い", R_NONE, R_ADJ_I, "условн."),
        Rule("さ", "い", R_NONE, R_ADJ_I, "сущ."),
        Rule("そう", "い", R_NONE, R_ADJ_I, "кажется"),
        Rule("すぎる", "い", R_V1, R_ADJ_I, "слишком"),

        // Copula (です / だ) so でした / だった / ではない never split into で + し + た
        Rule("でした", "です", R_NONE, R_NONE, "прош. вежл."),
        Rule("でしょう", "です", R_NONE, R_NONE, "вероятно вежл."),
        Rule("ではありません", "です", R_NONE, R_NONE, "отриц. вежл."),
        Rule("じゃありません", "です", R_NONE, R_NONE, "отриц. вежл."),
        Rule("ではありませんでした", "です", R_NONE, R_NONE, "прош. отриц. вежл."),
        Rule("じゃありませんでした", "です", R_NONE, R_NONE, "прош. отриц. вежл."),
        Rule("だった", "だ", R_NONE, R_NONE, "прош."),
        Rule("だろう", "だ", R_NONE, R_NONE, "вероятно"),
        Rule("じゃない", "だ", R_ADJ_I, R_NONE, "отриц. разг."),
        Rule("ではない", "だ", R_ADJ_I, R_NONE, "отриц."),
        Rule("じゃなかった", "だ", R_NONE, R_NONE, "прош. отриц. разг."),
        Rule("ではなかった", "だ", R_NONE, R_NONE, "прош. отриц.")
    )

    fun deinflect(source: String): List<Candidate> {
        val results = ArrayList<Candidate>()
        results.add(Candidate(source, R_NONE, emptyList()))
        val seen = HashSet<String>()
        seen.add("$source|0")

        var i = 0
        while (i < results.size && results.size < 80) {
            val cur = results[i]
            i++
            if (cur.reasons.size >= 5) continue
            for (rule in RULES) {
                if (cur.rules != R_NONE && (cur.rules and rule.rulesIn) == 0) continue
                val allowExact = rule.kanaOut == "です" || rule.kanaOut == "だ"
                if (allowExact) {
                    if (cur.term != rule.kanaIn) continue
                } else {
                    if (cur.term.length <= rule.kanaIn.length) continue
                    if (!cur.term.endsWith(rule.kanaIn)) continue
                }
                val nextTerm = if (allowExact) rule.kanaOut else cur.term.dropLast(rule.kanaIn.length) + rule.kanaOut
                val key = "$nextTerm|${rule.rulesOut}"
                if (seen.add(key)) {
                    results.add(Candidate(nextTerm, rule.rulesOut, listOf(rule.reason) + cur.reasons))
                }
            }
        }
        return results
    }
}
