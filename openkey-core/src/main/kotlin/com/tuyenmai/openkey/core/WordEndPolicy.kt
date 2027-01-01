package com.tuyenmai.openkey.core

/** What Telex/VNI composition did inside the word, as far as it bears on keeping or restoring it. */
data class TelexTrace(
    val capsKeyCount: Int = 0,
    val hasDiacritic: Boolean = false,
    /** Every mark in the word is a tone, and the input type is Telex. */
    val onlyTelexTones: Boolean = false,
    /** An uppercase `Đ` abbreviation without vowels, such as `ĐT`. */
    val isStrokeAbbreviation: Boolean = false,
    val endsWithDoubledToneKey: Boolean = false,
    /** A doubled key cancelled a mark and was dropped from the composed word. */
    val droppedKey: Boolean = false,
    val spellingLocked: Boolean = false,
    val hasDigitPrefix: Boolean = false,
    val quickConsonant: Boolean = false
)

data class WordContext(
    /** At most two words, oldest first. */
    val previousWords: List<PreviousWordEntry> = emptyList(),
    val englishRun: Int = 0,
    val priority: LanguagePriority = LanguagePriority.ENGLISH_FIRST,
    /** False when the word is glued to text that was not typed in this session. */
    val wordStartOk: Boolean = true,
    val startsSentence: Boolean = false,
    /** The previous word is the tail of a contraction typed with an apostrophe, such as the `ve` of `I've`. */
    val followsSplitContraction: Boolean = false
)

data class WordEndInput(
    val typed: String,
    /** [typed] without the keys that spelling checks rejected. */
    val accepted: String = typed,
    val composed: String = typed,
    val breakKey: UShort = KEY_SPACE,
    val breakShifted: Boolean = false,
    /** False in the English layout, where no Vietnamese candidate applies. */
    val vietnameseLayout: Boolean = true,
    val bilingual: Boolean = true,
    val grammar: Boolean = true,
    /** The word the user just reverted. English-layout callers check it before shorthand, so it never reaches here. */
    val lockedWord: String? = null,
    val telex: TelexTrace = TelexTrace(),
    val context: WordContext = WordContext()
)

enum class KeepReason { ABBREVIATION, LOCKED, DOUBLED_TONE_KEY, NO_BETTER_TEXT }

enum class RestoreSource { TYPED, TYPED_WITHOUT_LAST_KEY, ACCEPTED }

sealed interface WordEndDecision {
    data class Keep(val reason: KeepReason) : WordEndDecision

    /** [precedingWords] counts the words before this one that go back to their typed form too. */
    data class Restore(val source: RestoreSource, val precedingWords: Int = 0) : WordEndDecision

    data class Correct(val text: String, val precedingWords: Int = 0) : WordEndDecision

    data class CorrectPair(val previous: String, val current: String) : WordEndDecision

    data object CollapseDuplicate : WordEndDecision
}

/** The only place that chooses between keeping, restoring and correcting a finished word. Pure: callers apply the result. */
object WordEndPolicy {
    /** Longest text a rewrite that reaches into preceding words may produce. */
    const val MAX_REWRITE_LENGTH = 31

    fun decide(input: WordEndInput, dict: VietnameseDictionary = VietnameseDictionary.shared): WordEndDecision =
        if (input.vietnameseLayout) WordEndEvaluation(input, dict).decide() else decideEnglishLayout(input, dict)

    private fun decideEnglishLayout(input: WordEndInput, dict: VietnameseDictionary): WordEndDecision {
        val keep = WordEndDecision.Keep(KeepReason.NO_BETTER_TEXT)
        if (!input.context.wordStartOk || !input.grammar) return keep
        val lower = input.typed.lowercase().trim()
        val corrected = dict.englishContractionGrammar[lower]
            ?: dict.englishTypoCorrections[lower]
            ?: (if (dict.isEnglishWord(lower)) null else dict.findEnglishTranspositionMatch(lower))
            ?: return keep
        return WordEndDecision.Correct(matchCase(corrected, input.typed.first().isUpperCase() && !corrected.startsWith("I'")))
    }

    internal fun matchCase(word: String, capitalized: Boolean): String =
        if (capitalized) word.replaceFirstChar { it.uppercase() } else word
}

