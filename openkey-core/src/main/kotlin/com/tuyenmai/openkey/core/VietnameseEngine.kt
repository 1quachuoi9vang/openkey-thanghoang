package com.tuyenmai.openkey.core

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class VietnameseEngineState(@Volatile internal var wordStateMode: WordStateMode = WordStateMode.default) {
    companion object {
        val shared = VietnameseEngineState()

        val doubleConsonantEnglishStems: Set<String> = setOf(
            "err", "corr", "curr", "sorr", "morr", "tomorr", "borr", "carr", "marr", "hurr", "worr",
            "arr", "narr", "mirr", "terr", "horr", "occurr", "recurr", "harr", "barr", "parr", "warr",
            "off", "eff", "diff", "buff",
            "suff", "coff", "traff", "aff", "stiff", "cliff", "staff", "stuff", "mess", "iss", "tiss",
            "sess", "less", "poss", "pass", "ass", "press", "express", "impress", "compress", "address",
            "process", "success", "access", "assess", "discuss", "miss", "loss", "cross", "boss", "class",
            "glass", "grass", "mass", "dress", "stress", "guess"
        )
    }

    val lock = ReentrantLock()

    // Configuration
    var vLanguage: Int = 1
    var vInputType: Int = 0 // 0: Telex, 1: VNI
    var vCheckSpelling: Int = 1
    var vUseModernOrthography: Int = 1
    var vRestoreIfWrongSpelling: Int = 1
    var vFixRecommendBrowser: Int = 1
    var vUseSmartSwitchKey: Int = 1
    var vBilingualAutoRestore: Int = 1
    var vStandaloneW: Int = 1
    var vQuickTelex: Int = 0
    var vQuickConsonant: Int = 0

    var phonotacticRepairHook: ((UIntArray, Int, Int, Int, Int, Boolean) -> Boolean)? = null

    val charKeyCode = ushortArrayOf(
        KEY_BACKQUOTE, KEY_1, KEY_2, KEY_3, KEY_4, KEY_5, KEY_6, KEY_7, KEY_8, KEY_9, KEY_0,
        KEY_MINUS, KEY_EQUALS, KEY_LEFT_BRACKET, KEY_RIGHT_BRACKET, KEY_BACK_SLASH, KEY_SEMICOLON,
        KEY_QUOTE, KEY_COMMA, KEY_DOT, KEY_SLASH
    )
    val breakCode = ushortArrayOf(
        KEY_ESC, KEY_TAB, KEY_ENTER, KEY_RETURN, KEY_LEFT, KEY_RIGHT, KEY_DOWN, KEY_UP,
        KEY_COMMA, KEY_DOT, KEY_SLASH, KEY_SEMICOLON, KEY_QUOTE, KEY_BACK_SLASH, KEY_MINUS,
        KEY_EQUALS, KEY_BACKQUOTE, KEY_TAB
    )
    val processingChar = arrayOf(
        ushortArrayOf(KEY_S, KEY_F, KEY_R, KEY_X, KEY_J, KEY_A, KEY_O, KEY_E, KEY_W, KEY_D, KEY_Z),
        ushortArrayOf(KEY_1, KEY_2, KEY_3, KEY_4, KEY_5, KEY_6, KEY_6, KEY_7, KEY_8, KEY_9, KEY_0)
    )

    val maxBuff = 32
    val typingWord = UIntArray(32) { KEY_EMPTY.toUInt() }
    var index: Int = 0
    val longWordHelper = mutableListOf<UInt>()
    val typingStates = mutableListOf<List<UInt>>()
    val typingStatesData = mutableListOf<UInt>()

    val keyStates = UIntArray(32) { KEY_EMPTY.toUInt() }
    var stateIndex: Int = 0

    val rawKeyStates = UIntArray(64) { KEY_EMPTY.toUInt() }
    var rawStateIndex: Int = 0
    val droppedKeys = mutableListOf<Pair<UInt, Int>>()
    private var postToneEscapedWord: List<UInt>? = null

    /** Kept in both modes, so [wordStateMode] can change inside a word. */
    internal val wordLog = WordLog()

    private val keyTimings = WordStateMode.entries.associateWith { KeyTimings() }
    fun keyTimings(mode: WordStateMode): KeyTimingSummary? = keyTimings.getValue(mode).summary()

    var hasDigitPrefix: Boolean = false
    var wordStartOk: Boolean = true
    var tempDisableKey: Boolean = false
    var isCorrect: Boolean = false
    var isChanged: Boolean = false
    var vowelCount: Int = 0
    var vowelStartIndex: Int = 0
    var vowelEndIndex: Int = 0
    var vowelWillSetMark: Int = 0
    var isRestoredW: Boolean = false
    var keyForAEO: UShort = 0u
    var isCheckedGrammar: Boolean = false
    var isCaps: Boolean = false
    var spaceCount: Int = 0
    var isCharKeyCode: Boolean = false
    val specialChar = mutableListOf<UInt>()
    var useSpellCheckingBefore: Int = 1
    var willTempOffEngine: Boolean = false

    var spellingOK: Boolean = false
    var spellingFlag: Boolean = false
    var spellingVowelOK: Boolean = false
    var spellingEndIndex: Int = 0

    val previousWords = mutableListOf<PreviousWordEntry>()
    var consecutiveEnglishWordCount: Int = 0
    val wordEndUndo = WordEndUndoSlot()
    var lastSpaceUptime: Double = 0.0
    var currentTimeMsProvider: () -> Long = { System.currentTimeMillis() }
    var sentenceEndedWithPunctuation: Boolean = false

    fun effectiveLanguagePriority(): LanguagePriority = BilingualAutoSwitchEngine.effectiveLanguagePriority(this)
    fun reconstructedRawKeys(): List<UInt> = rawKeyStates.slice(0 until rawStateIndex)

    class HookOutput {
        var code: Int = 0
        var backspaceCount: Int = 0
        var newCharCount: Int = 0
        var extCode: Int = 0
        val charData = UIntArray(32)
    }
    val hookOutput = HookOutput()

    fun isKeyZ(key: UShort) = processingChar[vInputType][10] == key
    fun isKeyD(key: UShort) = processingChar[vInputType][9] == key
    fun isKeyW(key: UShort): Boolean =
        if (vInputType != 1) processingChar[vInputType][8] == key else (processingChar[vInputType][8] == key || processingChar[vInputType][7] == key)
    fun isKeyDouble(key: UShort): Boolean =
        if (vInputType != 1) (processingChar[vInputType][5] == key || processingChar[vInputType][6] == key || processingChar[vInputType][7] == key) else processingChar[vInputType][6] == key
    fun isKeyS(key: UShort) = processingChar[vInputType][0] == key
    fun isKeyF(key: UShort) = processingChar[vInputType][1] == key
    fun isKeyR(key: UShort) = processingChar[vInputType][2] == key
    fun isKeyX(key: UShort) = processingChar[vInputType][3] == key
    fun isKeyJ(key: UShort) = processingChar[vInputType][4] == key

    fun isMarkKey(keyCode: UShort): Boolean =
        if (vInputType != 1) (keyCode == KEY_S || keyCode == KEY_F || keyCode == KEY_R || keyCode == KEY_J || keyCode == KEY_X)
        else (keyCode == KEY_1 || keyCode == KEY_2 || keyCode == KEY_3 || keyCode == KEY_5 || keyCode == KEY_4)
    fun isBracketKey(key: UShort) = key == KEY_LEFT_BRACKET || key == KEY_RIGHT_BRACKET
    fun isSpecialKey(keyCode: UShort): Boolean =
        if (vInputType == 0) (
            keyCode == KEY_W || keyCode == KEY_E || keyCode == KEY_R || keyCode == KEY_O ||
            keyCode == KEY_LEFT_BRACKET || keyCode == KEY_RIGHT_BRACKET || keyCode == KEY_A ||
            keyCode == KEY_S || keyCode == KEY_D || keyCode == KEY_F || keyCode == KEY_J ||
            keyCode == KEY_Z || keyCode == KEY_X
        ) else VietnameseData.isNumberKey(keyCode)

    fun CHR(idx: Int): UShort {
        if (idx in 0 until index && idx < maxBuff) {
            return (typingWord[idx] and CHAR_MASK).toUShort()
        }
        return KEY_EMPTY
    }

    fun GET(data: UInt): UInt = getCharacterCode(data)

    fun isWordBreak(isMouse: Boolean, data: UShort) = isMouse || breakCode.contains(data)

    fun setKeyData(idx: Int, keyCode: UShort, caps: Boolean) {
        typingWord[idx] = keyCode.toUInt() or (if (caps) CAPS_MASK else 0u)
    }

    fun clearBuffersInternal() {
        clearWordBuffers()
        restartWordLog()
    }

    private fun clearWordBuffers() {
        index = 0
        stateIndex = 0
        rawStateIndex = 0
        droppedKeys.clear()
        postToneEscapedWord = null
        hasDigitPrefix = false
        tempDisableKey = false
        isChanged = false
        longWordHelper.clear()
        for (i in 0 until maxBuff) {
            typingWord[i] = KEY_EMPTY.toUInt()
            keyStates[i] = KEY_EMPTY.toUInt()
        }
        for (i in rawKeyStates.indices) {
            rawKeyStates[i] = KEY_EMPTY.toUInt()
        }
    }

    /** Must follow every change to the word that did not come from [typeInWord] or [deleteInWord]. */
    internal fun restartWordLog() {
        wordLog.restart(
            from = WordSeed(
                glyphs = typingWord.slice(0 until index), overflow = longWordHelper.toList(),
                keys = keyStates.slice(0 until stateIndex), rawKeys = rawKeyStates.slice(0 until rawStateIndex),
                droppedKeys = droppedKeys.toList(), postToneEscapedWord = postToneEscapedWord,
                hasDigitPrefix = hasDigitPrefix, tempDisableKey = tempDisableKey
            ),
            under = currentWordRules()
        )
    }

    private fun currentWordRules() = WordRules(
        inputType = vInputType, checkSpelling = vCheckSpelling, modernOrthography = vUseModernOrthography,
        bilingualAutoRestore = vBilingualAutoRestore, standaloneW = vStandaloneW, quickTelex = vQuickTelex, quickConsonant = vQuickConsonant,
        grammarRepair = AutoWordingEngine.shared.isEnabled && AutoWordingEngine.shared.grammarRepairEnabled
    )

    private fun applyInWord(keyCode: UShort, caps: Boolean) {
        if (!wordLog.accepts(currentWordRules())) restartWordLog()
        wordLog.append(keyCode, caps)
        when (wordStateMode) {
            WordStateMode.LEGACY -> if (keyCode == KEY_DELETE) deleteInWord() else typeInWord(keyCode)
            WordStateMode.REPLAY -> rebuildWord(wordLog)
        }
    }

    /** Recomputes the current word from [log], leaving [hookOutput] as its last event set it. */
    internal fun rebuildWord(log: WordLog) {
        val seed = log.seed
        val events = log.events
        // The last event may delete the whole word, which restarts this engine's own log.
        val count = events.size
        clearWordBuffers()
        seed.glyphs.forEachIndexed { i, glyph -> typingWord[i] = glyph }
        seed.keys.forEachIndexed { i, key -> keyStates[i] = key }
        seed.rawKeys.forEachIndexed { i, key -> rawKeyStates[i] = key }
        index = seed.glyphs.size
        stateIndex = seed.keys.size
        rawStateIndex = seed.rawKeys.size
        longWordHelper.addAll(seed.overflow)
        hasDigitPrefix = seed.hasDigitPrefix
        if (vCheckSpelling != 0) checkSpelling()
        tempDisableKey = seed.tempDisableKey
        droppedKeys.addAll(seed.droppedKeys)
        postToneEscapedWord = seed.postToneEscapedWord
        for (i in 0 until count) {
            val event = events[i]
            resetHookOutput()
            isCaps = (event and CAPS_MASK) != 0u
            val keyCode = (event and CHAR_MASK).toUShort()
            if (keyCode == KEY_DELETE) deleteInWord() else typeInWord(keyCode)
        }
    }

    private fun resetHookOutput() {
        hookOutput.code = HookCodeState.DO_NOTHING
        hookOutput.backspaceCount = 0
        hookOutput.newCharCount = 0
        hookOutput.extCode = 0
        hookOutput.charData[0] = 0u
    }

    fun initEngine() {
        lock.withLock {
            clearBuffersInternal()
            isCorrect = false
            isChanged = false
            vowelCount = 0
            vowelStartIndex = 0
            vowelEndIndex = 0
            vowelWillSetMark = 0
            isRestoredW = false
            keyForAEO = 0u
            isCheckedGrammar = false
            isCaps = false
            spaceCount = 0
            isCharKeyCode = false
            specialChar.clear()
            useSpellCheckingBefore = vCheckSpelling
            willTempOffEngine = false
            hasDigitPrefix = false
            wordStartOk = true

            previousWords.clear()
            consecutiveEnglishWordCount = 0
            wordEndUndo.clear()
            sentenceEndedWithPunctuation = false

            if (phonotacticRepairHook == null) {
                phonotacticRepairHook = { tw, idx, vsi, vei, vc, isIns ->
                    AutoWordingEngine.shared.repairPhonotacticCluster(tw, idx, vsi, vei, vc, isIns)
                }
            }
        }
    }

    fun getWordContext(forKeyCode: UShort? = null): OKWordContext = lock.withLock {
        getWordContextUnlocked(forKeyCode)
    }

    fun getWordContextUnlocked(forKeyCode: UShort? = null): OKWordContext {
        val wordChars = StringBuilder()
        for (i in 0 until index) {
            val code = GET(typingWord[i])
            val utf16Val: UShort = if ((code and CHAR_CODE_MASK) != 0u || (code and PURE_CHARACTER_MASK) != 0u) {
                (code and 0xFFFFu).toUShort()
            } else {
                VietnameseData.keyCodeToCharacter(code)
            }
            if (utf16Val != 0.toUShort()) {
                wordChars.append(utf16Val.toInt().toChar())
            }
        }
        val rawChars = StringBuilder()
        for (i in 0 until stateIndex) {
            val rawVal = VietnameseData.keyCodeToCharacter(keyStates[i])
            if (rawVal != 0.toUShort()) {
                rawChars.append(rawVal.toInt().toChar())
            }
        }
        val isBreak = forKeyCode?.let {
            isWordBreak(false, it) || it == KEY_SPACE || it == KEY_RETURN || it == KEY_ENTER
        } ?: false

        return OKWordContext(
            composedWord = wordChars.toString(),
            rawKeystrokes = rawChars.toString(),
            charCount = index,
            spaceCount = spaceCount,
            isWrongSpelling = tempDisableKey,
            isBreakKey = isBreak
        )
    }

    fun commitExternalExpansion() {
        lock.withLock {
            clearBuffersInternal()
            spaceCount = 0
            specialChar.clear()
            typingStates.clear()
            typingStatesData.clear()
            // The expansion is not recorded, so older entries no longer describe the text adjacent to the cursor.
            previousWords.clear()
            consecutiveEnglishWordCount = 0
        }
    }

    fun resetSession(): Boolean = lock.withLock {
        val wasDirty = index > 0 || stateIndex > 0 || rawStateIndex > 0 ||
                specialChar.isNotEmpty() || typingStates.isNotEmpty() || spaceCount > 0 ||
                hasDigitPrefix || !wordStartOk || willTempOffEngine
        clearBuffersInternal()
        specialChar.clear()
        typingStates.clear()
        typingStatesData.clear()
        spaceCount = 0
        willTempOffEngine = false
        hasDigitPrefix = false
        wordStartOk = true

        previousWords.clear()
        consecutiveEnglishWordCount = 0
        wordEndUndo.clear()
        lastSpaceUptime = 0.0
        sentenceEndedWithPunctuation = false
        AutoWordingEngine.shared.clearCandidates()

        wasDirty
    }

    fun startNewSessionInternal() {
        clearBuffersInternal()
    }

    fun getComposedWordInternal(): String {
        val sb = StringBuilder()
        for (i in 0 until index) {
            val code = GET(typingWord[i])
            val valCode: UShort = if ((code and CHAR_CODE_MASK) != 0u || (code and PURE_CHARACTER_MASK) != 0u) {
                (code and 0xFFFFu).toUShort()
            } else {
                VietnameseData.keyCodeToCharacter(code)
            }
            if (valCode != 0.toUShort()) {
                sb.append(valCode.toInt().toChar())
            }
        }
        return sb.toString()
    }

    fun getComposedWord(): String = lock.withLock {
        getComposedWordInternal()
    }

    fun insertKey(keyCode: UShort, caps: Boolean, isCheckSpellingFlag: Boolean = true) {
        if (index >= maxBuff) {
            longWordHelper.add(typingWord[0])
            for (iii in 0 until (maxBuff - 1)) {
                typingWord[iii] = typingWord[iii + 1]
            }
            setKeyData(index - 1, keyCode, caps)
        } else {
            setKeyData(index, keyCode, caps)
            index++
        }
        if (vCheckSpelling != 0 && isCheckSpellingFlag) {
            checkSpelling()
        }
        if (keyCode == KEY_D && index - 2 >= 0 && VietnameseData.isConsonant(CHR(index - 2))) {
            tempDisableKey = false
        }
    }

    fun insertState(keyCode: UShort, caps: Boolean) {
        val entry = keyCode.toUInt() or (if (caps) CAPS_MASK else 0u)
        if (stateIndex >= maxBuff) {
            for (iii in 0 until (maxBuff - 1)) {
                keyStates[iii] = keyStates[iii + 1]
            }
            keyStates[stateIndex - 1] = entry
        } else {
            keyStates[stateIndex] = entry
            stateIndex++
        }
        if (rawStateIndex >= rawKeyStates.size) {
            for (iii in 0 until (rawKeyStates.size - 1)) {
                rawKeyStates[iii] = rawKeyStates[iii + 1]
            }
            rawKeyStates[rawStateIndex - 1] = entry
        } else {
            rawKeyStates[rawStateIndex] = entry
            rawStateIndex++
        }
    }

    fun saveWord() = saveWord(trailingKeys = 0)

    /** [trailingKeys] is how many of the last logged keys are not part of the word. */
    private fun saveWord(trailingKeys: Int) {
        if (index <= 0) return
        val isAsTyped = hookOutput.code == HookCodeState.DO_NOTHING && longWordHelper.isEmpty()
        if (longWordHelper.isNotEmpty()) {
            typingStatesData.clear()
            for ((i, valData) in longWordHelper.withIndex()) {
                if (i != 0 && i % maxBuff == 0) {
                    typingStates.add(typingStatesData.toList())
                    typingStatesData.clear()
                }
                typingStatesData.add(valData)
            }
            typingStates.add(typingStatesData.toList())
            longWordHelper.clear()
        }
        typingStates.add(SavedWord(typingWord.slice(0 until index), if (isAsTyped) wordLog.save(trailingKeys) else null, wordStartOk))
    }

    fun saveWord(keyCode: UInt, count: Int) {
        typingStates.add(List(count) { keyCode })
    }

    fun saveSpecialChar() {
        typingStates.add(specialChar.toList())
        specialChar.clear()
    }

    fun restoreLastTypingState() {
        postToneEscapedWord = null
        if (typingStates.isEmpty()) return
        val restored = typingStates.removeLast()
        if (restored.isEmpty()) return
        if (restored[0] == KEY_SPACE.toUInt()) {
            spaceCount = restored.size
            index = 0
        } else if (charKeyCode.contains((restored[0] and CHAR_MASK).toUShort())) {
            index = 0
            specialChar.clear()
            specialChar.addAll(restored)
            val lastSpec = restored.last()
            val lastKey = (lastSpec and CHAR_MASK).toUShort()
            val lastCaps = (lastSpec and CAPS_MASK) != 0u
            val isCompSep = lastKey == KEY_DOT || (lastKey == KEY_MINUS && lastCaps) ||
                    lastKey == KEY_SLASH || (lastKey == KEY_2 && lastCaps) || (lastKey == KEY_SEMICOLON && lastCaps)
            wordStartOk = !isCompSep
            checkSpelling()
        } else {
            if (previousWords.isNotEmpty()) {
                previousWords.removeLast()
            }
            if (consecutiveEnglishWordCount > 0) {
                consecutiveEnglishWordCount--
            }
            if (reopenFromKeys(restored)) return
            for (i in restored.indices) {
                typingWord[i] = restored[i]
                keyStates[i] = restored[i]
                rawKeyStates[i] = restored[i]
            }
            index = restored.size
            stateIndex = index
            rawStateIndex = index
            droppedKeys.clear()
            for (i in index until maxBuff) {
                typingWord[i] = KEY_EMPTY.toUInt()
                keyStates[i] = KEY_EMPTY.toUInt()
            }
            for (i in index until rawKeyStates.size) {
                rawKeyStates[i] = KEY_EMPTY.toUInt()
            }
            if (vCheckSpelling != 0) {
                checkSpelling()
            }
        }
        restartWordLog()
    }

    /** [WordStateMode.LEGACY] reopens a word as if its composed characters were the keys typed. */
    private fun reopenFromKeys(saved: List<UInt>): Boolean {
        if (wordStateMode != WordStateMode.REPLAY || saved !is SavedWord) return false
        val log = saved.log ?: return false
        if (log.rules != currentWordRules()) return false
        // The separator may have cleared this, and the word end would then put the raw keys back.
        wordStartOk = saved.wordStartOk
        wordLog.resume(log)
        rebuildWord(wordLog)
        resetHookOutput()
        hookOutput.extCode = 2
        return true
    }

    fun restoreWordFromRawKeys(oldScreenLength: Int) {
        val targetLen = minOf(rawStateIndex, maxBuff)
        var diffIdx = 0
        while (diffIdx < oldScreenLength && diffIdx < targetLen) {
            if (GET(typingWord[diffIdx]) != GET(rawKeyStates[diffIdx])) {
                break
            }
            diffIdx++
        }
        for (i in 0 until targetLen) {
            typingWord[i] = rawKeyStates[i]
            keyStates[i] = rawKeyStates[i]
        }
        for (i in targetLen until maxBuff) {
            typingWord[i] = KEY_EMPTY.toUInt()
            keyStates[i] = KEY_EMPTY.toUInt()
        }
        index = targetLen
        stateIndex = targetLen
        droppedKeys.clear()
        tempDisableKey = true
        if (vCheckSpelling != 0) {
            checkSpelling(forceCheckVowel = true)
        }
        val bsCount = maxOf(0, oldScreenLength - diffIdx)
        val newCount = maxOf(0, targetLen - diffIdx)
        hookOutput.code = HookCodeState.WILL_PROCESS
        hookOutput.backspaceCount = bsCount
        hookOutput.newCharCount = newCount
        hookOutput.extCode = 3
        for (i in diffIdx until targetLen) {
            hookOutput.charData[targetLen - 1 - i] = GET(typingWord[i])
        }
    }

    /** `khor` + `e` -> `khỏe`, but `hos` + `e` -> `hose`: only when the raw keys are not an English word. */
    private fun formsVietnameseOnlyOeRime(): Boolean {
        if (CHR(vowelEndIndex) != KEY_O) return false
        val dict = VietnameseDictionary.shared
        val raw = StringBuilder()
        for (i in 0 until rawStateIndex) {
            val c = VietnameseData.keyCodeToCharacter(rawKeyStates[i])
            if (c != 0.toUShort()) raw.append(c.toInt().toChar())
        }
        return dict.isValidVietnameseSyllable(getComposedWordInternal() + "e") && !dict.isEnglishWord(raw.toString().lowercase())
    }

    /** Second `e` after a post-tone escape (`tis|e|e`) proves `iê`/`uê`: reinstate the toned stem dropped by the escape. */
    private fun recomposePostToneEscape(keyCode: UShort): Boolean {
        val stem = postToneEscapedWord ?: return false
        postToneEscapedWord = null
        if (keyCode != KEY_E || stem.size + 2 != index || CHR(index - 1) != KEY_E) return false
        val oldScreenLength = index
        val escapedE = typingWord[index - 1]
        val mark = stem.fold(0u) { acc, w -> acc or (w and MARK_MASK) }
        for (i in stem.indices) typingWord[i] = stem[i] and MARK_MASK.inv()
        typingWord[stem.size] = escapedE or TONE_MASK
        typingWord[stem.size + 1] = KEY_EMPTY.toUInt()
        index = stem.size + 1
        insertMark(markMask = mark, canModifyFlag = false)
        if (vCheckSpelling != 0) checkSpelling()
        hookOutput.code = HookCodeState.WILL_PROCESS
        hookOutput.backspaceCount = oldScreenLength
        hookOutput.newCharCount = index
        hookOutput.extCode = 3
        for (i in 0 until index) hookOutput.charData[index - 1 - i] = GET(typingWord[i])
        return true
    }

    fun checkLiveMidWordAutoEscape(keyCode: UShort): Boolean {
        if (vInputType != 0 || vBilingualAutoRestore == 0) return false
        if (recomposePostToneEscape(keyCode)) return true

        // 1. Double-Consonant rr/ff/ss + Letter Live Mid-Word Restoration
        // ("correct", "error", "office", "offset", "offline", "offload", "offshore", "passport", "message")
        if (tempDisableKey && droppedKeys.isNotEmpty() && rawStateIndex >= 4) {
            val isAlphaContinuation = !VietnameseData.isNumberKey(keyCode) &&
                    !charKeyCode.contains(keyCode) &&
                    keyCode != KEY_SPACE &&
                    keyCode != KEY_DELETE
            if (isAlphaContinuation) {
                val rawBeforeLen = rawStateIndex - 1
                if (rawBeforeLen >= 2) {
                    val c1 = (rawKeyStates[rawBeforeLen - 1] and CHAR_MASK).toUShort()
                    val c2 = (rawKeyStates[rawBeforeLen - 2] and CHAR_MASK).toUShort()
                    if (c1 == c2 && keyCode != c1 && (c1 == KEY_R || c1 == KEY_F || c1 == KEY_S || c1 == KEY_J || c1 == KEY_X)) {
                        val sb = StringBuilder()
                        for (i in 0 until rawBeforeLen) {
                            val c = VietnameseData.keyCodeToCharacter(rawKeyStates[i])
                            if (c != 0.toUShort()) sb.append(c.toInt().toChar())
                        }
                        val stemLower = sb.toString().lowercase()
                        if (doubleConsonantEnglishStems.contains(stemLower)) {
                            restoreWordFromRawKeys(oldScreenLength = index)
                            return true
                        }
                    }
                }
            }
        }

        // 2. Compound Interleaved Tone + Circumflex Telex Escape (t-h-e-s-e + s/e -> "these")
        if (!tempDisableKey && index >= 2 && rawStateIndex - 1 > index) {
            findAndCalculateVowel()
            if (vowelCount > 0) {
                var matchingVi: Int? = null
                for (vi in vowelStartIndex..vowelEndIndex) {
                    if ((typingWord[vi] and TONE_MASK) != 0u && (typingWord[vi] and MARK_MASK) != 0u) {
                        val matches = keyCode == CHR(vi) ||
                                ((typingWord[vi] and MARK1_MASK) != 0u && keyCode == KEY_S) ||
                                ((typingWord[vi] and MARK2_MASK) != 0u && keyCode == KEY_F) ||
                                ((typingWord[vi] and MARK3_MASK) != 0u && keyCode == KEY_R) ||
                                ((typingWord[vi] and MARK4_MASK) != 0u && keyCode == KEY_X) ||
                                ((typingWord[vi] and MARK5_MASK) != 0u && keyCode == KEY_J)
                        if (matches) {
                            matchingVi = vi
                            break
                        }
                    }
                }
                if (matchingVi != null) {
                    if (rawStateIndex - 1 >= 3) {
                        val prevKey = (rawKeyStates[rawStateIndex - 2] and CHAR_MASK).toUShort()
                        val prevPrevKey = (rawKeyStates[rawStateIndex - 3] and CHAR_MASK).toUShort()
                        if (prevKey == CHR(matchingVi) && isMarkKey(prevPrevKey)) {
                            if (rawStateIndex > 0) rawStateIndex--
                            if (stateIndex > 0) stateIndex--
                            restoreWordFromRawKeys(oldScreenLength = index)
                            return true
                        }
                    }
                }
            }
        }

        // 3. Post-Tone KEY_E Mid-Word Auto-Restore ("more", "core", "store", "care", "share", "fire", "sure", "case", "nose", "use", "house", "life")
        if (!tempDisableKey && keyCode == KEY_E && index >= 1) {
            findAndCalculateVowel()
            if (vowelCount > 0 && vowelEndIndex == index - 1) {
                val vRange = vowelStartIndex..vowelEndIndex
                val noEorY = vRange.none { CHR(it) == KEY_E || CHR(it) == KEY_Y }
                val noTone = vRange.none { (typingWord[it] and (TONE_MASK or TONEW_MASK)) != 0u }
                val hasMark = vRange.any { (typingWord[it] and MARK_MASK) != 0u }
                val prevIsMark = rawStateIndex >= 2 && isMarkKey((rawKeyStates[rawStateIndex - 2] and CHAR_MASK).toUShort())
                if (noEorY && noTone && hasMark && prevIsMark && !formsVietnameseOnlyOeRime()) {
                    val lastVowel = CHR(vowelEndIndex)
                    val escaped = if (lastVowel == KEY_I || lastVowel == KEY_U) typingWord.slice(0 until index) else null
                    restoreWordFromRawKeys(oldScreenLength = index)
                    postToneEscapedWord = escaped
                    return true
                }
            }
        }

        // 4. Invalid Post-Vowel Coda Consonant Mid-Word Auto-Restore ("needed", "good", "book", "feel", "work", "word", "part", "start", "sort", "soft", "left", "text", "next")
        if (!tempDisableKey && index >= 2) {
            findAndCalculateVowel()
            if (vowelCount > 0 && vowelEndIndex == index - 1) {
                val vRange = vowelStartIndex..vowelEndIndex
                val hasVowelMod = vRange.any { (typingWord[it] and (TONE_MASK or TONEW_MASK or MARK_MASK)) != 0u }
                if (hasVowelMod) {
                    val isImpossibleCoda = keyCode == VietnameseData.KEY_B || keyCode == KEY_K || keyCode == KEY_L || keyCode == KEY_Q || keyCode == VietnameseData.KEY_V || (keyCode == KEY_D && CHR(0) != KEY_D)
                    val hasNonEnteringMark = vRange.any { (typingWord[it] and (MARK2_MASK or MARK3_MASK or MARK4_MASK)) != 0u }
                    val isIncompatibleStopCoda = (keyCode == KEY_C || keyCode == KEY_P || keyCode == KEY_T) && hasNonEnteringMark
                    if (isImpossibleCoda || isIncompatibleStopCoda) {
                        restoreWordFromRawKeys(oldScreenLength = index)
                        return true
                    }
                }
            }
        }

        return false
    }

    fun syncConfig(
        language: Int? = null,
        inputType: Int? = null,
        checkSpelling: Int? = null,
        useModernOrthography: Int? = null,
        restoreIfWrongSpelling: Int? = null,
        fixRecommendBrowser: Int? = null,
        useSmartSwitchKey: Int? = null,
        bilingualAutoRestore: Int? = null,
        standaloneW: Int? = null,
        quickTelex: Int? = null,
        quickConsonant: Int? = null,
        wordStateMode: WordStateMode? = null
    ) {
        lock.withLock {
            if (language != null) vLanguage = language
            if (inputType != null) vInputType = inputType
            if (checkSpelling != null) {
                vCheckSpelling = checkSpelling
                useSpellCheckingBefore = checkSpelling
            }
            if (useModernOrthography != null) vUseModernOrthography = useModernOrthography
            if (restoreIfWrongSpelling != null) vRestoreIfWrongSpelling = restoreIfWrongSpelling
            if (fixRecommendBrowser != null) vFixRecommendBrowser = fixRecommendBrowser
            if (useSmartSwitchKey != null) vUseSmartSwitchKey = useSmartSwitchKey
            if (bilingualAutoRestore != null) vBilingualAutoRestore = bilingualAutoRestore
            if (standaloneW != null) vStandaloneW = standaloneW
            if (quickTelex != null) vQuickTelex = quickTelex
            if (quickConsonant != null) vQuickConsonant = quickConsonant
            if (wordStateMode != null) this.wordStateMode = wordStateMode
        }
    }

    fun handleKeyEvent(keyCode: UShort, capsStatus: Int, isOtherControlKey: Boolean = false): HookSnapshot =
        handleKeyEventCommitFirst(keyCode, capsStatus, isOtherControlKey) {}

    fun handleKeyEventCommitFirst(
        keyCode: UShort,
        capsStatus: Int = 0,
        isOtherControlKey: Boolean = false,
        commitCallback: (HookSnapshot) -> Unit
    ): HookSnapshot {
        val awEngine = AutoWordingEngine.shared
        val needsContext = awEngine.isEnabled && (awEngine.shorthandExpansionEnabled || awEngine.candidateSuggestionsEnabled)

        val preContext = if (needsContext) lock.withLock { getWordContextUnlocked(keyCode) } else OKWordContext()
        val isLocked = wordEndUndo.lockedWord?.let { it == preContext.rawKeystrokes } == true
        val intercept = if (needsContext && !isLocked) awEngine.interceptBeforeKeyEvent(keyCode, preContext) else null
        if (intercept != null) {
            lock.withLock {
                BilingualAutoSwitchEngine.armExpansionUndo(this, intercept.decodedString)
                commitExternalExpansion()
            }
            commitCallback(intercept)
            return intercept
        }

        val snapshot = lock.withLock {
            resetHookOutput()

            val isAlphaKey = !VietnameseData.isNumberKey(keyCode) && !charKeyCode.contains(keyCode)
            isCaps = (capsStatus == 1) || (capsStatus == 2 && isAlphaKey)

            val isWordBreakCondition = (VietnameseData.isNumberKey(keyCode) && capsStatus == 1) ||
                    isOtherControlKey ||
                    isWordBreak(false, keyCode) ||
                    (index == 0 && VietnameseData.isNumberKey(keyCode))

            if (isWordBreakCondition) {
                handleWordBreakOrControlKey(keyCode, capsStatus)
                buildOutputSnapshot(keyCode)
            } else if (keyCode == KEY_SPACE) {
                handleSpaceKey()
                buildOutputSnapshot(keyCode)
            } else {
                val mode = wordStateMode
                val startedAt = System.nanoTime()
                processInWordKey(keyCode).also { keyTimings.getValue(mode).record(System.nanoTime() - startedAt) }
            }
        }

        // Commit FIRST outside engine lock
        commitCallback(snapshot)

        // Then process candidates
        if (needsContext) {
            val postContext = lock.withLock { getWordContextUnlocked(keyCode) }
            awEngine.didProcessKeyEvent(keyCode, snapshot, preContext, postContext)
        }

        return snapshot
    }

    fun handleKeyEventCommitFirst(
        keyCode: Int,
        capsStatus: Int = 0,
        isOtherControlKey: Boolean = false,
        commitCallback: (HookSnapshot) -> Unit
    ): HookSnapshot {
        return handleKeyEventCommitFirst(keyCode.toUShort(), capsStatus, isOtherControlKey, commitCallback)
    }

    fun handleWordBreakOrControlKey(keyCode: UShort, capsStatus: Int) {
        wordEndUndo.disarm()
        sentenceEndedWithPunctuation = false
        lastSpaceUptime = 0.0
        hookOutput.code = HookCodeState.DO_NOTHING
        hookOutput.backspaceCount = 0
        hookOutput.newCharCount = 0
        hookOutput.extCode = 1 // Word break

        if (index == 0 && VietnameseData.isNumberKey(keyCode) && capsStatus == 0) {
            if (spaceCount > 0) {
                saveWord(KEY_SPACE.toUInt(), spaceCount)
                spaceCount = 0
            }
            specialChar.add(keyCode.toUInt())
            hookOutput.extCode = 3
            startNewSessionInternal()
            hasDigitPrefix = true
            restartWordLog()
            vCheckSpelling = useSpellCheckingBefore
            willTempOffEngine = false
            return
        }

        val isCompoundSeparator = (keyCode == KEY_DOT || (keyCode == KEY_MINUS && capsStatus == 1) || keyCode == KEY_SLASH || (keyCode == KEY_2 && capsStatus == 1) || (keyCode == KEY_SEMICOLON && capsStatus == 1))
        val isShiftedDigitBreak = VietnameseData.isNumberKey(keyCode) && capsStatus == 1

        if (vRestoreIfWrongSpelling != 0 && (isWordBreak(false, keyCode) || isShiftedDigitBreak)) {
            if (!tempDisableKey && vCheckSpelling != 0) {
                checkSpelling(forceCheckVowel = true)
            }
            if (!evaluateWordBreakRestore(breakKeyCode = keyCode, handleCode = HookCodeState.RESTORE_AND_START_NEW_SESSION)) {
                hookOutput.code = HookCodeState.DO_NOTHING
            }
        }

        isCharKeyCode = charKeyCode.contains(keyCode)
        if (!isCharKeyCode) {
            specialChar.clear()
            typingStates.clear()
            previousWords.clear()
            consecutiveEnglishWordCount = 0
            wordStartOk = true
        } else {
            if (index == 0) {
                previousWords.clear()
                if (keyCode != KEY_COMMA) {
                    consecutiveEnglishWordCount = 0
                }
            }
            if (spaceCount > 0) {
                saveWord(KEY_SPACE.toUInt(), spaceCount)
                spaceCount = 0
            } else {
                saveWord()
            }
            specialChar.add(keyCode.toUInt() or (if (isCaps) CAPS_MASK else 0u))
            hookOutput.extCode = 3
            if (isCompoundSeparator) {
                wordStartOk = false
            } else {
                wordStartOk = true
            }
        }

        if (hookOutput.code == HookCodeState.DO_NOTHING) {
            startNewSessionInternal()
            vCheckSpelling = useSpellCheckingBefore
            willTempOffEngine = false
        }
    }

    fun handleSpaceKey() {
        if (spaceCount == 0) {
            wordEndUndo.disarm()
            if (!tempDisableKey && vCheckSpelling != 0) {
                checkSpelling(forceCheckVowel = true)
            }
            if (vRestoreIfWrongSpelling != 0) {
                if (!evaluateWordBreakRestore(breakKeyCode = KEY_SPACE, handleCode = HookCodeState.RESTORE)) {
                    hookOutput.code = HookCodeState.DO_NOTHING
                }
                spaceCount++
            } else {
                hookOutput.code = HookCodeState.DO_NOTHING
                spaceCount++
            }
            lastSpaceUptime = currentTimeMsProvider().toDouble()
        } else {
            wordEndUndo.disarm()
            if (BilingualAutoSwitchEngine.handleDoubleSpacePeriod(this)) {
                spaceCount++
                return
            }
            hookOutput.code = HookCodeState.DO_NOTHING
            spaceCount++
            lastSpaceUptime = 0.0
            previousWords.clear()
            consecutiveEnglishWordCount = 0
        }

        if (spaceCount == 1) {
            if (specialChar.isNotEmpty()) {
                val lastSpecial = specialChar.last()
                val baseKey = (lastSpecial and CHAR_MASK).toUShort()
                val isCapsKey = (lastSpecial and CAPS_MASK) != 0u
                if (baseKey == KEY_DOT || (baseKey == KEY_1 && isCapsKey) || (baseKey == KEY_SLASH && isCapsKey)) {
                    sentenceEndedWithPunctuation = true
                }
                saveSpecialChar()
            } else {
                saveWord()
            }
        }
        wordStartOk = true
        hasDigitPrefix = false
        vCheckSpelling = useSpellCheckingBefore
        willTempOffEngine = false
    }

    fun handleDeleteKey() {
        if (BilingualAutoSwitchEngine.handleSingleBackspaceUndo(this)) return
        lastSpaceUptime = 0.0
        hookOutput.code = HookCodeState.DO_NOTHING
        hookOutput.extCode = 2 // Delete
        if (specialChar.isNotEmpty()) {
            sentenceEndedWithPunctuation = false
            specialChar.removeLast()
            if (specialChar.isEmpty()) {
                restoreLastTypingState()
            }
        } else if (spaceCount > 0) {
            spaceCount--
            if (spaceCount == 0) {
                sentenceEndedWithPunctuation = false
                restoreLastTypingState()
            } else if (previousWords.isNotEmpty()) {
                previousWords.last().trailingSpaces = spaceCount
            }
        } else {
            applyInWord(KEY_DELETE, caps = false)
            if (index == 0) {
                specialChar.clear()
                restoreLastTypingState()
            }
        }
    }

    /** Reads and writes only the current word, never spaces, punctuation or earlier words. */
    private fun deleteInWord() {
        postToneEscapedWord = null
        if (stateIndex > 0) stateIndex--
        if (rawStateIndex > 0) rawStateIndex--
        if (index > 0) {
            index--
            typingWord[index] = KEY_EMPTY.toUInt()
            val currentIdx = index
            droppedKeys.removeAll { it.second >= currentIdx }
            if (longWordHelper.isNotEmpty()) {
                for (i in (maxBuff - 1) downTo 1) {
                    typingWord[i] = typingWord[i - 1]
                }
                typingWord[0] = longWordHelper.removeLast()
                index++
            }
            if (vCheckSpelling != 0) {
                checkSpelling()
            }
            val anyRemainingModified = (0 until index).any { (typingWord[it] and (MARK_MASK or TONE_MASK or TONEW_MASK)) != 0u }
            if (!anyRemainingModified) {
                stateIndex = index
                rawStateIndex = index
                droppedKeys.clear()
                for (i in 0 until index) {
                    keyStates[i] = typingWord[i]
                    rawKeyStates[i] = typingWord[i]
                }
                for (i in index until maxBuff) {
                    keyStates[i] = KEY_EMPTY.toUInt()
                }
                for (i in index until rawKeyStates.size) {
                    rawKeyStates[i] = KEY_EMPTY.toUInt()
                }
            }
        }

        hookOutput.backspaceCount = 0
        hookOutput.newCharCount = 0
        hookOutput.extCode = 2
        if (index == 0) {
            stateIndex = 0
            rawStateIndex = 0
            droppedKeys.clear()
            longWordHelper.clear()
            startNewSessionInternal()
        } else {
            checkGrammar(deltaBackSpace = 1)
        }
    }

    fun handleCharacterKey(keyCode: UShort) {
        wordEndUndo.disarm()
        lastSpaceUptime = 0.0
        if (willTempOffEngine) {
            hookOutput.code = HookCodeState.DO_NOTHING
            hookOutput.extCode = 3
            return
        }

        if (spaceCount > 0) {
            hookOutput.backspaceCount = 0
            hookOutput.newCharCount = 0
            hookOutput.extCode = 0
            startNewSessionInternal()
            saveWord(KEY_SPACE.toUInt(), spaceCount)
            spaceCount = 0
        } else if (specialChar.isNotEmpty()) {
            val preserveDigitPrefix = hasDigitPrefix
            saveSpecialChar()
            hasDigitPrefix = preserveDigitPrefix
        }

        applyInWord(keyCode, isCaps)
        if (isBracketKey(keyCode)) endWordAtBracket(keyCode)
    }

    /** Reads and writes only the current word, never spaces, punctuation or earlier words. */
    private fun typeInWord(keyCode: UShort) {
        insertState(keyCode, isCaps)

        if (hasDigitPrefix && index == 0 && keyCode == KEY_X) {
            tempDisableKey = true
        } else if (vInputType == 0 && index > 0 && VietnameseData.isNumberKey(keyCode)) {
            tempDisableKey = true
        }

        if (vInputType == 0 && index == 1 && CHR(0) == KEY_U && typingWord[0].isStandaloneW && (
                keyCode == KEY_E || keyCode == KEY_I || keyCode == KEY_H || keyCode == KEY_Y ||
                keyCode == KEY_L || keyCode == VietnameseData.KEY_B || keyCode == KEY_D ||
                keyCode == KEY_G || keyCode == KEY_K || keyCode == KEY_Q || keyCode == VietnameseData.KEY_V
            )
        ) {
            val wCaps = typingWord[0].isCaps
            typingWord[0] = KEY_W.toUInt() or (if (wCaps) CAPS_MASK else 0u)
            keyStates[0] = typingWord[0]
            rawKeyStates[0] = typingWord[0]
            tempDisableKey = true
            insertKey(keyCode, isCaps, isCheckSpellingFlag = false)
            hookOutput.code = HookCodeState.WILL_PROCESS
            hookOutput.backspaceCount = 1
            hookOutput.newCharCount = 2
            hookOutput.extCode = 3
            hookOutput.charData[1] = GET(typingWord[0])
            hookOutput.charData[0] = GET(typingWord[1])
            return
        }

        if (vInputType == 0 && index == 1 && CHR(0) == KEY_W && tempDisableKey && keyCode == KEY_W) {
            insertKey(KEY_W, isCaps, isCheckSpellingFlag = false)
            insertKey(KEY_W, isCaps, isCheckSpellingFlag = false)
            insertState(KEY_W, isCaps)
            hookOutput.code = HookCodeState.WILL_PROCESS
            hookOutput.backspaceCount = 0
            hookOutput.newCharCount = 2
            hookOutput.extCode = 3
            hookOutput.charData[1] = GET(typingWord[1])
            hookOutput.charData[0] = GET(typingWord[2])
            return
        }

        if (checkLiveMidWordAutoEscape(keyCode)) return

        // REQ-027, ADR-027: Escape Keystroke Consumption
        if (vInputType == 0 && !isCaps && index >= 3 && keyCode == KEY_I && CHR(index - 1) == KEY_I && !typingWord[index - 1].isCaps) {
            val curComposed = getComposedWordInternal().lowercase()
            if (VietnameseDictionary.isValidVietnameseSyllable(curComposed)) {
                hookOutput.code = HookCodeState.WILL_PROCESS
                hookOutput.backspaceCount = 0
                hookOutput.newCharCount = 0
                hookOutput.extCode = 3
                return
            }
        }

        if (vInputType == 0 && !tempDisableKey) {
            if (vQuickConsonant != 0) {
                if (index == 0 && (keyCode == KEY_F || keyCode == KEY_J || keyCode == KEY_W)) {
                    val (c1, c2) = when (keyCode) {
                        KEY_F -> Pair(KEY_P, KEY_H)
                        KEY_J -> Pair(KEY_G, KEY_I)
                        else -> Pair(KEY_Q, KEY_U)
                    }
                    insertKey(c1, isCaps, isCheckSpellingFlag = false)
                    insertKey(c2, false)
                    hookOutput.code = HookCodeState.WILL_PROCESS
                    hookOutput.backspaceCount = 0
                    hookOutput.newCharCount = 2
                    hookOutput.extCode = 3
                    hookOutput.charData[1] = GET(typingWord[0])
                    hookOutput.charData[0] = GET(typingWord[1])
                    return
                }
                val prevIsNucleusVowel = index >= 1 &&
                        !VietnameseData.isConsonant(CHR(index - 1)) &&
                        !(index == 2 && CHR(0) == KEY_Q && CHR(1) == KEY_U)
                if (prevIsNucleusVowel && (keyCode == KEY_G || keyCode == KEY_H || keyCode == KEY_K)) {
                    val (c1, c2) = when (keyCode) {
                        KEY_G -> Pair(KEY_N, KEY_G)
                        KEY_H -> Pair(KEY_N, KEY_H)
                        else -> Pair(KEY_C, KEY_H)
                    }
                    insertKey(c1, false, isCheckSpellingFlag = false)
                    insertKey(c2, false)
                    hookOutput.code = HookCodeState.WILL_PROCESS
                    hookOutput.backspaceCount = 0
                    hookOutput.newCharCount = 2
                    hookOutput.extCode = 3
                    hookOutput.charData[1] = GET(typingWord[index - 2])
                    hookOutput.charData[0] = GET(typingWord[index - 1])
                    checkGrammar(deltaBackSpace = -2)
                    return
                }
            }

            if (vQuickTelex != 0) {
                val isRedundantQuickGlide = index == 2 && rawStateIndex >= 3 && (
                        (CHR(0) == KEY_G && CHR(1) == KEY_I && keyCode == KEY_I && (rawKeyStates[0] and CHAR_MASK).toUShort() == KEY_G && (rawKeyStates[1] and CHAR_MASK).toUShort() == KEY_G) ||
                        (CHR(0) == KEY_Q && CHR(1) == KEY_U && keyCode == KEY_U && (rawKeyStates[0] and CHAR_MASK).toUShort() == KEY_Q && (rawKeyStates[1] and CHAR_MASK).toUShort() == KEY_Q)
                )
                if (isRedundantQuickGlide) {
                    hookOutput.code = HookCodeState.WILL_PROCESS
                    hookOutput.backspaceCount = 0
                    hookOutput.newCharCount = 0
                    hookOutput.extCode = 3
                    return
                }
                val quickMapped: UShort? = if (index == 1 && keyCode == CHR(0)) {
                    when (keyCode) {
                        KEY_C, KEY_K, KEY_P, KEY_T -> KEY_H
                        KEY_G -> KEY_I
                        KEY_N -> KEY_G
                        KEY_Q -> KEY_U
                        else -> null
                    }
                } else if (index >= 2 && keyCode == CHR(index - 1) && !VietnameseData.isConsonant(CHR(index - 2))) {
                    when (keyCode) {
                        KEY_C -> KEY_H
                        KEY_N -> KEY_G
                        else -> null
                    }
                } else {
                    null
                }
                if (quickMapped != null) {
                    insertKey(quickMapped, false)
                    hookOutput.code = HookCodeState.WILL_PROCESS
                    hookOutput.backspaceCount = 0
                    hookOutput.newCharCount = 1
                    hookOutput.extCode = 3
                    hookOutput.charData[0] = GET(typingWord[index - 1])
                    checkGrammar(deltaBackSpace = -1)
                    return
                }
            }
        }

        if (!isSpecialKey(keyCode) || tempDisableKey) {
            hookOutput.code = HookCodeState.DO_NOTHING
            hookOutput.backspaceCount = 0
            hookOutput.newCharCount = 0
            hookOutput.extCode = 3
            insertKey(keyCode, isCaps)
        } else {
            hookOutput.code = HookCodeState.DO_NOTHING
            hookOutput.extCode = 3
            handleMainKey(keyCode, isCaps)
        }

        if (!isKeyD(keyCode)) {
            if (hookOutput.code == HookCodeState.DO_NOTHING || (hookOutput.extCode == 4 && hookOutput.backspaceCount == 0 && hookOutput.newCharCount == 1)) {
                checkGrammar(deltaBackSpace = -1)
            } else {
                checkGrammar(deltaBackSpace = 0)
            }
        }

        if (hookOutput.code == HookCodeState.RESTORE) {
            val swallowedEntry = keyCode.toUInt() or (if (isCaps) CAPS_MASK else 0u)
            droppedKeys.add(Pair(swallowedEntry, index))
            insertKey(keyCode, isCaps)
            if (stateIndex > 0) stateIndex--
        }
    }

    private fun endWordAtBracket(keyCode: UShort) {
        if (hookOutput.code == HookCodeState.DO_NOTHING || isBracketKey((hookOutput.charData[0] and CHAR_MASK).toUShort())) {
            val deduction = if (hookOutput.code == HookCodeState.WILL_PROCESS) hookOutput.backspaceCount else 0
            if (index - deduction > 0) {
                index--
                saveWord(trailingKeys = 1)
            }
            index = 0
            tempDisableKey = false
            stateIndex = 0
            rawStateIndex = 0
            droppedKeys.clear()
            restartWordLog()
            hookOutput.extCode = 3
            specialChar.add(keyCode.toUInt() or (if (isCaps) CAPS_MASK else 0u))
        }
    }

    private fun composingTextOnScreen(): String {
        if (spaceCount > 0 || specialChar.isNotEmpty()) return ""
        val sb = StringBuilder()
        for (w in longWordHelper) sb.append(decodeOutputChar(GET(w)))
        for (i in 0 until index) sb.append(decodeOutputChar(GET(typingWord[i])))
        return sb.toString()
    }

    /**
     * In-word edits emit the difference between the composition before and after the key, so the screen cannot drift
     * from [typingWord] however many characters a rule touched.
     */
    private fun processInWordKey(keyCode: UShort): HookSnapshot {
        val before = composingTextOnScreen()
        val isDelete = keyCode == KEY_DELETE
        if (isDelete) handleDeleteKey() else handleCharacterKey(keyCode)
        // Deleting outside or to the start of a word re-enters earlier text; brackets and a suspended engine pass through.
        if ((isDelete && before.length <= 1) || isBracketKey(keyCode) || willTempOffEngine) return buildOutputSnapshot(keyCode)

        val after = composingTextOnScreen()
        val typed = VietnameseData.keyCodeToCharacter(keyCode.toUInt() or (if (isCaps) CAPS_MASK else 0u))
        val untouched = if (isDelete) before.dropLast(1) else before + typed.toInt().toChar()
        if (after == untouched) {
            hookOutput.code = HookCodeState.DO_NOTHING
            return HookSnapshot(code = HookCodeState.DO_NOTHING, extCode = hookOutput.extCode)
        }
        val keep = before.commonPrefixWith(after).length
        val inserted = after.substring(keep).map { it.code.toUShort() }
        if (hookOutput.code == HookCodeState.DO_NOTHING) hookOutput.code = HookCodeState.WILL_PROCESS
        return HookSnapshot(
            code = hookOutput.code,
            backspaceCount = before.length - keep,
            newCharCount = inserted.size,
            extCode = hookOutput.extCode,
            utf16Chars = inserted
        )
    }

    /** Text queued in [hookOutput], without the separator that [buildOutputSnapshot] appends. */
    internal fun pendingOutputText(): String =
        String(CharArray(hookOutput.newCharCount) { decodeOutputChar(hookOutput.charData[hookOutput.newCharCount - 1 - it]) })

    private fun decodeOutputChar(data: UInt): Char {
        val isLiteral = (data and PURE_CHARACTER_MASK) != 0u || (data and CHAR_CODE_MASK) != 0u
        return (if (isLiteral) (data and 0xFFFFu).toUShort() else VietnameseData.keyCodeToCharacter(data)).toInt().toChar()
    }

    fun evaluateWordBreakRestore(breakKeyCode: UShort, handleCode: Int): Boolean {
        return BilingualAutoSwitchEngine.evaluateWordBreakRestore(this, breakKeyCode, handleCode)
    }

    fun buildOutputSnapshot(forKeyCode: UShort): HookSnapshot {
        if (hookOutput.code == HookCodeState.DO_NOTHING) {
            return HookSnapshot(
                code = HookCodeState.DO_NOTHING,
                backspaceCount = 0,
                newCharCount = 0,
                extCode = hookOutput.extCode,
                shouldSendControlKey = false,
                utf16Chars = emptyList()
            )
        }

        val chars = mutableListOf<UShort>()
        if (hookOutput.newCharCount > 0) {
            for (k in (hookOutput.newCharCount - 1) downTo 0) {
                chars.add(decodeOutputChar(hookOutput.charData[k]).code.toUShort())
            }
        }

        var shouldSendControl = false
        if (hookOutput.code == HookCodeState.RESTORE || hookOutput.code == HookCodeState.RESTORE_AND_START_NEW_SESSION) {
            val charVal = VietnameseData.keyCodeToCharacter(forKeyCode.toUInt() or (if (isCaps) CAPS_MASK else 0u))
            if (charVal != 0.toUShort()) {
                chars.add(charVal)
            } else {
                shouldSendControl = true
            }
            if (hookOutput.code == HookCodeState.RESTORE_AND_START_NEW_SESSION) {
                startNewSessionInternal()
            }
        }

        return HookSnapshot(
            code = hookOutput.code,
            backspaceCount = hookOutput.backspaceCount,
            newCharCount = chars.size,
            extCode = hookOutput.extCode,
            shouldSendControlKey = shouldSendControl,
            utf16Chars = chars
        )
    }
}

