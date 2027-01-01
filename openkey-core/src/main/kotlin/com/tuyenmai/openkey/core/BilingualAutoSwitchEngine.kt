package com.tuyenmai.openkey.core

data class PreviousWordEntry(
    var rawString: String,
    var composedString: String,
    var rawKeys: List<UInt>,
    var composedWord: List<UInt>,
    var wasRestoredToEnglish: Boolean,
    var trailingSpaces: Int = 1
)

object BilingualAutoSwitchEngine {

    fun stringToTargetKeys(str: String): List<UInt> {
        val keys = mutableListOf<UInt>()
        for (ch in str) {
            val mapping = VietnameseData.charToKeyCode(ch)
            val keyCode = mapping.first
            val caps = mapping.second
            if (keyCode != KEY_EMPTY.toInt()) {
                keys.add(keyCode.toUInt() or (if (caps != 0) CAPS_MASK else 0u))
            } else {
                keys.add(ch.code.toUInt() or PURE_CHARACTER_MASK)
            }
        }
        return keys
    }

    private fun keysToString(keys: List<UInt>): String {
        val sb = StringBuilder()
        for (k in keys) {
            val c = VietnameseData.keyCodeToCharacter(k)
            if (c != 0.toUShort()) sb.append(c.toInt().toChar())
        }
        return sb.toString()
    }

    fun effectiveLanguagePriority(state: VietnameseEngineState): LanguagePriority {
        val last = state.previousWords.lastOrNull()
        if (last != null) {
            return if (last.wasRestoredToEnglish) LanguagePriority.ENGLISH_FIRST else LanguagePriority.VIETNAMESE_FIRST
        }
        if (state.consecutiveEnglishWordCount > 0) return LanguagePriority.ENGLISH_FIRST
        return if (state.vLanguage == 1) LanguagePriority.VIETNAMESE_FIRST else LanguagePriority.ENGLISH_FIRST
    }

    /** Runs [WordEndPolicy] on the finished word and applies the decision. True when the text on screen changes. */
    fun evaluateWordBreakRestore(
        state: VietnameseEngineState,
        breakKeyCode: UShort,
        handleCode: Int
    ): Boolean {
        if (state.index <= 0 || state.stateIndex <= 0) return false
        val dict = VietnameseDictionary.shared
        val typedKeys = state.rawKeyStates.slice(0 until state.rawStateIndex)
        val input = wordEndInput(state, breakKeyCode, typedKeys)
        val decision = WordEndPolicy.decide(input, dict)

        val endsLock = when (decision) {
            WordEndDecision.Keep(KeepReason.LOCKED) -> breakKeyCode == KEY_SPACE
            WordEndDecision.Keep(KeepReason.ABBREVIATION) -> false
            else -> true
        }
        if (endsLock) state.wordEndUndo.unlock()

        return when (decision) {
            is WordEndDecision.Keep -> {
                when (decision.reason) {
                    KeepReason.ABBREVIATION, KeepReason.LOCKED -> {
                        // The kept word is not recorded, so older entries no longer describe the text adjacent to the cursor.
                        if (decision.reason == KeepReason.ABBREVIATION) endSentenceStart(state, breakKeyCode)
                        state.previousWords.clear()
                        state.consecutiveEnglishWordCount = 0
                    }
                    KeepReason.DOUBLED_TONE_KEY -> if (breakKeyCode == KEY_SPACE) recordTrailingEscape(state, input.composed, typedKeys)
                    KeepReason.NO_BETTER_TEXT -> {
                        endSentenceStart(state, breakKeyCode)
                        recordWordInSlidingWindow(state, breakKeyCode, input, typedKeys, dict)
                    }
                }
                false
            }
            is WordEndDecision.CollapseDuplicate -> emitDuplicateCollapse(state, breakKeyCode, handleCode)
            is WordEndDecision.CorrectPair -> emitPairCorrection(state, decision, breakKeyCode, handleCode)
            is WordEndDecision.Correct -> emitWord(state, stringToTargetKeys(decision.text), decision.precedingWords, breakKeyCode, handleCode, dict)
            is WordEndDecision.Restore -> {
                val keys = when (decision.source) {
                    RestoreSource.TYPED -> typedKeys
                    RestoreSource.TYPED_WITHOUT_LAST_KEY -> typedKeys.dropLast(1)
                    RestoreSource.ACCEPTED -> state.keyStates.slice(0 until state.stateIndex)
                }
                emitWord(state, keys, decision.precedingWords, breakKeyCode, handleCode, dict)
            }
        }
    }

