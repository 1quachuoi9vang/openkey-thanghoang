package com.tuyenmai.openkey.core

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** Editors that refuse edits, or report the cursor late, merged or not at all. */
class EditorFaultTest {

    private class FaultyEditor : MockTextCommitterTarget() {
        var refusesDelete = false
        var refusesCommit = false
        var deniesDeleting = false

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int) =
            !refusesDelete && super.deleteSurroundingText(beforeLength, afterLength) && !deniesDeleting

        override fun commitText(text: CharSequence, newCursorPosition: Int) =
            !refusesCommit && super.commitText(text, newCursorPosition)
    }

    /** `<` is backspace. Like a TextView, the editor reports the cursor only when a key moved it. */
    private class Keyboard(language: Int = 1) {
        val editor = FaultyEditor()
        val reports = ArrayDeque<Int>()
        private var reported = 0
        val controller: KeyboardSessionController

        init {
            VietnameseEngine.initEngine()
            VietnameseEngine.syncConfig(
                language = language, inputType = 0, checkSpelling = 1, useModernOrthography = 1, restoreIfWrongSpelling = 1,
                bilingualAutoRestore = 1, standaloneW = 1, quickTelex = 0, quickConsonant = 0
            )
            AutoWordingEngine.shared.asyncCandidateExecutionEnabled = false
            controller = KeyboardSessionController(
                settingsStore = OpenKeySettingsStore(InMemoryKeyValueStorage()).apply { this.language = language },
                committer = editor
            )
            AutoWordingEngine.shared.syncConfig(isEnabled = true, grammarRepair = false, shorthandExpansion = false, candidateSuggestions = false)
            controller.onStartInput(EditorContext(packageName = "com.zalo"))
        }

        val text get() = editor.textBuffer.toString()
        val head get() = editor.textBuffer.substring(0, editor.cursorPosition)

        fun press(ch: Char) {
            val old = editor.cursorPosition
            controller.onKeyAction(
                when (ch) {
                    ' ' -> KeyAction.Space
                    '<' -> KeyAction.Backspace
                    else -> KeyAction.CommitChar(ch.toString())
                }
            )
            if (editor.cursorPosition != old) reports.addLast(editor.cursorPosition)
        }

        /** Delivers the oldest report; true if it ended the word. */
        fun deliver(): Boolean {
            val position = reports.removeFirst()
            return controller.onUpdateSelection(reported, reported, position, position).also { reported = position }
        }

        fun deliverAll(): Boolean {
            var ended = false
            while (reports.isNotEmpty()) ended = deliver() || ended
            return ended
        }

        fun type(keys: String) = apply {
            for (ch in keys) {
                press(ch)
                deliverAll()
            }
        }

        /** All earlier reports have arrived, one by one or [merged], by the time a finger reaches the text. */
        fun tap(position: Int, merged: Boolean = false): Boolean {
            if (merged) while (reports.size > 1) reports.removeFirst()
            deliverAll()
            editor.cursorPosition = position
            reports.addLast(position)
            return deliverAll()
        }
    }

    private companion object {
        val WORDS = listOf("tieengs", "vieetj", "too", "cos", "nguwowif", "ddaau", "hours", "file", "the", "chuyeenr", "laf", "quas")
    }

    private fun phrase(random: Random) = buildString {
        repeat(3) {
            for (ch in WORDS[random.nextInt(WORDS.size)]) {
                append(ch)
                if (random.nextInt(12) == 0) append('<').append(ch)
            }
            append(if (random.nextInt(6) == 0) ". " else " ")
        }
    }

    @AfterEach
    fun tearDown() {
        VietnameseEngine.initEngine()
        AutoWordingEngine.shared.syncConfig(isEnabled = false, grammarRepair = false, shorthandExpansion = false, candidateSuggestions = false)
    }

    @Test
    fun `a tap inside the word after a key that did not move the cursor ends the word`() {
        for ((keys, position, expected) in listOf(
            Triple("too", 1, "tsô"),
            Triple("cos", 1, "csó"),
            Triple("tieengs", 4, "tiếnsg")
        )) {
            val kb = Keyboard().type(keys)
            assertTrue(kb.tap(position), "Tap in '$keys' must end the word")
            assertEquals(expected, kb.type("s").text, "'$keys', tap at $position, s")
        }
    }

    @Test
    fun `a tap after merged cursor reports ends the word`() {
        val kb = Keyboard()
        "toa<a".forEach(kb::press)
        assertTrue(kb.tap(2, merged = true))
        assertEquals("tosa", kb.type("s").text)
    }

    @Test
    fun `late or merged cursor reports never change what is typed`() {
        val random = Random(11)
        repeat(3000) {
            val keys = phrase(random)
            val expected = Keyboard().type(keys).text
            val kb = Keyboard()
            for (ch in keys) {
                kb.press(ch)
                if (random.nextInt(8) == 0) while (kb.reports.size > 1) kb.reports.removeFirst()
                while (kb.reports.isNotEmpty() && random.nextInt(3) != 0) {
                    assertFalse(kb.deliver(), "A late report ended the word in '$keys'")
                }
            }
            assertEquals(expected, kb.text, "Late reports changed '$keys'")
        }
    }

    @Test
    fun `after a tap the engine only holds text that is before the cursor`() {
        val random = Random(13)
        repeat(3000) {
            val keys = phrase(random).dropLast(random.nextInt(8))
            val kb = Keyboard()
            for (ch in keys) {
                kb.press(ch)
                while (kb.reports.isNotEmpty() && random.nextInt(3) != 0) kb.deliver()
            }
            val position = random.nextInt(kb.text.length + 1)
            kb.tap(position, merged = random.nextBoolean())
            assertTrue(kb.head.endsWith(kb.controller.composingWord), "'$keys' then a tap at $position in '${kb.text}' kept '${kb.controller.composingWord}'")
        }
    }

    @Test
    fun `an editor that refuses deletes gets the keys as typed`() {
        for (language in 0..1) for (keys in listOf("tieengs vieetj ", "nguwowif ddaau ", "teh hte ")) {
            val kb = Keyboard(language)
            kb.editor.refusesDelete = true
            assertEquals(keys, kb.type(keys).text, "language $language")
        }
    }

    @Test
    fun `an editor that deletes but answers false still gets Vietnamese`() {
        val kb = Keyboard()
        kb.editor.deniesDeleting = true
        assertEquals("tiếng việt ", kb.type("tieengs vieetj ").text)
    }

    @Test
    fun `a refused candidate leaves the text alone`() {
        val kb = Keyboard(language = 0).type("hel")
        kb.editor.refusesDelete = true
        assertFalse(kb.controller.onCandidateSelected(WordCandidate(0, "hello", CandidateKind.entries.first(), replaceLength = 3)))
        assertEquals("hel.", kb.type(".").text)
    }

    @Test
    fun `a refused backspace ends the word`() {
        val kb = Keyboard().type("toi")
        kb.editor.refusesDelete = true
        kb.type("<")
        assertEquals("", kb.controller.composingWord)
        kb.editor.refusesDelete = false
        assertEquals("tois", kb.type("s").text)
    }

    @Test
    fun `an editor that refuses text leaves no word behind`() {
        for (language in 0..1) {
            val kb = Keyboard(language).type("to")
            kb.editor.refusesCommit = true
            kb.type("i")
            assertEquals("", kb.controller.composingWord)
            assertEquals("", VietnameseEngine.getComposedWord())
            kb.editor.refusesCommit = false
            assertEquals("tos", kb.type("s").text)
        }
    }
}
