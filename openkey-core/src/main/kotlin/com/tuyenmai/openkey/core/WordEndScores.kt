package com.tuyenmai.openkey.core

/** Evidence for each reading of a finished word. Hand-set; `WordEndCorpusTest` gates every change. */
internal object WordEndScores {
    const val ENGLISH_WORD = 14
    /** An English word whose Telex reading is also a valid syllable, such as `max` and `mã`. */
    const val ENGLISH_HOMOGRAPH = 8
    const val VALID_SYLLABLE = 9
    /** An English word the user reached by cancelling a mark, such as `tesst` for `test`. */
    const val ENGLISH_AFTER_CANCELLED_MARK = 8
    /** Telex swallowed a key the user did not double, such as the first `s` of `boasts`. */
    const val SWALLOWED_KEY = 9
    const val UNKNOWN_COMPOSED = 3
    const val MISSPELLED_COMPOSED = -6
    const val UNKNOWN_TYPED = 2
    const val CONTEXT = 3
    const val PAIR = 3

    const val CANDIDATE = 6
    const val FREQUENT_CANDIDATE = 3
    const val RANKED_ENGLISH_CANDIDATE = 2
    /** One slip away from a longer word is rarely another real word. */
    const val LONG_ENGLISH_CANDIDATE = 2
    const val LONG_ENGLISH_LENGTH = 5
    const val KNOWN_SYLLABLE_CANDIDATE = 1

    private const val CORRECTION_MARGIN = 5
    private const val VIETNAMESE_AFTER_ENGLISH_MARGIN = 1

    fun requiredMargin(isVietnamese: Boolean, afterEnglish: Boolean): Int =
        if (isVietnamese && afterEnglish) VIETNAMESE_AFTER_ENGLISH_MARGIN else CORRECTION_MARGIN

    /** How far [typed] is from [intended], by kind of slip. */
    fun editCost(typed: String, intended: String): Int = when (typed.length) {
        intended.length -> {
            val changed = typed.indices.filter { typed[it] != intended[it] }
            when {
                changed.isEmpty() -> 0
                changed.size == 1 -> 3
                changed.size == 2 && changed[1] == changed[0] + 1 &&
                    typed[changed[0]] == intended[changed[1]] && typed[changed[1]] == intended[changed[0]] -> 1
                else -> 4
            }
        }
        intended.length + 1 -> if (doubledKeyRemovals(typed).any { it == intended }) 1 else 4
        intended.length - 1 -> 3
        else -> 4
    }

    fun doubledKeyRemovals(typed: String): List<String> =
        (1 until typed.length).filter { typed[it] == typed[it - 1] }.map { typed.removeRange(it, it + 1) }
}
