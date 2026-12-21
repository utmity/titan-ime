package dev.utmity.titanime

/**
 * Dictionary-free typo-correction candidates for romaji typed on the Titan
 * physical keyboard, generated from the exact key trace
 * ([RawRomajiTrace.candidate]) rather than from the kana reading.
 *
 * Three deterministic repair families, in confidence order:
 *  1. vowel insertion into a consonant cluster that cannot occur in romaji
 *     (ktakana -> katakana), including a trailing consonant (sush -> sushi);
 *  2. adjacent-key substitution that repairs such a cluster (suxhi -> sushi);
 *  3. consonant insertion: a dropped ん (kaji -> kanji), a dropped っ
 *     (kata -> katta), a dropped h (susi -> sushi) or y (koto -> kyoto);
 *  4. any other adjacent-key substitution (katakama -> katakana).
 *
 * Within a family, candidates whose romaji structure is more plausible
 * ([penalty]) come first. Without a dictionary most candidates for an
 * already-plausible input are noise, so the strip only displays these when
 * [isSuspicious]; the full list remains available to callers that ask.
 * Kana input is not handled: dakuten/small-kana variants are already
 * Mozc's own correction candidates.
 */
internal object TypoCorrectionPolicy {
    private val VOWELS = listOf('a', 'i', 'u', 'e', 'o')

    // Consonant pairs that legitimately occur in romaji onsets.
    private val VALID_CLUSTERS = setOf(
        "sh", "ch", "ts", "ky", "gy", "ny", "hy", "by", "py", "my", "ry",
        "sy", "ty", "dy", "zy", "jy", "fy", "vy", "wh", "kw", "gw", "dz", "dj"
    )
    // Valid but uncommon spellings; the common spelling is a likely intent.
    private val UNCOMMON = setOf("si", "ti", "tu", "hu", "zi", "di", "du")
    private const val Y_ONSETS = "kgshzbpmrtdn"
    private val ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

    // QWERTY adjacency with the usual half-key row stagger: keys within one
    // row and one key-width (stagger included) are neighbours.
    private val NEIGHBOURS: Map<Char, List<Char>> = run {
        val positions = mutableMapOf<Char, Pair<Int, Double>>()
        ROWS.forEachIndexed { row, keys ->
            keys.forEachIndexed { index, key -> positions[key] = row to index + row * 0.5 }
        }
        positions.mapValues { (key, position) ->
            positions.entries
                .filter { (other, otherPosition) ->
                    other != key &&
                        kotlin.math.abs(otherPosition.first - position.first) <= 1 &&
                        kotlin.math.abs(otherPosition.second - position.second) <= 1.0
                }
                .sortedWith(
                    compareBy(
                        { kotlin.math.abs(it.value.first - position.first) },
                        { kotlin.math.abs(it.value.second - position.second) },
                        { it.key }
                    )
                )
                .map { it.key }
        }
    }

    private data class Candidate(
        val family: Int,
        val penalty: Int,
        val subFamily: Int,
        val position: Int,
        val order: Int,
        val text: String
    )