private class WordEndEvaluation(private val input: WordEndInput, private val dict: VietnameseDictionary) {
    private val telex = input.telex
    private val context = input.context
    private val previousWords = context.previousWords
    private val typedLower = input.typed.lowercase()
    private val acceptedLower = input.accepted.lowercase()
    private val composedLower = input.composed.lowercase()
    private val atSpace = input.breakKey == KEY_SPACE
    private val englishFirst = context.priority == LanguagePriority.ENGLISH_FIRST
    private val typedCapitalized = input.typed.firstOrNull()?.isUpperCase() == true
    private val keptDoubledKey = telex.droppedKey && typedLower.length >= 2 && typedLower.last() == typedLower[typedLower.length - 2]
    private val composedIsSyllable by lazy { dict.isValidVietnameseSyllable(composedLower) }
    private val typedIsEnglish by lazy { dict.isEnglishWord(typedLower) }
    private val composedIsEnglish by lazy { dict.isEnglishWord(composedLower) }
    private val doubledToneKey = telex.endsWithDoubledToneKey && !typedIsEnglish && dict.isEnglishWord(typedLower.dropLast(1))

    fun decide(): WordEndDecision {
        if (telex.isStrokeAbbreviation) return WordEndDecision.Keep(KeepReason.ABBREVIATION)
        val locked = input.lockedWord?.lowercase()
        if (locked != null && (locked == typedLower || locked == acceptedLower)) return WordEndDecision.Keep(KeepReason.LOCKED)
        if (doubledToneKey && composedLower == typedLower.dropLast(1)) return WordEndDecision.Keep(KeepReason.DOUBLED_TONE_KEY)
        if (isDuplicateEnglishWord()) return WordEndDecision.CollapseDuplicate

        val pair = matchGrammarPair()
        if (pair != null && !pair.keepsPrevious && atSpace) return pair.toCorrection()
        val correction = correctWord(pair?.takeIf { it.keepsPrevious }?.let { WordEndPolicy.matchCase(it.current, typedCapitalized) })
        val restore = if (correction == null) restoreSource() else null

        val preceding = precedingWordsToRestore(correction, restore)
        return when {
            correction != null -> WordEndDecision.Correct(correction, preceding)
            restore != null -> WordEndDecision.Restore(restore, preceding)
            preceding > 0 -> WordEndDecision.Restore(RestoreSource.TYPED, preceding)
            else -> WordEndDecision.Keep(KeepReason.NO_BETTER_TEXT)
        }
    }

    private fun isDuplicateEnglishWord(): Boolean {
        if (!input.bilingual || !input.grammar || !atSpace) return false
        val prev = previousWords.lastOrNull() ?: return false
        return prev.trailingSpaces == 1 &&
            (prev.composedString.lowercase() == typedLower || prev.rawString.lowercase() == typedLower) &&
            dict.englishDuplicateCollapseWords.contains(typedLower)
    }

    private inner class GrammarPair(val typedPrevious: String, val previous: String, val current: String) {
        val keepsPrevious = previous.lowercase() == typedPrevious.lowercase()

        fun toCorrection() = WordEndDecision.CorrectPair(
            previous = WordEndPolicy.matchCase(previous, typedPrevious.firstOrNull()?.isUpperCase() == true),
            current = WordEndPolicy.matchCase(current, typedCapitalized)
        )
    }

    private fun matchGrammarPair(): GrammarPair? {
        if (!input.grammar || input.breakKey !in PAIR_BREAK_KEYS) return null
        val prev = previousWords.lastOrNull()?.takeIf { it.trailingSpaces == 1 } ?: return null
        val candidates = listOf("${prev.composedString.lowercase()} $typedLower", "${prev.composedString.lowercase()} $composedLower")
        val matched = (if (input.bilingual) candidates.firstNotNullOfOrNull { dict.englishBigramGrammar[it] } else null)
            ?: candidates.firstNotNullOfOrNull { dict.vietnameseBigramGrammar[it] }
        val parts = matched?.split(" ")?.takeIf { it.size == 2 } ?: return null
        return GrammarPair(prev.composedString, parts[0], parts[1])
    }

    private fun correctWord(pairWord: String?): String? {
        val corrected = pairWord ?: contraction() ?: typoCorrection()
        val cased = if (context.startsSentence && context.wordStartOk && atSpace && composedLower != "i" && typedLower != "i") {
            capitalizeSentenceStart(corrected)
        } else corrected
        return cased.takeIf { it != input.composed }
    }

    private fun contraction(): String? {
        if (!input.bilingual || (typedLower == "im" && !englishFirst)) return null
        return dict.englishContractionGrammar[typedLower]?.let { WordEndPolicy.matchCase(it, typedCapitalized) }
    }