    private fun wordEndInput(state: VietnameseEngineState, breakKeyCode: UShort, typedKeys: List<UInt>): WordEndInput {
        val settings = AutoWordingEngine.shared
        return WordEndInput(
            typed = keysToString(typedKeys),
            accepted = keysToString(state.keyStates.slice(0 until state.stateIndex)),
            composed = state.getComposedWordInternal(),
            breakKey = breakKeyCode,
            breakShifted = state.isCaps,
            bilingual = state.vBilingualAutoRestore != 0,
            grammar = !settings.isEnabled || settings.grammarRepairEnabled,
            lockedWord = state.wordEndUndo.lockedWord,
            telex = telexTrace(state, typedKeys),
            context = WordContext(
                previousWords = state.previousWords,
                englishRun = state.consecutiveEnglishWordCount,
                priority = effectiveLanguagePriority(state),
                wordStartOk = state.wordStartOk,
                startsSentence = state.sentenceEndedWithPunctuation && settings.isEnabled && settings.grammarRepairEnabled,
                followsSplitContraction = followsSplitContraction(state)
            )
        )
    }

    private fun telexTrace(state: VietnameseEngineState, typedKeys: List<UInt>): TelexTrace {
        val word = state.typingWord.slice(0 until state.index)
        val vowelKeys = setOf(KEY_A, KEY_E, KEY_I, KEY_O, KEY_U, KEY_Y)
        fun isStrokeD(char: UInt) = (char and CHAR_MASK).toUShort() == KEY_D && char.hasCircumflexOrStroke
        // `f`, `j`, `w` and `z` are not Vietnamese consonants, so `ddtj` is a slip for `đạt`.
        val foreignKeys = setOf(KEY_F, KEY_J, KEY_W, KEY_Z)
        val isStrokeDInitialism = word.size >= 2 && isStrokeD(word.first()) && word.none { (it and CHAR_MASK).toUShort() in foreignKeys }
        val lastKeys = typedKeys.takeLast(2).map { (it and CHAR_MASK).toUShort() }
        return TelexTrace(
            capsKeyCount = typedKeys.count { (it and CAPS_MASK) != 0u },
            hasDiacritic = word.any { it.hasAnyDiacritic },
            onlyTelexTones = state.vInputType == 0 && word.none { it.hasCircumflexOrStroke || it.hasHornOrBreve },
            isStrokeAbbreviation = word.none { (it and CHAR_MASK).toUShort() in vowelKeys } &&
                (isStrokeDInitialism || (word.any(::isStrokeD) && word.count { it.isCaps } >= 2)),
            endsWithDoubledToneKey = typedKeys.size >= 3 && lastKeys[0] == lastKeys[1] && state.isMarkKey(lastKeys[1]),
            droppedKey = state.droppedKeys.isNotEmpty(),
            spellingLocked = state.tempDisableKey,
            hasDigitPrefix = state.hasDigitPrefix,
            quickConsonant = state.vQuickConsonant != 0
        )
    }

    private fun endSentenceStart(state: VietnameseEngineState, breakKeyCode: UShort) {
        if (breakKeyCode == KEY_SPACE) state.sentenceEndedWithPunctuation = false
    }

    private fun emitWord(
        state: VietnameseEngineState, keys: List<UInt>, precedingWords: Int,
        breakKeyCode: UShort, handleCode: Int, dict: VietnameseDictionary
    ): Boolean {
        endSentenceStart(state, breakKeyCode)
        return if (precedingWords > 0) emitLookbackRewrite(state, keys, state.previousWords.size - precedingWords, breakKeyCode, handleCode)
        else emitHookReplacement(state, handleCode, keys, breakKeyCode, dict)
    }