    /**
     * Up to [maxResults] correction candidates for [input], best first,
     * deduplicated and never containing the input itself. Empty for input
     * that is not at least two romaji letters.
     */
    fun corrections(input: String, maxResults: Int = 8): List<String> {
        val source = normalize(input) ?: return emptyList()
        if (maxResults <= 0) return emptyList()
        val sourcePenalty = penalty(source)
        val found = mutableListOf<Candidate>()
        var order = 0
        fun add(family: Int, subFamily: Int, position: Int, text: String) {
            if (text != source) found += Candidate(family, penalty(text), subFamily, position, order++, text)
        }

        // 1. Vowel insertion into an impossible consonant cluster, and after
        // a trailing consonant. Valid clusters (sh/ch/ts, っ doubling, ん
        // before a consonant) are left alone.
        for (i in 0 until source.length - 1) {
            if (isBrokenCluster(source[i], source[i + 1])) {
                for (vowel in VOWELS) add(0, 0, i, source.substring(0, i + 1) + vowel + source.substring(i + 1))
            }
        }
        if (isConsonant(source.last()) && source.last() != 'n') {
            for (vowel in VOWELS) add(0, 0, source.length - 1, source + vowel)
        }

        // 3. Consonant insertion, sub-ordered ん, っ, h, y.
        for (i in 1 until source.length) {
            if (isConsonant(source[i]) && source[i] != 'n' && source[i - 1] in VOWELS) {
                add(2, 0, i, source.substring(0, i) + 'n' + source.substring(i))
            }
        }
        if (source.last() in VOWELS) add(2, 0, source.length, source + 'n')
        for (i in 1 until source.length - 1) {
            val c = source[i]
            if (isConsonant(c) && c != 'n' && source[i - 1] in VOWELS && source[i + 1] in VOWELS) {
                add(2, 1, i, source.substring(0, i) + c + source.substring(i))
            }
        }
        for (i in 0 until source.length - 1) {
            if ((source[i] == 's' || source[i] == 'c') && source[i + 1] in VOWELS) {
                add(2, 2, i, source.substring(0, i + 1) + 'h' + source.substring(i + 1))
            }
            if (source[i] in Y_ONSETS && source[i + 1] in VOWELS) {
                add(2, 3, i, source.substring(0, i + 1) + 'y' + source.substring(i + 1))
            }
        }

        // 2/4. Adjacent-key substitution. One that repairs a structurally
        // broken input outranks consonant insertion; the rest are last,
        // because without a dictionary they are mostly noise.
        for (i in source.indices) {
            for (neighbour in NEIGHBOURS[source[i]].orEmpty()) {
                val text = source.substring(0, i) + neighbour + source.substring(i + 1)
                val family = if (sourcePenalty >= 3 && penalty(text) < sourcePenalty) 1 else 3
                add(family, 0, i, text)
            }
        }

        return found
            .sortedWith(compareBy({ it.family }, { it.penalty }, { it.subFamily }, { it.position }, { it.order }))
            .map { it.text }
            .distinct()
            .take(maxResults)
    }

    /**
     * True when the romaji structure itself looks mistyped: an impossible
     * cluster, a trailing consonant, an uncommon spelling, or a long vowel
     * run. The candidate strip gates display on this so that correct input
     * is not decorated with dictionary-free guesses.
     */
    fun isSuspicious(input: String): Boolean {
        val source = normalize(input) ?: return false
        return penalty(source) > 0
    }

    /**
     * Whether the strip should show corrections for [input] given Mozc's
     * current candidate values. The structural gate alone misses the most
     * common Titan typos — a dropped ん/っ or an adjacent-key hit usually
     * leaves perfectly plausible romaji (kaji, katakama) — so display also
     * opens when Mozc itself looks stuck: no candidate contains kanji,
     * meaning conversion found nothing better than kana/ASCII echoes of a
     * reading of at least four letters. Correct input that converts to a
     * kanji candidate stays undecorated.
     */
    fun shouldDisplay(input: String, candidateValues: List<String>): Boolean {
        val source = normalize(input) ?: return false
        if (penalty(source) > 0) return true
        if (source.length < 4) return false
        return candidateValues.none { value -> value.any { it in '一'..'鿿' } }
    }

    /** Romaji implausibility; 0 is an ordinary spelling. Exposed for tests. */
    fun penalty(source: String): Int {
        var penalty = 0
        var vowelRun = 0
        for (i in source.indices) {
            if (source[i] in VOWELS) {
                vowelRun++
                if (vowelRun > 2) penalty++
            } else vowelRun = 0
            if (i + 1 < source.length) {
                val pair = source.substring(i, i + 2)
                if (isBrokenCluster(source[i], source[i + 1])) penalty += 3
                if (pair in UNCOMMON) penalty++
            }
        }
        if (source.isNotEmpty() && isConsonant(source.last()) && source.last() != 'n') penalty += 3
        return penalty
    }

    private fun normalize(input: String): String? {
        val source = input.lowercase()
        return source.takeIf { it.length in 2..32 && it.all { c -> c in 'a'..'z' } }
    }

    private fun isConsonant(c: Char) = c in 'a'..'z' && c !in VOWELS

    /** A consonant pair that cannot occur in romaji: not a valid onset
     * digraph, not っ doubling, and not ん before a consonant. */
    private fun isBrokenCluster(first: Char, second: Char): Boolean =
        isConsonant(first) && isConsonant(second) && first != second && first != 'n' &&
            "$first$second" !in VALID_CLUSTERS
}
