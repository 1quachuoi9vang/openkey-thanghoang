package com.tuyenmai.openkey.core

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.Random

/** The key log alone must reproduce the word the live engine holds. */
class WordLogTest {

    private data class Setup(val inputType: Int = 0, val modern: Int = 1, val quick: Int = 0)

    private val telex = Setup()

    @BeforeEach
    fun setUp() = AutoWordingEngine.shared.syncConfig(
        isEnabled = true, grammarRepair = true, shorthandExpansion = false, candidateSuggestions = false, doubleSpacePeriod = false
    )

    @AfterEach
    fun tearDown() = AutoWordingEngine.shared.syncConfig(
        isEnabled = false, grammarRepair = false, shorthandExpansion = false, candidateSuggestions = false
    )

    @Test
    fun `log rebuilds words that were edited, re-entered or reverted`() {
        val cases = listOf(
            "tieengs<", "buoongr<<", "wares<s", "tiseeng", "these", "wwa", "offs", "kansas", "tieengs <s", "test <a", "test,<s",
            "too much <<a", "anh, <<a", "5x<", "5xem <r", "[a", "ta[a<<<s", "b".repeat(70) + "<".repeat(45) + "as"
        )
        for (keys in cases) assertTrue(checkEveryKey(telex, keys) > 0, "'$keys' must compare at least one word")
    }

    @Test
    fun `log rebuilds the word after every key of noisy typing`() {
        val syllables = VietnameseDictionary.shared.syllableSet.sorted()
        for (setup in listOf(telex, Setup(modern = 0), Setup(inputType = 1), Setup(quick = 1))) {
            val random = Random(41)
            val noise = if (setup.inputType == 1) "aeiouydnghtc0123456789[]<<<<  .,-" else "aeioueesssydnghtcwwfrxjzbklEST[]<<<<<  .,-1"
            var compared = 0
            repeat(6_000) {
                val words = List(2) { VietnameseDictionary.canonicalTelexKey(syllables[random.nextInt(syllables.size)]).replace("đ", "dd") }
                val keys = (words + "test ").joinToString(" ").map { if (random.nextInt(3) == 0) noise[random.nextInt(noise.length)] else it }
                compared += checkEveryKey(setup, keys.joinToString(""))
            }
            assertTrue(compared > 50_000, "Only $compared words compared for $setup")
        }
    }

    /** `<` is backspace. Returns how many keys left a word to compare. */
    private fun checkEveryKey(setup: Setup, keys: String): Int {
        val live = engine(setup)
        val rebuilt = engine(setup)
        var compared = 0
        keys.forEachIndexed { i, ch ->
            val (code, caps) = when (ch) {
                '<' -> VietnameseData.KEY_DELETE to 0
                ' ' -> VietnameseData.KEY_SPACE to 0
                else -> VietnameseData.charToKeyCode(ch).let { it.first.toUShort() to it.second }
            }
            live.handleKeyEvent(code, caps)
            if (live.spaceCount == 0 && live.specialChar.isEmpty()) {
                rebuilt.rebuildWord(live.wordLog)
                assertEquals(word(live), word(rebuilt), "After '${keys.take(i + 1)}'")
                if (live.index > 0) compared++
            }
        }
        return compared
    }

    private fun word(state: VietnameseEngineState) = listOf(
        state.getComposedWord(), state.typingWord.slice(0 until state.index), state.longWordHelper.toList(),
        state.keyStates.slice(0 until state.stateIndex), state.rawKeyStates.slice(0 until state.rawStateIndex),
        state.droppedKeys.toList(), state.tempDisableKey, state.hasDigitPrefix
    )

    private fun engine(setup: Setup) = VietnameseEngineState().apply {
        initEngine()
        syncConfig(
            language = 1, inputType = setup.inputType, checkSpelling = 1, useModernOrthography = setup.modern, restoreIfWrongSpelling = 1,
            bilingualAutoRestore = 1, standaloneW = 1, quickTelex = setup.quick, quickConsonant = setup.quick
        )
    }
}
