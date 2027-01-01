package com.tuyenmai.openkey.core

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Random

/** Both modes must send the same edits and hold the same word after every key, until the cursor moves back into a finished word. */
class WordStateModeTest {

    private val setups: List<VietnameseEngineState.() -> Unit> = listOf(
        {}, { vUseModernOrthography = 0 }, { vInputType = 1 }, { vQuickTelex = 1; vQuickConsonant = 1 },
        { vCheckSpelling = 0; useSpellCheckingBefore = 0 }, { vBilingualAutoRestore = 0; vStandaloneW = 0 }
    )

    @BeforeEach
    fun setUp() = setGrammarRepair(true)

    @AfterEach
    fun tearDown() = AutoWordingEngine.shared.syncConfig(
        isEnabled = false, grammarRepair = false, shorthandExpansion = false, candidateSuggestions = false
    )

    @Test
    fun `modes agree on noisy sentences`() {
        val syllables = VietnameseDictionary.shared.syllableSet.sorted()
        for (setup in setups) {
            val random = Random(43)
            val pair = Pair(setup)
            repeat(3_000) {
                pair.reset()
                val words = List(3) { VietnameseDictionary.canonicalTelexKey(syllables[random.nextInt(syllables.size)]).replace("đ", "dd") }
                val keys = (words + "test ").joinToString(" ").map { if (random.nextInt(3) == 0) noise(random) else it }
                pair.type(keys.joinToString(""))
            }
        }
    }

    @Test
    fun `modes agree on words longer than the log`() {
        for (setup in setups) {
            val random = Random(47)
            val pair = Pair(setup)
            repeat(150) {
                pair.reset()
                pair.type("nghieng" + String(CharArray(250) { LONG_WORD_KEYS[random.nextInt(LONG_WORD_KEYS.length)] }) + " <s")
            }
        }
    }

    @Test
    fun `log stays bounded and a long word still takes tones`() {
        for (mode in WordStateMode.entries) {
            val engine = engine(mode) {}
            for (ch in "an<".repeat(200) + "s") press(engine, ch)
            assertTrue(engine.wordLog.events.size <= WordLog.MAX_EVENTS, "$mode")
        }
        val pair = Pair {}
        pair.type("toan" + "g<".repeat(60) + "s")
        assertEquals("toán", pair.replay.getComposedWord())
    }

    @Test
    fun `settings changed inside a word apply from the next key in both modes`() {
        val changes: List<VietnameseEngineState.() -> Unit> = listOf(
            { vInputType = 1 - vInputType }, { vUseModernOrthography = 1 - vUseModernOrthography }, { vCheckSpelling = 1 - vCheckSpelling },
            { vBilingualAutoRestore = 1 - vBilingualAutoRestore }, { vStandaloneW = 1 - vStandaloneW },
            { vQuickTelex = 1 - vQuickTelex }, { vQuickConsonant = 1 - vQuickConsonant },
            { setGrammarRepair(!AutoWordingEngine.shared.grammarRepairEnabled) }
        )
        val random = Random(53)
        val syllables = VietnameseDictionary.shared.syllableSet.sorted()
        for ((i, change) in changes.withIndex()) {
            repeat(2_000) {
                setGrammarRepair(true)
                val pair = Pair {}
                val keys = VietnameseDictionary.canonicalTelexKey(syllables[random.nextInt(syllables.size)]).replace("đ", "dd") + "ose"
                val at = 1 + random.nextInt(keys.length - 1)
                pair.type(keys.take(at))
                if (i == changes.lastIndex) pair.legacy.change() else { pair.legacy.change(); pair.replay.change() }
                pair.type(keys.drop(at) + "<<s ")
            }
        }
    }

    @Test
    fun `settings changed at any point keep a pending tone escape`() {
        for (at in 1..6) {
            val pair = Pair {}
            pair.type("tiseeng".take(at))
            for (engine in listOf(pair.legacy, pair.replay)) engine.vUseModernOrthography = 0
            pair.type("tiseeng".drop(at))
            assertEquals("tiếng", pair.replay.getComposedWord())
        }
    }

    @Test
    fun `switching modes inside a word keeps the word`() {
        val syllables = VietnameseDictionary.shared.syllableSet.sorted()
        val random = Random(59)
        val pair = Pair {}
        repeat(3_000) {
            pair.reset()
            for (ch in VietnameseDictionary.canonicalTelexKey(syllables[random.nextInt(syllables.size)]).replace("đ", "dd") + "<s< ") {
                pair.replay.wordStateMode = WordStateMode.entries[random.nextInt(2)]
                pair.type(ch.toString())
            }
        }
    }

