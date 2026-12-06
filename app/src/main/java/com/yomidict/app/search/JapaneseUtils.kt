package com.yomidict.app.search

object JapaneseUtils {
    fun isKanji(c: Char): Boolean {
        val o = c.code
        return (o in 0x4E00..0x9FFF) || (o in 0x3400..0x4DBF) || (o in 0xF900..0xFAFF)
    }

    fun isHiragana(c: Char): Boolean = c in '\u3041'..'\u3096'
    fun isKatakana(c: Char): Boolean = c in '\u30A1'..'\u30FA'
    fun isKana(c: Char): Boolean = isHiragana(c) || isKatakana(c) || c == 'ー'
    fun isJapanese(s: String): Boolean = s.any { isKanji(it) || isKana(it) }
    fun isCyrillic(s: String): Boolean = s.any { it in '\u0400'..'\u04FF' }
    fun isAsciiLetters(s: String): Boolean = s.isNotEmpty() && s.all { it in 'a'..'z' || it in 'A'..'Z' || it in " '-" }

    fun katakanaToHiragana(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) {
            if (c in '\u30A1'..'\u30F6') {
                sb.append((c.code - 0x60).toChar())
            } else {
                sb.append(c)
            }
        }
        return sb.toString()
    }

    fun extractKanji(s: String): List<String> =
        s.filter { isKanji(it) }.map { it.toString() }.distinct()

    private val ROMAJI_MAP = linkedMapOf(
        "kya" to "きゃ", "kyu" to "きゅ", "kyo" to "きょ",
        "sha" to "しゃ", "shu" to "しゅ", "sho" to "しょ",
        "sya" to "しゃ", "syu" to "しゅ", "syo" to "しょ",
        "cha" to "ちゃ", "chu" to "ちゅ", "cho" to "ちょ",
        "tya" to "ちゃ", "tyu" to "ちゅ", "tyo" to "ちょ",
        "nya" to "にゃ", "nyu" to "にゅ", "nyo" to "にょ",
        "hya" to "ひゃ", "hyu" to "ひゅ", "hyo" to "ひょ",
        "mya" to "みゃ", "myu" to "みゅ", "myo" to "みょ",
        "rya" to "りゃ", "ryu" to "りゅ", "ryo" to "りょ",
        "gya" to "ぎゃ", "gyu" to "ぎゅ", "gyo" to "ぎょ",
        "ja" to "じゃ", "ju" to "じゅ", "jo" to "じょ",
        "jya" to "じゃ", "jyu" to "じゅ", "jyo" to "じょ",
        "bya" to "びゃ", "byu" to "びゅ", "byo" to "びょ",
        "pya" to "ぴゃ", "pyu" to "ぴゅ", "pyo" to "ぴょ",
        "shi" to "し", "chi" to "ち", "tsu" to "つ", "fu" to "ふ",
        "ka" to "か", "ki" to "き", "ku" to "く", "ke" to "け", "ko" to "こ",
        "sa" to "さ", "si" to "し", "su" to "す", "se" to "せ", "so" to "そ",
        "ta" to "た", "ti" to "ち", "tu" to "つ", "te" to "て", "to" to "と",
        "na" to "な", "ni" to "に", "nu" to "ぬ", "ne" to "ね", "no" to "の",
        "ha" to "は", "hi" to "ひ", "hu" to "ふ", "he" to "へ", "ho" to "ほ",
        "ma" to "ま", "mi" to "み", "mu" to "む", "me" to "め", "mo" to "も",
        "ya" to "や", "yu" to "ゆ", "yo" to "よ",
        "ra" to "ら", "ri" to "り", "ru" to "る", "re" to "れ", "ro" to "ろ",
        "wa" to "わ", "wo" to "を",
        "ga" to "が", "gi" to "ぎ", "gu" to "ぐ", "ge" to "げ", "go" to "ご",
        "za" to "ざ", "zi" to "じ", "ji" to "じ", "zu" to "ず", "ze" to "ぜ", "zo" to "ぞ",
        "da" to "だ", "di" to "ぢ", "du" to "づ", "de" to "で", "do" to "ど",
        "ba" to "ば", "bi" to "び", "bu" to "ぶ", "be" to "べ", "bo" to "ぼ",
        "pa" to "ぱ", "pi" to "ぴ", "pu" to "ぷ", "pe" to "ぺ", "po" to "ぽ",
        "a" to "あ", "i" to "い", "u" to "う", "e" to "え", "o" to "お",
        "n'" to "ん", "nn" to "ん"
    )

    /** Best-effort Romaji -> Hiragana conversion; returns null if unconvertible. */
    fun romajiToHiragana(input: String): String? {
        val s = input.lowercase().trim()
        if (s.isEmpty() || !s.all { it in 'a'..'z' || it == '\'' || it == '-' }) return null
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '-') {
                sb.append('ー')
                i++
                continue
            }
            // Double consonant -> っ (except n)
            if (i + 1 < s.length && c == s[i + 1] && c !in "aeioun'") {
                sb.append('っ')
                i++
                continue
            }
            var matched = false
            for (len in 3 downTo 1) {
                if (i + len <= s.length) {
                    val sub = s.substring(i, i + len)
                    val hira = ROMAJI_MAP[sub]
                    if (hira != null) {
                        sb.append(hira)
                        i += len
                        matched = true
                        break
                    }
                }
            }
            if (!matched) {
                if (c == 'n') {
                    sb.append('ん')
                    i++
                } else {
                    return null
                }
            }
        }
        return sb.toString()
    }
}