object VietnameseEngine {
    fun initEngine() {
        VietnameseEngineState.shared.initEngine()
    }

    fun syncConfig(
        language: Int? = null,
        inputType: Int? = null,
        checkSpelling: Int? = null,
        useModernOrthography: Int? = null,
        restoreIfWrongSpelling: Int? = null,
        fixRecommendBrowser: Int? = null,
        useSmartSwitchKey: Int? = null,
        bilingualAutoRestore: Int? = null,
        standaloneW: Int? = null,
        quickTelex: Int? = null,
        quickConsonant: Int? = null,
        wordStateMode: WordStateMode? = null
    ) {
        VietnameseEngineState.shared.syncConfig(
            language, inputType, checkSpelling, useModernOrthography,
            restoreIfWrongSpelling, fixRecommendBrowser, useSmartSwitchKey, bilingualAutoRestore,
            standaloneW, quickTelex, quickConsonant, wordStateMode
        )
    }

    fun resetSession(): Boolean {
        return VietnameseEngineState.shared.resetSession()
    }

    fun handleKeyEvent(keyCode: Int, capsStatus: Int = 0, otherControlKey: Boolean = false): HookSnapshot {
        return VietnameseEngineState.shared.handleKeyEvent(keyCode.toUShort(), capsStatus, otherControlKey)
    }