    /**
     * Captures the span a conversion is about to replace, starting at preceding word [startIdx]; must run before the
     * conversion mutates [state]. Null when the original span would not fit the output buffer.
     */
    private fun captureWordEnd(state: VietnameseEngineState, startIdx: Int = state.previousWords.size): WordEndUndo? {
        val preceding = state.previousWords.drop(startIdx).joinToString("") { it.composedString + " " }
        if (preceding.length + state.index > state.hookOutput.charData.size) return null
        val keyStates = state.keyStates.slice(0 until state.stateIndex)
        return WordEndUndo(
            before = preceding + state.getComposedWordInternal(), after = "",
            rawWord = keysToString(keyStates), wordStartOk = state.wordStartOk,
            engine = EngineWordSnapshot(
                typingWord = state.typingWord.slice(0 until state.index),
                keyStates = keyStates,
                previousWords = state.previousWords.map { it.copy() },
                typingStateCount = state.typingStates.size
            )
        )
    }

    /** Arms [captured] with the emitted output; a break key that commits no character cannot be undone by backspace. */
    private fun armWordEndUndo(state: VietnameseEngineState, captured: WordEndUndo?, breakKeyCode: UShort) {
        val separator = VietnameseData.keyCodeToCharacter(breakKeyCode.toUInt() or (if (state.isCaps) CAPS_MASK else 0u))
        if (captured == null || separator == 0.toUShort()) return
        state.wordEndUndo.arm(
            WordEndUndo(
                before = captured.before, after = state.pendingOutputText() + separator.toInt().toChar(),
                rawWord = captured.rawWord, wordStartOk = captured.wordStartOk, engine = captured.engine
            )
        )
    }

    private fun recordTrailingEscape(state: VietnameseEngineState, composed: String, fullKeys: List<UInt>) {
        state.previousWords.add(
            PreviousWordEntry(
                rawString = composed, composedString = composed,
                rawKeys = fullKeys.dropLast(1), composedWord = state.typingWord.slice(0 until state.index),
                wasRestoredToEnglish = true
            )
        )
        if (state.previousWords.size > 2) state.previousWords.removeAt(0)
        state.consecutiveEnglishWordCount++
    }

    private fun emitDuplicateCollapse(state: VietnameseEngineState, breakKeyCode: UShort, handleCode: Int): Boolean {
        val prev = state.previousWords.last()
        val targetWord = prev.rawString
        val totalBs = prev.composedString.length + 1 + state.index
        val keys = stringToTargetKeys(targetWord)
        val captured = captureWordEnd(state, state.previousWords.size - 1)
        state.hookOutput.code = handleCode
        state.hookOutput.backspaceCount = totalBs.coerceAtMost(255)
        state.hookOutput.newCharCount = keys.size.coerceAtMost(state.maxBuff)
        for (i in 0 until state.hookOutput.newCharCount) {
            val k = keys[i]
            state.hookOutput.charData[state.hookOutput.newCharCount - 1 - i] = if ((k and PURE_CHARACTER_MASK) != 0u) k else state.GET(k)
            state.typingWord[i] = k
            state.keyStates[i] = k
        }
        state.index = state.hookOutput.newCharCount
        state.stateIndex = state.index
        armWordEndUndo(state, captured, breakKeyCode)
        state.previousWords[state.previousWords.size - 1].composedString = targetWord
        state.previousWords[state.previousWords.size - 1].wasRestoredToEnglish = true
        state.tempDisableKey = false
        return true
    }

    private fun emitPairCorrection(
        state: VietnameseEngineState, pair: WordEndDecision.CorrectPair, breakKeyCode: UShort, handleCode: Int
    ): Boolean {
        val (finalPrev, finalCur) = pair
        val combined = "$finalPrev $finalCur"
        val totalBs = state.index + 1 + state.previousWords.last().composedString.length
        val keys = stringToTargetKeys(combined)
        val captured = captureWordEnd(state, state.previousWords.size - 1)

        state.hookOutput.code = handleCode
        state.hookOutput.backspaceCount = totalBs.coerceAtMost(255)
        state.hookOutput.newCharCount = keys.size.coerceAtMost(state.maxBuff)
        for (i in 0 until state.hookOutput.newCharCount) {
            val k = keys[i]
            state.hookOutput.charData[state.hookOutput.newCharCount - 1 - i] = if ((k and PURE_CHARACTER_MASK) != 0u) k else state.GET(k)
        }
        armWordEndUndo(state, captured, breakKeyCode)
        state.previousWords[state.previousWords.size - 1].composedString = finalPrev
        state.previousWords[state.previousWords.size - 1].rawString = finalPrev
        state.previousWords.add(
            PreviousWordEntry(
                rawString = finalCur, composedString = finalCur,
                rawKeys = stringToTargetKeys(finalCur), composedWord = stringToTargetKeys(finalCur),
                wasRestoredToEnglish = true
            )
        )
        if (state.previousWords.size > 2) state.previousWords.removeAt(0)
        state.consecutiveEnglishWordCount++
        state.startNewSessionInternal()
        state.tempDisableKey = false
        return true
    }