    private fun typoCorrection(): String? {
        if (telex.capsKeyCount >= 2 || keptDoubledKey || (input.breakKey == KEY_QUOTE && typedLower.endsWith("n"))) return null
        val capitalized = typedCapitalized || input.composed.firstOrNull()?.isUpperCase() == true
        fun english() = englishTypo()?.let { WordEndPolicy.matchCase(it, typedCapitalized) }
        fun vietnamese() = (dict.vietnameseTypoCorrections[composedLower] ?: dict.vietnameseTypoCorrections[typedLower] ?: repairSyllable())
            ?.let { WordEndPolicy.matchCase(it, capitalized) }
        return if (input.bilingual && englishFirst) english() ?: vietnamese() else vietnamese() ?: english()
    }

    private fun englishTypo(): String? {
        if (!input.bilingual || composedIsSyllable) return null
        return dict.englishTypoCorrections[typedLower] ?: if (input.grammar) dict.findEnglishTranspositionMatch(typedLower) else null
    }

    private fun repairSyllable(): String? {
        if (composedIsSyllable || (input.bilingual && (typedIsEnglish || composedIsEnglish))) return null
        val canonical = VietnameseDictionary.canonicalizeTelexKeystrokes(typedLower)
        (dict.stemToneToSyllable[typedLower] ?: dict.stemToneToSyllable[canonical])?.let { return it }
        val tryAccepted = acceptedLower != typedLower && (!input.bilingual || !dict.isEnglishWord(acceptedLower))
        if (tryAccepted) dict.stemToneToSyllable[acceptedLower]?.let { return it }
        if (!isImpossibleVietnamese()) return null
        val previous = previousWords.lastOrNull()?.composedString
        return dict.findVietnameseSpatialMatch(typedLower, composedLower, previous)
            ?: if (tryAccepted) dict.findVietnameseSpatialMatch(acceptedLower, composedLower, previous) else null
    }

    private fun isImpossibleVietnamese(): Boolean {
        if (!VietnameseDictionary.hasValidVietnameseOnset(typedLower)) return true
        val hasStopCoda = composedLower.lastOrNull().let { it == 'c' || it == 'p' || it == 't' } || composedLower.endsWith("ch")
        if (hasStopCoda && composedLower == typedLower) return false
        if (composedLower.any { it in "wfjz" }) return true
        if (typedLower.contains("ueng") || composedLower.contains("ueng")) return true
        if (hasStopCoda) return false
        if (composedLower.startsWith("qu") && composedLower.drop(2).firstOrNull()?.let { it in "ơớờởỡợ" } == true) return false
        return !VietnameseDictionary.isPhonotacticallyValidVietnameseSyllable(composedLower)
    }

    private fun capitalizeSentenceStart(corrected: String?): String? {
        if (corrected != null) return corrected.replaceFirstChar { it.uppercase() }
        val keepsComposed = (composedIsEnglish && !telex.hasDiacritic) || (!englishFirst && composedIsSyllable)
        val word = if (keepsComposed) input.composed else input.typed
        return if (word.firstOrNull()?.isLowerCase() == true) word.replaceFirstChar { it.uppercase() } else null
    }

    private fun restoreSource(): RestoreSource? {
        val isTransformed = telex.hasDiacritic || input.composed != input.typed || doubledToneKey
        val isMisspelled = telex.spellingLocked && (telex.hasDiacritic || (telex.droppedKey && !keptDoubledKey))
        return when {
            !input.bilingual -> RestoreSource.ACCEPTED.takeIf { isTransformed && (!context.wordStartOk || isMisspelled) }
            composedIsEnglish && !telex.hasDiacritic ->
                RestoreSource.TYPED.takeIf { englishFirst && keptDoubledKey && dict.englishPriorityWords.contains(typedLower) }
            !isTransformed -> null
            doubledToneKey -> RestoreSource.TYPED_WITHOUT_LAST_KEY
            !context.wordStartOk || isEnglishIntent() || isForeignIntent() -> RestoreSource.TYPED
            isMisspelled -> if (typedIsEnglish) RestoreSource.TYPED else RestoreSource.ACCEPTED
            else -> null
        }
    }

    private fun isEnglishIntent(): Boolean {
        if (typedIsEnglish && ((telex.droppedKey && !composedIsEnglish) || !composedIsSyllable)) return true
        if (dict.englishPriorityWords.contains(typedLower) && !(telex.quickConsonant && !englishFirst && composedIsSyllable)) return true
        if (typedLower == "been") {
            if (isBeenExpected()) return true
        } else if (englishFirst && typedIsEnglish) return true
        val prev = previousWords.lastOrNull() ?: return false
        val prevTyped = prev.rawString.lowercase()
        return prev.composedString.lowercase() == prevTyped && dict.englishNextWordBigrams[prevTyped]?.contains(typedLower) == true
    }

