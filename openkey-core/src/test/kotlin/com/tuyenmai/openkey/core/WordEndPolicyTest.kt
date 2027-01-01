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
}
