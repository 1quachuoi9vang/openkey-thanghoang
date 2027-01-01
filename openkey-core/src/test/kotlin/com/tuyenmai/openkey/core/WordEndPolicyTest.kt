package com.tuyenmai.openkey.core

import com.tuyenmai.openkey.core.WordEndDecision.CollapseDuplicate
import com.tuyenmai.openkey.core.WordEndDecision.Correct
import com.tuyenmai.openkey.core.WordEndDecision.CorrectPair
import com.tuyenmai.openkey.core.WordEndDecision.Keep
import com.tuyenmai.openkey.core.WordEndDecision.Restore
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WordEndPolicyTest {
    private val asTyped = Keep(KeepReason.NO_BETTER_TEXT)
    private val toned = TelexTrace(hasDiacritic = true, onlyTelexTones = true)

    private fun previous(typed: String, composed: String = typed, english: Boolean = composed == typed) =
        PreviousWordEntry(typed, composed, BilingualAutoSwitchEngine.stringToTargetKeys(typed), emptyList(), english)

    private fun after(vararg words: PreviousWordEntry) = WordContext(
        previousWords = words.toList(),
        priority = if (words.lastOrNull()?.wasRestoredToEnglish == true) LanguagePriority.ENGLISH_FIRST else LanguagePriority.VIETNAMESE_FIRST
    )

    private fun decide(typed: String, composed: String = typed, telex: TelexTrace = TelexTrace(), context: WordContext = after()) =
        WordEndPolicy.decide(WordEndInput(typed = typed, composed = composed, telex = telex, context = context))

    @Test
    fun `keeps a valid syllable and restores an English word that Telex rewrote`() {
        assertEquals(asTyped, decide("daats", "đất", TelexTrace(hasDiacritic = true)))
        assertEquals(Restore(RestoreSource.TYPED), decide("test", "tét", toned))
    }

    @Test
    fun `corrects typos in either language`() {
        assertEquals(Correct("the"), decide("teh"))
        assertEquals(Correct("nghĩa"), decide("ngiax", "ngĩa", toned))
    }

    @Test
    fun `a locked word and an uppercase stroke abbreviation win over every correction`() {
        val locked = WordEndInput(typed = "teh", lockedWord = "Teh", context = after())
        assertEquals(Keep(KeepReason.LOCKED), WordEndPolicy.decide(locked))
        assertEquals(Keep(KeepReason.ABBREVIATION), decide("DDT", "ĐT", TelexTrace(capsKeyCount = 3, hasDiacritic = true, isStrokeAbbreviation = true)))
    }

    @Test
    fun `an English word pulls the homograph before it back to its typed form`() {
        val context = after(previous("this", "thí"))
        assertEquals(Restore(RestoreSource.TYPED, precedingWords = 1), decide("is", "í", toned, context))
        assertEquals(Correct("the", precedingWords = 1), decide("teh", context = context))
    }

    @Test
    fun `a rewrite longer than the output buffer leaves the preceding words alone`() {
        val context = after(previous("this", "thí"), previous("responsibilities"))
        assertEquals(Restore(RestoreSource.TYPED, precedingWords = 2), decide("possible", "posible", TelexTrace(droppedKey = true), context))
        assertEquals(Restore(RestoreSource.TYPED), decide("possibility", "posibility", TelexTrace(droppedKey = true), context))
    }

    @Test
    fun `duplicates and two-word grammar rewrite the previous word only at a space`() {
        val you = after(previous("You"))
        assertEquals(Correct("were"), decide("was", "ứa", toned, you))
        assertEquals(CorrectPair("An", "hour"), decide("hour", context = after(previous("A"))))
        val the = after(previous("the"))
        assertEquals(CollapseDuplicate, decide("the", context = the))
        assertEquals(asTyped, WordEndPolicy.decide(WordEndInput(typed = "the", breakKey = VietnameseData.KEY_COMMA, context = the)))
    }

    @Test
    fun `the English layout corrects English only, and only when grammar repair is on`() {
        fun english(typed: String, grammar: Boolean = true, wordStartOk: Boolean = true) = WordEndPolicy.decide(
            WordEndInput(typed = typed, vietnameseLayout = false, grammar = grammar, context = WordContext(wordStartOk = wordStartOk))
        )
        assertEquals(Correct("The"), english("Teh"))
        assertEquals(Correct("I'm"), english("im"))
        assertEquals(asTyped, english("ngiax"))
        assertEquals(asTyped, english("teh", grammar = false))
        assertEquals(asTyped, english("teh", wordStartOk = false))
    }

    private fun typeInVietnameseLayout(text: String) = BilingualAutoSwitchTest.VirtualScreen().apply { typeASCII(text) }.text

    private fun assertTyping(vararg cases: Pair<String, String>) =
        cases.forEach { (typed, expected) -> assertEquals(expected, typeInVietnameseLayout(typed), "Typing '$typed'") }

    @Test
    fun `English words outside the lexicon stay as typed`() = assertTyping(
        "with boasts " to "with boasts ", "tooi boasts " to "tôi boasts ", "with wright " to "with wright ",
        "with suite " to "with suite ", "with beta " to "with beta ", "persist " to "persist ",
        "thx " to "thx ", "hok " to "hok "
    )

    @Test
    fun `a stroke d followed by consonants is a Vietnamese abbreviation in any case`() = assertTyping(
        "ddc " to "đc ", "tooi ddc " to "tôi đc ", "with ddc " to "with đc ", "ddk, " to "đk, ", "ddt " to "đt ",
        "Ddc " to "Đc ", "DDC " to "ĐC ",
        "hdd " to "hdd ", "ddr " to "ddr ", "ddl " to "ddl ", "ddtj " to "đạt ", "ddos " to "đó ", "ddwngf " to "đừng ", "ddi " to "đi "
    )

    @Test
    fun `an abbreviation takes the sentence capital`() {
        val settings = AutoWordingEngine.shared
        val before = settings.isEnabled to settings.grammarRepairEnabled
        settings.isEnabled = true
        settings.grammarRepairEnabled = true
        try {
            assertTyping("xong. ddc roofi " to "xong. Đc rồi ", "xong. DDC roofi " to "xong. ĐC rồi ")
        } finally {
            settings.isEnabled = before.first
            settings.grammarRepairEnabled = before.second
        }
    }

    @Test
    fun `real words one slip away from a lexicon word stay as typed`() {
        for (word in listOf("wrap", "scrap", "crop", "crops", "fries", "alter", "arise", "exits", "unclear", "necessity", "waffle")) {
            assertTyping("$word " to "$word ", "with $word " to "with $word ", "tooi $word " to "tôi $word ")
        }
    }

    @Test
    fun `cancelling a mark by doubling its key still works`() = assertTyping(
        "tesst " to "test ", "casst " to "cast ", "iff " to "if ", "with iff " to "with iff "
    )

    @Test
    fun `a key dropped by spelling checks comes back unless it was doubled, also with auto-restore off`() {
        fun decide(typed: String, accepted: String) = WordEndPolicy.decide(
            WordEndInput(
                typed = typed, accepted = accepted, composed = accepted, bilingual = false,
                telex = TelexTrace(droppedKey = true, spellingLocked = true), context = after()
            )
        )
        assertEquals(Restore(RestoreSource.TYPED), decide("disaster", "disater"))
        assertEquals(Restore(RestoreSource.ACCEPTED), decide("casstle", "castle"))
    }

    @Test
    fun `Vietnamese readings of loanwords still win`() = assertTyping(
        "meme " to "mêm ", "taxi " to "tãi ", "mongo " to "mông ", "with meme " to "with mêm "
    )

    @Test
    fun `an English fix needs a margin of 5`() = assertTyping(
        "with dierctor " to "with director ", "tooi dierctor " to "tôi director ",
        "with poeople " to "with poeople ", "tooi poeople " to "tôi poeople "
    )

    @Test
    fun `a Vietnamese fix needs a margin of 1 after English and 5 otherwise`() = assertTyping(
        "with uboonf " to "with buồn ", "with bhoonf " to "with bhoonf ", "tooi bhoonf " to "tôi buồn "
    )

    @Test
    fun `both layouts give the same English corrections`() {
        for (word in listOf("teh", "dierctor", "poeople", "suite", "beta", "boasts", "somethnig", "dont")) {
            val context = WordContext(previousWords = listOf(previous("with")))
            val english = WordEndPolicy.decide(WordEndInput(typed = word, vietnameseLayout = false, context = context))
            assertEquals(english, decide(word, context = context), word)
        }
    }
}
