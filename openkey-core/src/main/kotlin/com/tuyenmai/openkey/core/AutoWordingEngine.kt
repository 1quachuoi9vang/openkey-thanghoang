package com.tuyenmai.openkey.core

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

enum class CandidateKind {
    CORRECTION,
    STEM_COMPLETION,
    NEXT_WORD,
    TYPED_TEXT
}

data class WordCandidate(
    val id: Int,
    val text: String,
    val kind: CandidateKind,
    val replaceLength: Int
)

data class AutoWordingConfig(
    val isEnabled: Boolean = false,
    val candidateSuggestionsEnabled: Boolean = false,
    val shorthandExpansionEnabled: Boolean = false,
    val nextWordPredictionEnabled: Boolean = true,
    val grammarRepairEnabled: Boolean = false,
    val doubleSpacePeriodEnabled: Boolean = false
)

class AutoWordingEngine private constructor() {
    fun interface SpellCheckerBridge {
        fun suggest(word: String, maxCount: Int): List<String>
    }

    var spellCheckerBridge: SpellCheckerBridge? = null

    companion object {
        val shared = AutoWordingEngine()

        private val TONE_CHARS = setOf(
            'á', 'à', 'ả', 'ã', 'ạ',
            'ắ', 'ằ', 'ẳ', 'ẵ', 'ặ',
            'ấ', 'ầ', 'ẩ', 'ẫ', 'ậ',
            'é', 'è', 'ẻ', 'ẽ', 'ẹ',
            'ế', 'ề', 'ể', 'ễ', 'ệ',
            'í', 'ì', 'ỉ', 'ĩ', 'ị',
            'ó', 'ò', 'ỏ', 'õ', 'ọ',
            'ố', 'ồ', 'ổ', 'ỗ', 'ộ',
            'ớ', 'ờ', 'ở', 'ỡ', 'ợ',
            'ú', 'ù', 'ủ', 'ũ', 'ụ',
            'ứ', 'ừ', 'ử', 'ữ', 'ự',
            'ý', 'ỳ', 'ỷ', 'ỹ', 'ỵ'
        )

        fun hasToneMark(syllable: String): Boolean {
            val lower = syllable.lowercase()
            return lower.any { TONE_CHARS.contains(it) }
        }

        fun extractVowelModifiers(text: String): Set<Char> {
            val mods = mutableSetOf<Char>()
            for (ch in text.lowercase()) {
                when (ch) {
                    'ă', 'ắ', 'ằ', 'ẳ', 'ẵ', 'ặ' -> mods.add('ă')
                    'â', 'ấ', 'ầ', 'ẩ', 'ẫ', 'ậ' -> mods.add('â')
                    'ê', 'ế', 'ề', 'ể', 'ễ', 'ệ' -> mods.add('ê')
                    'ô', 'ố', 'ồ', 'ổ', 'ỗ', 'ộ' -> mods.add('ô')
                    'ơ', 'ớ', 'ờ', 'ở', 'ỡ', 'ợ' -> mods.add('ơ')
                    'ư', 'ứ', 'ừ', 'ử', 'ữ', 'ự' -> mods.add('ư')
                    'đ' -> mods.add('đ')
                }
            }
            return mods
        }
    }

    private val lock = ReentrantLock()

    var asyncCandidateExecutionEnabled: Boolean = false
    private val candidateGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    val currentGenerationId: Long get() = candidateGeneration.get()
    fun nextGenerationId(): Long = candidateGeneration.incrementAndGet()