    /** Acronyms, `n't` contractions, `w-` prefixes and unit suffixes that Telex rewrote. */
    private fun isForeignIntent(): Boolean {
        val isShortToneOnlyAcronym = input.typed.length <= 3 && telex.onlyTelexTones && input.typed.all { it.isUpperCase() }
        return (telex.capsKeyCount >= 2 && (!composedIsSyllable || isShortToneOnlyAcronym)) ||
            (input.breakKey == KEY_QUOTE && !input.breakShifted && typedLower.endsWith("n") &&
                (!composedIsSyllable || dict.englishContractionGrammar.containsKey(typedLower + "t"))) ||
            (input.breakKey == KEY_MINUS && typedLower.startsWith("w")) ||
            (telex.hasDigitPrefix && !composedIsSyllable)
    }

    private fun isBeenExpected(): Boolean {
        val prev = previousWords.lastOrNull()?.takeIf { it.trailingSpaces == 1 }
        if (prev != null) {
            val isUnrestoredHas = atSpace && prev.rawString.lowercase() == "has"
            if (isRestoredAuxiliary(prev) || isUnrestoredHas || context.followsSplitContraction) return true
            val beforePrev = previousWords.getOrNull(previousWords.size - 2)?.takeIf { it.trailingSpaces == 1 }
            if (beforePrev != null && prev.wasRestoredToEnglish && isRestoredAuxiliary(beforePrev)) return true
        }
        return context.englishRun >= 3
    }

    private fun isRestoredAuxiliary(entry: PreviousWordEntry): Boolean {
        val composed = entry.composedString.lowercase()
        return entry.wasRestoredToEnglish && (composed in BEEN_AUXILIARIES || entry.rawString.lowercase() in BEEN_AUXILIARIES ||
            composed.endsWith("'ve") || composed.endsWith("'s") || composed.endsWith("'d"))
    }

    private fun isEnglishAfter(correction: String?, restore: RestoreSource?): Boolean {
        val becomesEnglish = restore != null || (correction != null && (correction == "I" || dict.isEnglishWord(correction.lowercase())))
        return becomesEnglish || dict.englishPriorityWords.contains(typedLower) || (typedIsEnglish && !composedIsSyllable) ||
            typedLower in ENGLISH_FUNCTION_WORDS
    }

    private fun precedingWordsToRestore(correction: String?, restore: RestoreSource?): Int {
        if (!input.bilingual || !atSpace || !context.wordStartOk || !isEnglishAfter(correction, restore)) return 0
        val first = previousWords.indices.firstOrNull { i ->
            val word = previousWords[i]
            !word.wasRestoredToEnglish && word.trailingSpaces == 1 && dict.englishLookbackStems.contains(word.rawString.lowercase()) &&
                previousWords.drop(i + 1).all(::continuesEnglish)
        } ?: return 0
        val currentLength = correction?.length ?: when (restore) {
            RestoreSource.ACCEPTED -> input.accepted.length
            RestoreSource.TYPED_WITHOUT_LAST_KEY -> input.typed.length - 1
            else -> input.typed.length
        }
        val length = previousWords.drop(first).sumOf { it.rawKeys.size + 1 } + currentLength
        return if (length > WordEndPolicy.MAX_REWRITE_LENGTH) 0 else previousWords.size - first
    }

    private fun continuesEnglish(entry: PreviousWordEntry): Boolean {
        val typed = entry.rawString.lowercase()
        return entry.trailingSpaces == 1 &&
            (entry.wasRestoredToEnglish || dict.isEnglishWord(typed) || dict.englishLookbackStems.contains(typed) || typed == "a" || typed == "i")
    }

    private companion object {
        val PAIR_BREAK_KEYS = setOf(
            KEY_SPACE, KEY_QUOTE, VietnameseData.KEY_COMMA, VietnameseData.KEY_DOT, VietnameseData.KEY_SLASH, VietnameseData.KEY_SEMICOLON
        )
        val ENGLISH_FUNCTION_WORDS = setOf("is", "as", "us", "if", "of", "or", "for", "his", "has", "was")
        val BEEN_AUXILIARIES = setOf(
            "have", "has", "had", "having", "haven't", "hasn't", "hadn't",
            "havent", "hasnt", "hadnt", "ive", "youve", "weve", "theyve",
            "shouldve", "couldve", "wouldve", "mustve", "mightve"
        )
    }
}