    private val SPLIT_AUX_SUFFIXES = setOf("ve", "s", "d", "t")

    private fun followsSplitContraction(state: VietnameseEngineState): Boolean {
        val previous = state.previousWords.lastOrNull() ?: return false
        val suffix = previous.rawString.lowercase()
        if (previous.trailingSpaces != 1 || suffix !in SPLIT_AUX_SUFFIXES) return false
        val ts = state.typingStates
        if (ts.size < 4) return false
        val spaceState = ts[ts.size - 1]
        val quoteState = ts[ts.size - 3]
        val stemState = ts[ts.size - 4]
        val isSpace = spaceState.firstOrNull() == KEY_SPACE.toUInt()
        val isUnshiftedQuote = quoteState.size == 1 &&
            (quoteState[0] and CHAR_MASK).toUShort() == KEY_QUOTE &&
            (quoteState[0] and CAPS_MASK) == 0u
        val isWordStem = stemState.isNotEmpty() &&
            stemState[0] != KEY_SPACE.toUInt() &&
            !state.charKeyCode.contains((stemState[0] and CHAR_MASK).toUShort())
        if (!isSpace || !isUnshiftedQuote || !isWordStem) return false
        return suffix != "t" || (stemState.last() and CHAR_MASK).toUShort() == KEY_N
    }

    private fun emitLookbackRewrite(
        state: VietnameseEngineState, curKeys: List<UInt>, startIdx: Int, breakKeyCode: UShort, handleCode: Int
    ): Boolean {
        val captured = captureWordEnd(state, startIdx)
        val newlyRestoredPrev = (startIdx until state.previousWords.size).count { !state.previousWords[it].wasRestoredToEnglish }
        var totalBackspace = state.index
        val combinedRawKeys = mutableListOf<UInt>()
        for (idx in startIdx until state.previousWords.size) {
            totalBackspace += state.previousWords[idx].composedString.length + 1
            combinedRawKeys.addAll(state.previousWords[idx].rawKeys)
            combinedRawKeys.add(KEY_SPACE.toUInt())
            state.previousWords[idx].wasRestoredToEnglish = true
            state.previousWords[idx].composedString = state.previousWords[idx].rawString
        }
        combinedRawKeys.addAll(curKeys)

        state.hookOutput.code = handleCode
        state.hookOutput.backspaceCount = totalBackspace.coerceAtMost(255)
        state.hookOutput.newCharCount = combinedRawKeys.size
        for (i in 0 until combinedRawKeys.size) {
            val k = combinedRawKeys[i]
            state.hookOutput.charData[combinedRawKeys.size - 1 - i] = when {
                k == KEY_SPACE.toUInt() -> 0x20u or PURE_CHARACTER_MASK
                (k and PURE_CHARACTER_MASK) != 0u -> k
                else -> state.GET(k)
            }
        }
        armWordEndUndo(state, captured, breakKeyCode)
        for (i in 0 until curKeys.size.coerceAtMost(state.maxBuff)) {
            state.typingWord[i] = curKeys[i]; state.keyStates[i] = curKeys[i]
        }
        state.index = curKeys.size.coerceAtMost(state.maxBuff)
        state.stateIndex = state.index
        state.tempDisableKey = false

        val restoredStr = keysToString(curKeys)
        state.previousWords.add(PreviousWordEntry(rawString = restoredStr, composedString = restoredStr, rawKeys = curKeys, composedWord = curKeys, wasRestoredToEnglish = true))
        if (state.previousWords.size > 2) state.previousWords.removeAt(0)
        state.consecutiveEnglishWordCount += newlyRestoredPrev + 1
        return true
    }