    @Test
    fun `rebuild mode treats a separator and a backspace as if neither was typed`() {
        val vietnamese = VietnameseDictionary.shared.syllableSet.sorted().map { VietnameseDictionary.canonicalTelexKey(it).replace("đ", "dd") }
        val words = vietnamese + VietnameseDictionary.shared.englishWords.sorted().filter { it.all { ch -> ch in 'a'..'z' } }
        var compared = 0
        for ((i, keys) in words.withIndex()) {
            for (separator in " .[") {
                // A word that its separator rewrote goes back to what was typed through the undo instead.
                if (screen(keys + separator) != screen(keys) + separator) continue
                val next = listOf(" ", ".", "e", "d ", "t ", "s ", "w ", "<s ")[i % 8]
                assertEquals(screen(keys + next), screen("$keys$separator<$next")) { "'$keys$separator<$next'" }
                compared++
            }
        }
        assertTrue(compared > 30_000, "Only $compared words compared")
    }

    private fun screen(keys: String): String {
        val engine = engine(WordStateMode.REPLAY) {}
        val text = StringBuilder()
        for (ch in keys) {
            val edit = press(engine, ch)
            when {
                edit.code != HookCodeState.DO_NOTHING -> text.setLength(maxOf(0, text.length - edit.backspaceCount)).also { text.append(edit.decodedString) }
                ch == '<' -> text.setLength(maxOf(0, text.length - 1))
                else -> text.append(ch)
            }
        }
        return text.toString()
    }

    private inner class Pair(setup: VietnameseEngineState.() -> Unit) {
        val legacy = engine(WordStateMode.LEGACY, setup)
        val replay = engine(WordStateMode.REPLAY, setup)
        private val typed = StringBuilder()

        fun reset() {
            typed.clear()
            legacy.resetSession()
            replay.resetSession()
        }

        fun type(keys: String) {
            for (ch in keys) {
                typed.append(ch)
                val finished = replay.spaceCount > 0 || replay.specialChar.isNotEmpty()
                assertEquals(press(legacy, ch), press(replay, ch)) { "Edit after '$typed'" }
                if (ch == '<' && finished && replay.index > 0 && replay.wordLog.seed.glyphs.isEmpty()) {
                    assertEquals(legacy.getComposedWord(), replay.getComposedWord()) { "Reopened word after '$typed'" }
                    reset()
                    continue
                }
                assertEquals(word(legacy), word(replay)) { "Word after '$typed'" }
            }
        }
    }

    private fun engine(mode: WordStateMode, setup: VietnameseEngineState.() -> Unit) = VietnameseEngineState(mode).apply {
        initEngine()
        currentTimeMsProvider = { 0L }
        setup()
    }

    /** `<` is backspace. */
    private fun press(engine: VietnameseEngineState, ch: Char): HookSnapshot {
        val (code, caps) = when (ch) {
            '<' -> VietnameseData.KEY_DELETE to 0
            ' ' -> VietnameseData.KEY_SPACE to 0
            else -> VietnameseData.charToKeyCode(ch).let { it.first.toUShort() to it.second }
        }
        return engine.handleKeyEvent(code, caps)
    }

    private fun word(state: VietnameseEngineState) = listOf(
        state.typingWord.slice(0 until state.index), state.longWordHelper.toList(), state.keyStates.slice(0 until state.stateIndex),
        state.rawKeyStates.slice(0 until state.rawStateIndex), state.droppedKeys.toList(), state.tempDisableKey, state.hasDigitPrefix,
        state.wordStartOk, state.spaceCount, state.specialChar.toList(), state.typingStates.toList()
    )

    private fun noise(random: Random) = NOISE[random.nextInt(NOISE.length)]

    private fun setGrammarRepair(enabled: Boolean) = AutoWordingEngine.shared.syncConfig(
        isEnabled = true, grammarRepair = enabled, shorthandExpansion = false, candidateSuggestions = false, doubleSpacePeriod = true
    )

    private companion object {
        const val NOISE = "aeioueesssydnghtcwwfrxjzbklEST0123456789[]<<<<<<<  .,-"
        const val LONG_WORD_KEYS = "aeiouydnghtcwsfrxjzEST123<<<<<"
    }
}
