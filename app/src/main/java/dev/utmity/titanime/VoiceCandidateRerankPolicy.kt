package dev.utmity.titanime

/**
 * Deterministic, explainable re-ranking of speech-recognition hypotheses
 * against the already-committed text before the cursor.
 *
 * No model and no network: the recognizer's own order is a prior
 * ([RANK_PENALTY] per step down the list) that context signals must
 * overcome, so a clear context mismatch can promote a lower hypothesis
 * while weak signals never shuffle the list. The context is only read
 * here, on device; it is never sent to the recognition service.
 */
internal object VoiceCandidateRerankPolicy {
    private const val RANK_PENALTY = 6

    // Multi-character particles/connectives, longest first for suffix checks.
    private val LONG_PARTICLES = listOf(
        "くらい", "から", "まで", "より", "だけ", "しか", "ほど", "など",
        "って", "けど", "のに", "ので"
    )
    private val CONNECTIVES = listOf("けど", "のに", "ので", "から", "って")
    // Particles that can also open a hypothesis as a duplicated particle.
    // しか / だけ / ほど / くらい are excluded: しかし and friends are
    // ordinary word openings, not particles.
    private val HEAD_PARTICLES = listOf("から", "まで", "より", "など", "って", "けど", "のに", "ので")
    private const val SINGLE_PARTICLES = "はがをにへとでのもや"
    private val CONJUNCTIONS = listOf(
        "しかし", "そして", "でも", "だから", "ところで", "例えば", "たとえば",
        "また", "なお", "一方", "つまり"
    )
    private const val COUNTERS = "円人個本枚台回年月日時分秒歳つ階軒匹羽頭冊着足組番位割倍"
    private const val CLOSING_PUNCTUATION = "。、！？"

    fun rerank(candidates: List<String>, context: String): List<String> {
        if (candidates.size <= 1 || context.isBlank()) return candidates
        val longest = candidates.maxOf { it.trim().length }
        return candidates.withIndex()
            .sortedWith(
                compareByDescending<IndexedValue<String>> { score(it.value, context, it.index, longest) }
                    .thenBy { it.index }
            )
            .map { it.value }
    }

    /** Score of one hypothesis; higher is better. Exposed for tests. */
    fun score(candidate: String, context: String, index: Int, longest: Int = candidate.trim().length): Int {
        val text = candidate.trim()
        if (text.isEmpty()) return -1000 - index * RANK_PENALTY
        val before = context.trimEnd()
        var score = -index * RANK_PENALTY

        // A hypothesis that merely repeats the committed tail is an echo of
        // what is already there, not a continuation; its words must not also
        // collect the reappearance bonus below.
        val echo = text.length >= 2 && before.endsWith(text)
        if (echo) {
            score -= 8
        } else {
            // Words already used in the context are likely to be used again
            // (names, topics, the speaker's own phrasing).
            var reappearance = 0
            for (token in tokens(text)) {
                if (token.length >= 2 && before.contains(token)) reappearance += 8
            }
            score += minOf(reappearance, 16)
        }

        score += connection(before, text)
        score += punctuation(before, text)

        if (text.count { it == '「' } != text.count { it == '」' } ||
            text.count { it == '（' } != text.count { it == '）' }
        ) score -= 4
        if ("。。" in text || "、、" in text || "！！" in text || "？？" in text) score -= 6
        // Half-width spaces inside Japanese text are a recognizer artefact.
        if (' ' in text && text.any { it.code > 0x2fff }) score -= 3
        // A one-character hypothesis next to much longer ones is usually a
        // truncated recognition, not the whole utterance.
        if (text.length == 1 && longest >= 4) score -= 4
        return score
    }