    private fun emitHookReplacement(
        state: VietnameseEngineState, handleCode: Int, targetKeys: List<UInt>,
        breakKeyCode: UShort, dict: VietnameseDictionary
    ): Boolean {
        val captured = captureWordEnd(state)
        state.hookOutput.code = handleCode
        state.hookOutput.backspaceCount = state.index
        state.hookOutput.newCharCount = targetKeys.size.coerceAtMost(state.maxBuff)
        for (i in 0 until state.hookOutput.newCharCount) {
            val tk = targetKeys[i]
            state.typingWord[i] = tk
            state.keyStates[i] = tk
            state.hookOutput.charData[state.hookOutput.newCharCount - 1 - i] = if ((tk and PURE_CHARACTER_MASK) != 0u) tk else state.GET(tk)
        }
        state.index = state.hookOutput.newCharCount
        state.stateIndex = state.index
        state.tempDisableKey = false

        val targetStr = keysToString(targetKeys)
        armWordEndUndo(state, captured, breakKeyCode)

        val isEng = dict.isEnglishWord(targetStr.lowercase()) || dict.englishContractionGrammar.values.contains(targetStr) || targetStr == "I"
        if (breakKeyCode == KEY_SPACE) {
            state.previousWords.add(
                PreviousWordEntry(rawString = targetStr, composedString = targetStr, rawKeys = targetKeys, composedWord = targetKeys, wasRestoredToEnglish = isEng && state.vBilingualAutoRestore != 0)
            )
            if (state.previousWords.size > 2) state.previousWords.removeAt(0)
            if (isEng && state.vBilingualAutoRestore != 0) {
                state.consecutiveEnglishWordCount++
            } else {
                state.consecutiveEnglishWordCount = 0
            }
        } else {
            state.previousWords.clear()
            if (state.vBilingualAutoRestore != 0 && breakKeyCode == VietnameseData.KEY_COMMA && (isEng || !state.wordStartOk)) {
                state.consecutiveEnglishWordCount += 1
            } else if (breakKeyCode != VietnameseData.KEY_COMMA || !isEng || state.vBilingualAutoRestore == 0) {
                state.consecutiveEnglishWordCount = 0
            }
        }
        return true
    }

    private fun recordWordInSlidingWindow(
        state: VietnameseEngineState, breakKeyCode: UShort, input: WordEndInput, typedKeys: List<UInt>, dict: VietnameseDictionary
    ) {
        val composed = input.composed
        val composedLower = composed.lowercase()
        val fullRawLower = input.typed.lowercase()
        val hasAnyDiacritic = input.telex.hasDiacritic
        val vietnameseShorthandSet = setOf("ko", "dc", "vs", "vk", "ck", "mk", "nt", "nc", "bt", "bh", "uk", "uh", "ak", "ah")
        val isUnaccentedNonVn = !hasAnyDiacritic && composedLower.length >= 2 && !dict.isValidVietnameseSyllable(composedLower) && !vietnameseShorthandSet.contains(composedLower)
        val alreadyInEng = state.previousWords.lastOrNull()?.wasRestoredToEnglish == true || state.consecutiveEnglishWordCount > 0
        val isComposedEng = (dict.isEnglishWord(composedLower) && !hasAnyDiacritic && (!dict.isValidVietnameseSyllable(composedLower) || dict.englishPriorityWords.contains(composedLower) || alreadyInEng)) || composed == "I" || isUnaccentedNonVn
        val isEng = isComposedEng || (dict.isEnglishWord(fullRawLower) && !hasAnyDiacritic && (!dict.isValidVietnameseSyllable(composedLower) || dict.englishPriorityWords.contains(fullRawLower) || alreadyInEng))
        if (breakKeyCode == KEY_SPACE) {
            state.previousWords.add(
                PreviousWordEntry(
                    rawString = if (isComposedEng) composed else input.typed,
                    composedString = composed,
                    rawKeys = if (isComposedEng) state.keyStates.slice(0 until state.stateIndex) else typedKeys,
                    composedWord = state.typingWord.slice(0 until state.index),
                    wasRestoredToEnglish = isEng && state.vBilingualAutoRestore != 0
                )
            )
            if (state.previousWords.size > 2) repeat(state.previousWords.size - 2) { state.previousWords.removeAt(0) }
            if (isEng && state.vBilingualAutoRestore != 0) {
                state.consecutiveEnglishWordCount += 1
            } else {
                state.consecutiveEnglishWordCount = 0
            }
        } else {
            state.previousWords.clear()
            if (state.vBilingualAutoRestore != 0 && breakKeyCode == VietnameseData.KEY_COMMA && (isEng || !state.wordStartOk)) {
                state.consecutiveEnglishWordCount += 1
            } else {
                state.consecutiveEnglishWordCount = 0
            }
        }
    }

