package com.tuyenmai.openkey.core

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class TypedTextCandidateTest {
    private val engine = AutoWordingEngine.shared

    @BeforeEach
    fun setUp() = engine.syncConfig(isEnabled = true, grammarRepair = true, shorthandExpansion = false, candidateSuggestions = true)

    @AfterEach
    fun tearDown() = engine.syncConfig(isEnabled = false, grammarRepair = false, shorthandExpansion = false, candidateSuggestions = false)

    private fun candidates(typed: String, composed: String, priority: LanguagePriority = LanguagePriority.VIETNAMESE_FIRST) =
        engine.computeCurrentWordCandidates(rawStem = typed, currentSyllable = composed, languagePriority = priority).map { it.text }

    @Test
    fun `an unknown word that Telex turned into a rare syllable takes the last slot`() {
        assertEquals("teens", candidates("teens", "tến").last())
        assertEquals("Teens", candidates("Teens", "Tến").last())
        assertTrue(candidates("teens", "tến").size <= 3)
    }

    @Test
    fun `a common Vietnamese word offers its letters only after an English word`() {
        assertFalse("ddeen" in candidates("ddeen", "đên"))
        assertFalse("bieets" in candidates("bieets", "biết"))
        assertFalse("bieet" in candidates("bieet", "biêt"))
        assertEquals("bieets", candidates("bieets", "biết", LanguagePriority.ENGLISH_FIRST).last())
    }

    @Test
    fun `nothing is offered when the letters are already on screen or contain VNI digits`() {
        assertEquals(1, candidates("tan", "tan").count { it == "tan" })
        assertFalse("te6n1" in candidates("te6n1", "tến"))
    }

    @Test
    fun `choosing the typed letters replaces the syllable`() {
        val screen = SmoothArchitectureTest.MockTextCommitterTarget()
        val controller = KeyboardSessionController(
            settingsStore = OpenKeySettingsStore(InMemoryKeyValueStorage()).apply { language = 1 }, committer = screen
        )
        controller.onStartInput(EditorContext(InputContextEvaluator.TYPE_CLASS_TEXT, InputContextEvaluator.IME_ACTION_DONE, "test"))
        "teens".forEach { controller.onKeyAction(KeyAction.CommitChar(it.toString())) }
        assertEquals("tến", screen.textBuffer.toString())
        val typed = engine.computeCurrentWordCandidates(rawStem = "teens", currentSyllable = "tến").last()
        controller.onCandidateSelected(typed)
        controller.dispose()
        assertEquals("teens ", screen.textBuffer.toString())
    }
}