    /** How naturally [text] continues the tail of [before]. */
    private fun connection(before: String, text: String): Int {
        val tail = before.lastOrNull() ?: return 0
        val head = text.first()
        val particleStart = startsWithParticle(text)
        val closingStart = head in CLOSING_PUNCTUATION
        val conjunctionStart = CONJUNCTIONS.any { text.startsWith(it) }
        val nounStart = isKanji(head) || isKatakana(head) || head.isLetterOrDigit() && head.code < 0x80

        return when {
            // Sentence boundary: a fresh clause should start, not a particle
            // or a closing mark.
            tail in "。！？\n" -> when {
                closingStart -> -12
                particleStart -> -8
                conjunctionStart -> 4
                else -> 2
            }
            tail == '、' -> when {
                closingStart -> -12
                particleStart -> -6
                else -> 2
            }
            // ので / のに / けど / から / って: a clause must follow.
            CONNECTIVES.any { before.endsWith(it) } -> when {
                closingStart -> -12
                particleStart -> -8
                conjunctionStart -> -4
                else -> 3
            }
            // Particle tail (私は / 東京へ / 本を): a noun or verb phrase
            // follows; another particle or a sentence end does not.
            endsWithParticle(before) -> when {
                closingStart -> -12
                particleStart -> -10
                conjunctionStart -> -6
                nounStart -> 4
                else -> 2
            }
            // て-form tail: a verb phrase follows.
            tail == 'て' -> when {
                closingStart -> -10
                particleStart -> -8
                else -> 3
            }
            // Digit tail: a counter (3円 / 2人) is the natural continuation.
            tail.isDigit() -> when {
                head in COUNTERS -> 8
                head.isDigit() -> 2
                particleStart -> 3
                closingStart && text.length == 1 -> 2
                else -> 0
            }
            // Noun-like tail (kanji / katakana / latin): a particle attaches
            // naturally; a lone closing mark can end the sentence.
            isKanji(tail) || isKatakana(tail) || tail == 'ー' ||
                tail.isLetterOrDigit() && tail.code < 0x80 -> when {
                particleStart -> 6
                closingStart -> if (text.length == 1) 2 else -8
                conjunctionStart -> -2
                nounStart -> 2
                else -> 0
            }
            // Hiragana tail (verb/adjective ending): mild preferences only.
            isHiragana(tail) -> when {
                particleStart -> 2
                closingStart -> if (text.length == 1) 2 else -8
                nounStart -> 1
                else -> 0
            }
            else -> 0
        }
    }

    /** Punctuation of the hypothesis against the context's own style. */
    private fun punctuation(before: String, text: String): Int {
        var score = 0
        val endsSentence = text.last() in "。！？"
        if (endsSentence) {
            // A sentence cannot end immediately after a particle, a comma, a
            // connective or a て-form: 「私は。」 is not a continuation.
            val tail = before.lastOrNull()
            if (tail == '、' || tail == 'て' || endsWithParticle(before) ||
                CONNECTIVES.any { before.endsWith(it) }
            ) score -= 6
            // Match the context's punctuation style when it has one.
            if (before.any { it in "。！？" }) score += 2
        }
        if ("、。" in text) score -= 4
        return score
    }

    private fun endsWithParticle(before: String): Boolean =
        LONG_PARTICLES.any { before.endsWith(it) } ||
            before.lastOrNull()?.let { it in SINGLE_PARTICLES } == true

    /**
     * True when [text] opens with a particle. A lone particle kana is
     * ambiguous with a word-initial kana (はし, かわいい), so a single-char
     * particle only counts when a kanji/katakana word follows it (は東京,
     * を買う), which is the shape of a duplicated particle.
     */
    private fun startsWithParticle(text: String): Boolean {
        if (HEAD_PARTICLES.any { text.startsWith(it) }) return true
        if (text.length >= 2 && text.first() in SINGLE_PARTICLES) {
            val second = text[1]
            return isKanji(second) || isKatakana(second)
        }
        return false
    }

    /** Maximal same-script runs; the unit for the reappearance bonus. */
    private fun tokens(text: String): List<String> {
        val result = mutableListOf<String>()
        var start = 0
        for (i in 1..text.length) {
            if (i == text.length || scriptClass(text[i]) != scriptClass(text[start])) {
                if (scriptClass(text[start]) != 0) result += text.substring(start, i)
                start = i
            }
        }
        return result.distinct()
    }

    private fun scriptClass(c: Char): Int = when {
        isKanji(c) -> 1
        isKatakana(c) || c == 'ー' || c == '・' -> 2
        isHiragana(c) -> 3
        c.code < 0x80 && c.isLetterOrDigit() -> 4
        else -> 0
    }

    private fun isKanji(c: Char) = c.code in 0x4e00..0x9fff || c == '々'
    private fun isKatakana(c: Char) = c.code in 0x30a1..0x30f6
    private fun isHiragana(c: Char) = c.code in 0x3041..0x3096
}