    fun handleKeyEventCommitFirst(
        keyCode: Int,
        capsStatus: Int = 0,
        isOtherControlKey: Boolean = false,
        commitCallback: (HookSnapshot) -> Unit
    ): HookSnapshot {
        return VietnameseEngineState.shared.handleKeyEventCommitFirst(
            keyCode.toUShort(),
            capsStatus,
            isOtherControlKey,
            commitCallback
        )
    }

    fun getComposedWord(): String {
        return VietnameseEngineState.shared.getComposedWord()
    }

    fun getWordContext(keyCode: Int? = null): OKWordContext {
        return VietnameseEngineState.shared.getWordContext(keyCode?.toUShort())
    }

    fun effectiveLanguagePriority(): LanguagePriority = VietnameseEngineState.shared.lock.withLock {
        VietnameseEngineState.shared.effectiveLanguagePriority()
    }

    fun reconstructedRawKeys(): List<UInt> = VietnameseEngineState.shared.lock.withLock {
        VietnameseEngineState.shared.reconstructedRawKeys()
    }

    fun keyTimings(mode: WordStateMode): KeyTimingSummary? = VietnameseEngineState.shared.keyTimings(mode)

    fun lastPreviousWord(): String? = VietnameseEngineState.shared.lock.withLock {
        VietnameseEngineState.shared.previousWords.lastOrNull()?.composedString
    }
}