    fun handleSingleBackspaceUndo(state: VietnameseEngineState): Boolean {
        val undo = state.wordEndUndo.take() ?: return false
        val engine = undo.engine ?: return false
        for (i in 0 until state.maxBuff) {
            state.typingWord[i] = engine.typingWord.getOrElse(i) { KEY_EMPTY.toUInt() }
            state.keyStates[i] = engine.keyStates.getOrElse(i) { KEY_EMPTY.toUInt() }
        }
        for (i in state.rawKeyStates.indices) state.rawKeyStates[i] = engine.keyStates.getOrElse(i) { KEY_EMPTY.toUInt() }
        state.index = engine.typingWord.size
        state.stateIndex = engine.keyStates.size
        state.rawStateIndex = engine.keyStates.size
        state.droppedKeys.clear()
        state.spaceCount = 0
        state.specialChar.clear()
        while (state.typingStates.size > engine.typingStateCount) state.typingStates.removeLast()
        state.previousWords.clear()
        state.previousWords.addAll(engine.previousWords)
        state.consecutiveEnglishWordCount = 0
        state.wordStartOk = undo.wordStartOk
        state.wordEndUndo.lock(undo.rawWord)
        state.tempDisableKey = false
        if (state.vCheckSpelling != 0) state.checkSpelling()
        state.restartWordLog()

        state.hookOutput.code = HookCodeState.WILL_PROCESS
        state.hookOutput.backspaceCount = undo.after.length
        state.hookOutput.newCharCount = undo.before.length
        state.hookOutput.extCode = 2
        for (i in undo.before.indices) {
            state.hookOutput.charData[undo.before.length - 1 - i] = undo.before[i].code.toUInt() or PURE_CHARACTER_MASK
        }
        return true
    }

    /** Shorthand expansion bypasses [evaluateWordBreakRestore], so it arms its own record. Call before clearing [state]. */
    fun armExpansionUndo(state: VietnameseEngineState, expandedText: String) {
        val captured = captureWordEnd(state) ?: return
        state.wordEndUndo.arm(
            WordEndUndo(
                before = captured.before, after = expandedText, rawWord = captured.rawWord,
                wordStartOk = captured.wordStartOk, engine = captured.engine
            )
        )
    }

    fun handleDoubleSpacePeriod(state: VietnameseEngineState): Boolean {
        val aw = AutoWordingEngine.shared
        if (!aw.isEnabled || !aw.doubleSpacePeriodEnabled) return false
        if (state.spaceCount != 1 || state.specialChar.isNotEmpty() || state.sentenceEndedWithPunctuation) {
            return false
        }
        if (state.typingStates.isEmpty()) return false
        val nowMs = state.currentTimeMsProvider().toDouble()
        val elapsed = nowMs - state.lastSpaceUptime
        if (state.lastSpaceUptime <= 0.0 || elapsed < 0.0 || elapsed > 500.0) return false

        state.hookOutput.code = HookCodeState.WILL_PROCESS
        state.hookOutput.backspaceCount = 1
        state.hookOutput.newCharCount = 2
        state.hookOutput.extCode = 1
        state.hookOutput.charData[1] = '.'.code.toUInt() or PURE_CHARACTER_MASK
        state.hookOutput.charData[0] = ' '.code.toUInt() or PURE_CHARACTER_MASK
        state.sentenceEndedWithPunctuation = true
        state.lastSpaceUptime = 0.0
        state.startNewSessionInternal()
        state.typingStates.clear()
        state.previousWords.clear()
        state.consecutiveEnglishWordCount = 0
        return true
    }
}
