package com.tuyenmai.openkey.core

/** What Telex/VNI composition did inside the word, as far as it bears on keeping or restoring it. */
data class TelexTrace(
    val capsKeyCount: Int = 0,
    val hasDiacritic: Boolean = false,
    /** Every mark in the word is a tone, and the input type is Telex. */
    val onlyTelexTones: Boolean = false,
    /** No vowels, and either a leading `đ` in any case (`đc`, `ĐT`) or an uppercase word with `Đ` (`HĐ`). */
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
        WordEndEvaluation(input, dict).let { if (input.vietnameseLayout) it.decide() else it.decideInEnglishLayout() }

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
    private val composedIsSyllable by lazy { input.vietnameseLayout && dict.isValidVietnameseSyllable(composedLower) }
    private val typedIsEnglish by lazy { dict.isEnglishWord(typedLower) }
    private val composedIsEnglish by lazy { dict.isEnglishWord(composedLower) }
    private val doubledToneKey = telex.endsWithDoubledToneKey && !typedIsEnglish && dict.isEnglishWord(typedLower.dropLast(1))

    private val swallowedKey by lazy {
        !telex.hasDiacritic && !composedIsSyllable && composedLower.length == typedLower.length - 1 &&
            typedLower.indices.any { typedLower.removeRange(it, it + 1) == composedLower } &&
            composedLower !in WordEndScores.doubledKeyRemovals(typedLower)
    }
    /** Telex cancelled marks until an English word was left. */
    private val reachedEnglish by lazy { input.composed != input.typed && composedIsEnglish && !telex.hasDiacritic }
    private val isMisspelled = telex.spellingLocked && (telex.hasDiacritic || (telex.droppedKey && !keptDoubledKey))

    fun decideInEnglishLayout(): WordEndDecision {
        val corrected = if (context.wordStartOk && input.grammar) contraction() ?: typoCorrection() else null
        return corrected?.let { WordEndDecision.Correct(it) } ?: WordEndDecision.Keep(KeepReason.NO_BETTER_TEXT)
    }

    fun decide(): WordEndDecision {
        if (telex.isStrokeAbbreviation && (telex.capsKeyCount >= 2 || !typedIsEnglish)) return keepAbbreviation()
        val locked = input.lockedWord?.lowercase()
        if (locked != null && (locked == typedLower || locked == acceptedLower)) return WordEndDecision.Keep(KeepReason.LOCKED)
        if (doubledToneKey && composedLower == typedLower.dropLast(1)) return WordEndDecision.Keep(KeepReason.DOUBLED_TONE_KEY)
        if (isDuplicateEnglishWord()) return WordEndDecision.CollapseDuplicate

        val pair = matchGrammarPair()
        if (pair != null && !pair.keepsPrevious && atSpace) return pair.toCorrection()
        val winner = restoreSource()
        val correction = correctWord(pair?.takeIf { it.keepsPrevious }?.let { WordEndPolicy.matchCase(it.current, typedCapitalized) }, winner)
        val restore = if (correction == null) winner else null

        val preceding = precedingWordsToRestore(correction, restore)
        return when {
            correction != null -> WordEndDecision.Correct(correction, preceding)
            restore != null -> WordEndDecision.Restore(restore, preceding)
            preceding > 0 -> WordEndDecision.Restore(RestoreSource.TYPED, preceding)
            else -> WordEndDecision.Keep(KeepReason.NO_BETTER_TEXT)
        }
    }

    private fun keepAbbreviation(): WordEndDecision {
        val cased = WordEndPolicy.matchCase(input.composed, startsSentence())
        return if (cased == input.composed) WordEndDecision.Keep(KeepReason.ABBREVIATION) else WordEndDecision.Correct(cased)
    }

    private fun startsSentence() = context.startsSentence && context.wordStartOk && atSpace && composedLower != "i" && typedLower != "i"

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

    private fun correctWord(pairWord: String?, winner: RestoreSource?): String? {
        val corrected = pairWord ?: contraction() ?: typoCorrection()
        val cased = if (startsSentence()) {
            (corrected ?: textOf(winner)).let { word -> word.replaceFirstChar { it.uppercase() }.takeIf { corrected != null || it != word } }
        } else corrected
        return cased.takeIf { it != input.composed }
    }

    private fun textOf(source: RestoreSource?): String = when (source) {
        null -> input.composed
        RestoreSource.TYPED -> input.typed
        RestoreSource.TYPED_WITHOUT_LAST_KEY -> input.typed.dropLast(1)
        RestoreSource.ACCEPTED -> input.accepted
    }

    private fun contraction(): String? {
        if (!input.bilingual || (typedLower == "im" && !englishFirst)) return null
        return dict.englishContractionGrammar[typedLower]?.let { WordEndPolicy.matchCase(it, typedCapitalized) }
    }

    private fun typoCorrection(): String? {
        if (telex.capsKeyCount >= 2 || keptDoubledKey || (input.breakKey == KEY_QUOTE && typedLower.endsWith("n"))) return null
        val capitalized = typedCapitalized || input.composed.firstOrNull()?.isUpperCase() == true
        fun english() = if (!input.bilingual || composedIsSyllable) null
            else dict.englishTypoCorrections[typedLower]?.let { WordEndPolicy.matchCase(it, typedCapitalized) }
        fun vietnamese() = if (!input.vietnameseLayout) null
            else (dict.vietnameseTypoCorrections[composedLower] ?: dict.vietnameseTypoCorrections[typedLower])?.let { WordEndPolicy.matchCase(it, capitalized) }
        val curated = if (input.bilingual && englishFirst) english() ?: vietnamese() else vietnamese() ?: english()
        return curated ?: listOfNotNull(vietnameseCandidate(), englishCandidate())
            .filter { it.margin >= WordEndScores.requiredMargin(it.isVietnamese, englishFirst) }
            .maxByOrNull { it.margin }
            ?.let { WordEndPolicy.matchCase(it.text, if (it.isVietnamese) capitalized else typedCapitalized) }
    }

    private inner class Candidate(val text: String, val isVietnamese: Boolean, evidence: Int, editCost: Int) {
        val margin = WordEndScores.CANDIDATE + evidence - editCost +
            (if (isVietnamese != englishFirst) WordEndScores.CONTEXT else 0) -
            WordEndScores.UNKNOWN_TYPED - (if (englishFirst) WordEndScores.CONTEXT else 0)
    }

    private fun englishCandidate(): Candidate? {
        if (!input.bilingual || !input.grammar || composedIsSyllable || (reachedEnglish && !swallowedKey)) return null
        val word = dict.findEnglishTranspositionMatch(typedLower) ?: return null
        val frequency = when (word) {
            in dict.englishPriorityWords -> WordEndScores.FREQUENT_CANDIDATE
            in dict.englishFrequencyRanked -> WordEndScores.RANKED_ENGLISH_CANDIDATE
            else -> 0
        }
        val length = if (word.length >= WordEndScores.LONG_ENGLISH_LENGTH) WordEndScores.LONG_ENGLISH_CANDIDATE else 0
        val followsPrevious = previousWords.lastOrNull()?.let { dict.englishNextWordBigrams[it.rawString.lowercase()]?.contains(word) } == true
        val pair = if (followsPrevious) WordEndScores.PAIR else 0
        return Candidate(word, isVietnamese = false, frequency + length + pair, WordEndScores.editCost(typedLower, word))
    }

    private fun vietnameseCandidate(): Candidate? {
        val syllable = repairSyllable() ?: return null
        val priority = VietnameseDictionaryCorpus.priorityMap[syllable] ?: SpatialScoringWeights.DEFAULT_PRIORITY
        val frequency = when {
            priority >= SpatialScoringWeights.HIGH_FREQUENCY_EVIDENCE_THRESHOLD -> WordEndScores.FREQUENT_CANDIDATE
            priority > SpatialScoringWeights.DEFAULT_PRIORITY -> WordEndScores.KNOWN_SYLLABLE_CANDIDATE
            else -> 0
        }
        val stem = VietnameseDictionary.stripVietnameseDiacritics(syllable) + VietnameseDictionary.extractToneKey(syllable)
        val keys = VietnameseDictionary.endModifierTelexKeys(syllable) + VietnameseDictionary.inlineToneTelexKeys(syllable) +
            VietnameseDictionary.canonicalTelexKey(syllable) + stem
        val pair = if (followsPreviousSyllable(syllable)) WordEndScores.PAIR else 0
        return Candidate(syllable, isVietnamese = true, frequency + pair, keys.minOf { WordEndScores.editCost(typedLower, it) })
    }

    private fun followsPreviousSyllable(syllable: String): Boolean =
        previousWords.lastOrNull()?.let { dict.compoundBigrams[it.composedString.lowercase()]?.contains(syllable) } == true

    private fun repairSyllable(): String? {
        if (!input.vietnameseLayout || composedIsSyllable || (input.bilingual && (typedIsEnglish || composedIsEnglish))) return null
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

    /** Null keeps the composed word. */
    private fun restoreSource(): RestoreSource? {
        val isTransformed = telex.hasDiacritic || input.composed != input.typed || doubledToneKey
        return when {
            !isTransformed -> null
            !input.bilingual -> misspelledSource().takeIf { !context.wordStartOk || isMisspelled }
            doubledToneKey -> RestoreSource.TYPED_WITHOUT_LAST_KEY
            !reachedEnglish && (!context.wordStartOk || isForeignIntent()) -> RestoreSource.TYPED
            typedLower == "been" -> RestoreSource.TYPED.takeIf { isBeenExpected() || followsEnglishWord() }
            typedScore() <= composedScore() -> null
            else -> if (isMisspelled && !typedIsEnglish) misspelledSource() else RestoreSource.TYPED
        }
    }

    /** A doubled key was meant to cancel a mark; any other key that spelling checks dropped was meant to be typed. */
    private fun misspelledSource(): RestoreSource =
        if (acceptedLower in WordEndScores.doubledKeyRemovals(typedLower)) RestoreSource.ACCEPTED else RestoreSource.TYPED

    private fun typedScore(): Int {
        // Doubling the last key is how a mark is cancelled, so `iff` means `if` unless English context says otherwise.
        val isCancelledMark = reachedEnglish && (!dict.englishWords.contains(typedLower) ||
            (keptDoubledKey && !(englishFirst && dict.englishPriorityWords.contains(typedLower))))
        val isPriority = dict.englishPriorityWords.contains(typedLower) && !(telex.quickConsonant && !englishFirst)
        val evidence = when {
            isCancelledMark && !swallowedKey -> WordEndScores.UNKNOWN_TYPED
            typedIsEnglish && (isPriority || !composedIsSyllable) -> WordEndScores.ENGLISH_WORD
            typedIsEnglish -> WordEndScores.ENGLISH_HOMOGRAPH
            swallowedKey -> WordEndScores.SWALLOWED_KEY
            else -> WordEndScores.UNKNOWN_TYPED
        }
        return evidence + if (isEnglishContext()) WordEndScores.CONTEXT else 0
    }

    private fun composedScore(): Int {
        val evidence = when {
            composedIsSyllable -> WordEndScores.VALID_SYLLABLE + if (followsPreviousSyllable(composedLower)) WordEndScores.PAIR else 0
            reachedEnglish && !swallowedKey -> WordEndScores.ENGLISH_AFTER_CANCELLED_MARK
            isMisspelled || swallowedKey -> WordEndScores.MISSPELLED_COMPOSED
            else -> WordEndScores.UNKNOWN_COMPOSED
        }
        return evidence + if (isEnglishContext()) 0 else WordEndScores.CONTEXT
    }

    private fun isEnglishContext(): Boolean = englishFirst || (typedIsEnglish && followsEnglishWord())

    private fun followsEnglishWord(): Boolean {
        val previous = previousWords.lastOrNull() ?: return false
        val typed = previous.rawString.lowercase()
        return previous.composedString.lowercase() == typed && dict.englishNextWordBigrams[typed]?.contains(typedLower) == true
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