    private val candidateWorker = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "openkey-candidate-worker").apply { isDaemon = true }
    }

    fun submitCandidateTaskForGeneration(generationId: Long, computeBlock: () -> List<WordCandidate>) {
        if (generationId != candidateGeneration.get()) {
            return
        }
        if (asyncCandidateExecutionEnabled) {
            candidateWorker.execute {
                if (generationId != candidateGeneration.get()) {
                    return@execute
                }
                val candidates = computeBlock()
                if (generationId == candidateGeneration.get()) {
                    updateCandidates(candidates)
                }
            }
        } else {
            val candidates = computeBlock()
            if (generationId == candidateGeneration.get()) {
                updateCandidates(candidates)
            }
        }
    }

    @Volatile
    private var config = AutoWordingConfig()

    var isEnabled: Boolean
        get() = config.isEnabled
        set(value) {
            lock.withLock {
                _isEnabled = value
                config = config.copy(isEnabled = value)
            }
            if (!value) clearCandidates()
        }
    private var _isEnabled: Boolean = false

    var grammarRepairEnabled: Boolean
        get() = config.grammarRepairEnabled
        set(value) {
            lock.withLock {
                _grammarRepairEnabled = value
                config = config.copy(grammarRepairEnabled = value)
            }
        }
    private var _grammarRepairEnabled: Boolean = false

    var shorthandExpansionEnabled: Boolean
        get() = config.shorthandExpansionEnabled
        set(value) {
            lock.withLock {
                _shorthandExpansionEnabled = value
                config = config.copy(shorthandExpansionEnabled = value)
            }
        }
    private var _shorthandExpansionEnabled: Boolean = false

    var candidateSuggestionsEnabled: Boolean
        get() = config.candidateSuggestionsEnabled
        set(value) {
            lock.withLock {
                _candidateSuggestionsEnabled = value
                config = config.copy(candidateSuggestionsEnabled = value)
            }
            if (!value) clearCandidates()
        }
    private var _candidateSuggestionsEnabled: Boolean = false

    var nextWordPredictionEnabled: Boolean
        get() = config.nextWordPredictionEnabled
        set(value) {
            lock.withLock {
                config = config.copy(nextWordPredictionEnabled = value)
            }
        }

    var doubleSpacePeriodEnabled: Boolean
        get() = config.doubleSpacePeriodEnabled
        set(value) {
            lock.withLock {
                _doubleSpacePeriodEnabled = value
                config = config.copy(doubleSpacePeriodEnabled = value)
            }
        }
    private var _doubleSpacePeriodEnabled: Boolean = false

    fun syncConfig(
        isEnabled: Boolean,
        grammarRepair: Boolean,
        shorthandExpansion: Boolean,
        candidateSuggestions: Boolean,
        doubleSpacePeriod: Boolean = false
    ) {
        lock.withLock {
            this._isEnabled = isEnabled
            this._grammarRepairEnabled = grammarRepair
            this._shorthandExpansionEnabled = shorthandExpansion
            this._candidateSuggestionsEnabled = candidateSuggestions
            this._doubleSpacePeriodEnabled = doubleSpacePeriod
            this.config = AutoWordingConfig(
                isEnabled = isEnabled,
                grammarRepairEnabled = grammarRepair,
                shorthandExpansionEnabled = shorthandExpansion,
                candidateSuggestionsEnabled = candidateSuggestions,
                nextWordPredictionEnabled = true,
                doubleSpacePeriodEnabled = doubleSpacePeriod
            )
        }
        if (!isEnabled || !candidateSuggestions) clearCandidates()
    }

    var customShorthands: MutableMap<String, String>
        get() = lock.withLock { _customShorthands.toMutableMap() }
        set(value) { lock.withLock { _customShorthands = value.toMutableMap() } }
    private var _customShorthands: MutableMap<String, String> = mutableMapOf()

    val userFrequencies: Map<String, Int>
        get() = lock.withLock { _userFrequencies.toMap() }
    private val _userFrequencies: MutableMap<String, Int> = mutableMapOf()

    val activeCandidates: List<WordCandidate>
        get() = lock.withLock { _activeCandidates.toList() }
    val candidates: List<WordCandidate> get() = activeCandidates
    private var _activeCandidates: List<WordCandidate> = emptyList()

    var onCandidatesChanged: ((List<WordCandidate>) -> Unit)? = null
    private val candidatesListeners = java.util.concurrent.CopyOnWriteArrayList<(List<WordCandidate>) -> Unit>()

    fun addCandidatesListener(listener: (List<WordCandidate>) -> Unit) {
        if (!candidatesListeners.contains(listener)) {
            candidatesListeners.add(listener)
        }
    }

    fun removeCandidatesListener(listener: (List<WordCandidate>) -> Unit) {
        candidatesListeners.remove(listener)
    }

    fun recordCandidateAcceptance(text: String) {
        val clean = text.trim().lowercase()
        if (clean.isEmpty()) return
        lock.withLock {
            _userFrequencies[clean] = (_userFrequencies[clean] ?: 0) + 1
        }
    }

    fun resetLearnedFrequencies() {
        lock.withLock { _userFrequencies.clear() }
    }

    fun updateCandidates(candidates: List<WordCandidate>) {
        lock.withLock {
            if (_activeCandidates == candidates) return
            _activeCandidates = candidates
        }
        onCandidatesChanged?.invoke(candidates)
        for (listener in candidatesListeners) {
            listener(candidates)
        }
    }

    fun clearCandidates() {
        nextGenerationId()
        updateCandidates(emptyList())
    }

    fun expandShorthand(rawWord: String): String? {
        if (!isEnabled || !shorthandExpansionEnabled) return null
        if (rawWord.isEmpty()) return null

        val lower = rawWord.lowercase()
        val baseExpansion = lock.withLock { _customShorthands[lower] } ?: return null

        val isAllCaps = rawWord.length > 1 && rawWord.all { it.isUpperCase() }
        if (isAllCaps) {
            return baseExpansion.uppercase()
        }

        if (rawWord.first().isUpperCase()) {
            return baseExpansion.replaceFirstChar { it.uppercase() }
        }

        return baseExpansion
    }

    fun computeCandidates(
        currentSyllable: String,
        rawStem: String,
        previousWord: String? = null,
        languagePriority: LanguagePriority = LanguagePriority.VIETNAMESE_FIRST
    ): List<WordCandidate> {
        return computeCurrentWordCandidates(
            rawStem = rawStem,
            currentSyllable = currentSyllable,
            isWrongSpelling = false,
            languagePriority = languagePriority,
            previousWord = previousWord
        )
    }

    fun computeCurrentWordCandidates(
        rawStem: String,
        currentSyllable: String,
        isWrongSpelling: Boolean = false,
        languagePriority: LanguagePriority = LanguagePriority.VIETNAMESE_FIRST,
        previousWord: String? = null
    ): List<WordCandidate> {
        if (!isEnabled || !candidateSuggestionsEnabled) return emptyList()
        if (rawStem.isEmpty() && currentSyllable.isEmpty()) return emptyList()

        val dict = VietnameseDictionary.shared
        if (isWrongSpelling && dict.keepWords.contains(rawStem.lowercase())) {
            return emptyList()
        }

        val results = mutableListOf<String>()

        // 1. Unaccented stem lookup
        val stemSource = if (currentSyllable.isEmpty()) rawStem else currentSyllable
        val cleanStem = VietnameseDictionary.stripVietnameseDiacritics(stemSource).lowercase()
        val stemMatches = dict.stemToWords[cleanStem] ?: emptyList()
        for (m in stemMatches) {
            if (!results.contains(m)) results.add(m)
        }

        // 2. Transposition signature lookup
        val stemOnset = VietnameseDictionary.extractVietnameseOnset(cleanStem)
        val cleanRaw = rawStem.lowercase()
        val rawSig = cleanRaw.toCharArray().sorted().joinToString("")
        dict.telexSignatureToWords[rawSig]?.let { matches ->
            for (m in matches) {
                if (results.size >= 8) break
                val mOnset = VietnameseDictionary.extractVietnameseOnset(VietnameseDictionary.stripVietnameseDiacritics(m))
                if (!results.contains(m) && (stemOnset.isEmpty() || mOnset == stemOnset)) {
                    results.add(m)
                }
            }
        }

        // Strip trailing tone key if transposed
        if (results.size < 8 && cleanRaw.length > 2) {
            val tones = setOf('s', 'f', 'r', 'x', 'j', 'w', '1', '2', '3', '4', '5', '6', '7', '8', '9', '0')
            if (tones.contains(cleanRaw.last())) {
                val trimmed = cleanRaw.dropLast(1)
                val trimmedSig = trimmed.toCharArray().sorted().joinToString("")
                dict.telexSignatureToWords[trimmedSig]?.let { matches ->
                    for (m in matches) {
                        if (results.size >= 8) break
                        val mOnset = VietnameseDictionary.extractVietnameseOnset(VietnameseDictionary.stripVietnameseDiacritics(m))
                        if (!results.contains(m) && (stemOnset.isEmpty() || mOnset == stemOnset)) {
                            results.add(m)
                        }
                    }
                }
            }
        }

        // Boost ranking with user frequencies
        val freqs = lock.withLock { _userFrequencies.toMap() }
        val sortedByFreq = if (freqs.isEmpty()) {
            results
        } else {
            results.sortedByDescending { freqs[it.lowercase()] ?: 0 }
        }

        // Prioritize candidates preserving vowel modifiers present in currentSyllable
        val requiredModifiers = extractVowelModifiers(currentSyllable)
        val modifierRanked = if (requiredModifiers.isEmpty()) {
            sortedByFreq
        } else {
            val matching = sortedByFreq.filter { requiredModifiers.all { mod -> extractVowelModifiers(it).contains(mod) } }
            val nonMatching = sortedByFreq.filter { !requiredModifiers.all { mod -> extractVowelModifiers(it).contains(mod) } }
            matching + nonMatching
        }

        // Place candidates strictly equal to currentSyllable.lowercase() after distinct accented candidates
        val currentLower = currentSyllable.lowercase()
        val distinctAccented = mutableListOf<String>()
        val exactMatches = mutableListOf<String>()
        for (w in modifierRanked) {
            if (currentLower.isNotEmpty() && w.lowercase() == currentLower) {
                exactMatches.add(w)
            } else {
                distinctAccented.add(w)
            }
        }
        val vietnameseSorted = if (distinctAccented.isNotEmpty() && !hasToneMark(currentSyllable)) {
            distinctAccented + exactMatches
        } else {
            exactMatches + distinctAccented
        }

        val formatCase: (String) -> String = { w ->
            when {
                rawStem.length >= 2 && rawStem.all { it.isUpperCase() } -> w.uppercase()
                (rawStem.isNotEmpty() && rawStem.first().isUpperCase()) || (currentSyllable.isNotEmpty() && currentSyllable.first().isUpperCase()) -> w.replaceFirstChar { it.uppercase() }
                else -> w
            }
        }

        val spatialTarget = if (currentLower.isEmpty()) cleanRaw else currentLower
        val spatialMatches = if (!dict.isValidVietnameseSyllable(spatialTarget) && !dict.isValidVietnameseSyllable(cleanRaw) && cleanRaw.length >= 3) {
            dict.findVietnameseSpatialCandidates(cleanRaw, currentLower, previousWord, 3)
        } else {
            emptyList()
        }
        val formattedSpatial = spatialMatches.map { formatCase(it) }

        val vietnameseWithSpatial = mutableListOf<String>()
        for (sp in formattedSpatial) {
            if (!vietnameseWithSpatial.contains(sp)) {
                vietnameseWithSpatial.add(sp)
            }
        }
        for (vn in vietnameseSorted) {
            val formattedVn = formatCase(vn)
            if (!vietnameseWithSpatial.contains(formattedVn)) {
                vietnameseWithSpatial.add(formattedVn)
            }
        }

        val engCandidates = dict.computeEnglishCandidates(rawStem, 3).toMutableList()
        if (engCandidates.size < 3) {
            val bridge = spellCheckerBridge?.suggest(rawStem, 3 - engCandidates.size) ?: emptyList()
            for (b in bridge) {
                if (!engCandidates.contains(b)) engCandidates.add(b)
                if (engCandidates.size >= 3) break
            }
        }
        val combinedTexts = mutableListOf<String>()

        if (languagePriority == LanguagePriority.ENGLISH_FIRST) {
            if (engCandidates.isNotEmpty()) {
                combinedTexts.add(engCandidates.first())
            }
            for (vn in vietnameseWithSpatial) if (!combinedTexts.contains(vn)) combinedTexts.add(vn)
            for (eng in engCandidates.drop(1)) if (!combinedTexts.contains(eng)) combinedTexts.add(eng)
        } else {
            for (vn in vietnameseWithSpatial.take(2)) if (!combinedTexts.contains(vn)) combinedTexts.add(vn)
            for (eng in engCandidates) if (!combinedTexts.contains(eng)) combinedTexts.add(eng)
            for (vn in vietnameseWithSpatial.drop(2)) if (!combinedTexts.contains(vn)) combinedTexts.add(vn)
        }

        val typedText = rawStem.takeIf { it !in combinedTexts && shouldOfferTypedText(cleanRaw, currentLower, languagePriority) }
        if (combinedTexts.isEmpty() && typedText == null) return emptyList()

        val replaceLen = if (currentSyllable.isEmpty()) rawStem.length else currentSyllable.length
        val texts = if (typedText == null) combinedTexts.take(3) else combinedTexts.take(2) + typedText
        return texts.mapIndexed { idx, text ->
            val isEng = engCandidates.contains(text)
            val isSpatial = formattedSpatial.contains(text)
            val kind = when {
                text == typedText -> CandidateKind.TYPED_TEXT
                isSpatial -> CandidateKind.CORRECTION
                isEng -> CandidateKind.CORRECTION
                isWrongSpelling -> CandidateKind.CORRECTION
                stemMatches.any { it.equals(text, ignoreCase = true) } -> CandidateKind.STEM_COMPLETION
                else -> CandidateKind.CORRECTION
            }
            WordCandidate(id = idx, text = text, kind = kind, replaceLength = replaceLen)
        }
    }

    /**
     * True when word end will keep the syllable although the user may have meant the letters, as in `teens` and `tến`.
     * Common Vietnamese words, and syllables still waiting for their tone, qualify only after an English word.
     */
    private fun shouldOfferTypedText(typed: String, composed: String, priority: LanguagePriority): Boolean {
        val dict = VietnameseDictionary.shared
        if (typed == composed || typed.any { it !in 'a'..'z' } || typed.startsWith("dd")) return false
        if (dict.isEnglishWord(typed) || !dict.isValidVietnameseSyllable(composed)) return false
        if (priority == LanguagePriority.ENGLISH_FIRST) return true
        val stem = VietnameseDictionary.canonicalTelexKey(composed)
        return dict.stemToWords[VietnameseDictionary.stripVietnameseDiacritics(composed)].orEmpty().none { word ->
            val isCommon = (VietnameseDictionaryCorpus.priorityMap[word] ?: 0) > SpatialScoringWeights.DEFAULT_PRIORITY
            isCommon && (word == composed || (!hasToneMark(composed) && VietnameseDictionary.canonicalTelexKey(word).dropLast(1) == stem))
        }
    }

    fun computeNextWordCandidates(previousWord: String): List<WordCandidate> {
        if (!isEnabled || !candidateSuggestionsEnabled) return emptyList()
        val cleanPrev = previousWord.trim().lowercase()
        if (cleanPrev.isEmpty()) return emptyList()

        val dict = VietnameseDictionary.shared
        val continuations = dict.compoundBigrams[cleanPrev] ?: dict.englishNextWordBigrams[cleanPrev] ?: return emptyList()
        if (continuations.isEmpty()) return emptyList()

        val pool = continuations.take(8)
        val freqs = lock.withLock { _userFrequencies.toMap() }
        val sortedPool = if (freqs.isEmpty()) {
            pool
        } else {
            pool.sortedByDescending { freqs[it.lowercase()] ?: 0 }
        }

        return sortedPool.take(3).mapIndexed { idx, continuation ->
            WordCandidate(id = idx, text = continuation, kind = CandidateKind.NEXT_WORD, replaceLength = 0)
        }
    }

    fun repairPhonotacticCluster(
        typingWord: UIntArray,
        index: Int,
        vowelStartIndex: Int,
        vowelEndIndex: Int,
        vowelCount: Int,
        isInsertingMark: Boolean
    ): Boolean {
        if (!isEnabled || !grammarRepairEnabled) return false
        return repairPhonotacticClusterCore(
            typingWord = typingWord,
            index = index,
            vowelStartIndex = vowelStartIndex,
            vowelEndIndex = vowelEndIndex,
            isInsertingMark = isInsertingMark,
            allowClusterRules1And2 = true
        )
    }

    fun interceptBeforeKeyEvent(
        keyCode: UShort,
        preContext: OKWordContext
    ): HookSnapshot? {
        if (!isEnabled || !shorthandExpansionEnabled) return null
        if (keyCode != KEY_SPACE) return null
        if (preContext.spaceCount != 0 || preContext.charCount <= 0 || preContext.composedWord.isEmpty()) {
            return null
        }

        val expanded = expandShorthand(preContext.composedWord) ?: return null
        val fullText = "$expanded "
        val chars = fullText.map { it.code.toUShort() }
        val bs = preContext.charCount.coerceAtMost(32)

        if (candidateSuggestionsEnabled) {
            val nextCands = computeNextWordCandidates(expanded)
            updateCandidates(nextCands)
        }

        return HookSnapshot(
            code = HookCodeState.WILL_PROCESS,
            backspaceCount = bs,
            newCharCount = chars.size,
            extCode = 4,
            shouldSendControlKey = false,
            utf16Chars = chars
        )
    }

    fun didProcessKeyEvent(
        keyCode: UShort,
        snapshot: HookSnapshot,
        preContext: OKWordContext,
        postContext: OKWordContext
    ) {
        val genId = nextGenerationId()

        if (!isEnabled || !candidateSuggestionsEnabled) {
            clearCandidates()
            return
        }

        if (snapshot.code == HookCodeState.RESTORE || snapshot.code == HookCodeState.RESTORE_AND_START_NEW_SESSION) {
            clearCandidates()
            return
        }

        if (keyCode == KEY_SPACE) {
            if (preContext.composedWord.isNotEmpty()) {
                val word = preContext.composedWord
                submitCandidateTaskForGeneration(genId) {
                    computeNextWordCandidates(word)
                }
            } else {
                clearCandidates()
            }
            return
        }

        fun updateLiveCandidates() {
            val capturedPriority = VietnameseEngine.effectiveLanguagePriority()
            val capturedPrevWord = VietnameseEngine.lastPreviousWord()
            submitCandidateTaskForGeneration(genId) {
                if (postContext.spaceCount == 0 && postContext.charCount > 0 &&
                    (postContext.rawKeystrokes.length >= 1 || postContext.composedWord.length >= 1)
                ) {
                    computeCurrentWordCandidates(
                        rawStem = postContext.rawKeystrokes,
                        currentSyllable = postContext.composedWord,
                        isWrongSpelling = postContext.isWrongSpelling,
                        languagePriority = capturedPriority,
                        previousWord = capturedPrevWord
                    )
                } else {
                    emptyList()
                }
            }
        }

        if (keyCode == KEY_DELETE) {
            updateLiveCandidates()
            return
        }

        if (postContext.isBreakKey || postContext.charCount == 0) {
            clearCandidates()
            return
        }

        updateLiveCandidates()
    }

    fun didProcessEnglishKeyEvent(
        charCode: Int,
        isBackspace: Boolean,
        composingWord: String,
        previousWord: String,
        wordStartOk: Boolean = true
    ): Pair<Int, String>? {
        val dict = VietnameseDictionary.shared
        val isBreak = charCode == VietnameseData.KEY_SPACE.toInt() ||
                charCode == VietnameseData.KEY_COMMA.toInt() ||
                charCode == VietnameseData.KEY_DOT.toInt() ||
                charCode == VietnameseData.KEY_RETURN.toInt() ||
                charCode == ','.code || charCode == '.'.code || charCode == '!'.code ||
                charCode == '?'.code || charCode == ';'.code || charCode == ':'.code ||
                charCode == ' '.code

        if (isBreak) {
            val isSpaceKey = charCode == VietnameseData.KEY_SPACE.toInt() || charCode == ' '.code
            val breakChar = when (charCode) {
                VietnameseData.KEY_SPACE.toInt(), ' '.code -> " "
                VietnameseData.KEY_COMMA.toInt(), ','.code -> ","
                VietnameseData.KEY_DOT.toInt(), '.'.code -> "."
                '!'.code -> "!"
                '?'.code -> "?"
                ';'.code -> ";"
                ':'.code -> ":"
                else -> ""
            }
            val lower = composingWord.lowercase().trim()
            if (lower.isEmpty()) {
                clearCandidates()
                return null
            }

            if (isSpaceKey && wordStartOk && isEnabled && shorthandExpansionEnabled) {
                val expanded = expandShorthand(composingWord)
                if (expanded != null) {
                    val replacement = expanded + breakChar
                    val genId = nextGenerationId()
                    if (candidateSuggestionsEnabled) {
                        submitCandidateTaskForGeneration(genId) { computeNextWordCandidates(expanded) }
                    } else {
                        clearCandidates()
                    }
                    return Pair(composingWord.length, replacement)
                }
            }

            val decision = WordEndPolicy.decide(
                WordEndInput(
                    typed = composingWord, vietnameseLayout = false, grammar = isEnabled && grammarRepairEnabled,
                    context = WordContext(
                        previousWords = if (previousWord.isEmpty()) emptyList() else listOf(
                            PreviousWordEntry(previousWord, previousWord, emptyList(), emptyList(), wasRestoredToEnglish = true)
                        ),
                        wordStartOk = wordStartOk
                    )
                ), dict
            )
            if (decision is WordEndDecision.Correct) {
                val finalWord = decision.text
                val replacement = finalWord + breakChar
                val genId = nextGenerationId()
                if (isEnabled && candidateSuggestionsEnabled) {
                    submitCandidateTaskForGeneration(genId) { computeNextWordCandidates(finalWord) }
                } else {
                    clearCandidates()
                }
                return Pair(composingWord.length, replacement)
            } else {
                val genId = nextGenerationId()
                if (isEnabled && candidateSuggestionsEnabled) {
                    submitCandidateTaskForGeneration(genId) { computeNextWordCandidates(composingWord) }
                } else {
                    clearCandidates()
                }
                return null
            }
        }

        if (!isEnabled || !candidateSuggestionsEnabled) {
            clearCandidates()
            return null
        }

        if (isBackspace) {
            if (composingWord.isEmpty()) {
                clearCandidates()
            } else {
                updateEnglishCandidates(composingWord)
            }
            return null
        }

        // Letter input
        updateEnglishCandidates(composingWord)
        return null
    }

    private fun updateEnglishCandidates(stem: String) {
        if (!isEnabled || !candidateSuggestionsEnabled) {
            clearCandidates()
            return
        }
        val genId = nextGenerationId()
        submitCandidateTaskForGeneration(genId) {
            val dict = VietnameseDictionary.shared
            val cands = dict.computeEnglishCandidates(stem, 3).toMutableList()
            if (cands.size < 3) {
                val bridge = spellCheckerBridge?.suggest(stem, 3 - cands.size) ?: emptyList()
                for (b in bridge) {
                    if (!cands.contains(b)) cands.add(b)
                    if (cands.size >= 3) break
                }
            }
            cands.take(3).mapIndexed { idx, txt ->
                WordCandidate(id = idx, text = txt, kind = CandidateKind.STEM_COMPLETION, replaceLength = stem.length)
            }
        }
    }
}
