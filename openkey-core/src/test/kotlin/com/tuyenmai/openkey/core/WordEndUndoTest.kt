package com.tuyenmai.openkey.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** Every word-end conversion, in either layout, is reverted through the one [WordEndUndo] record. */
class WordEndUndoTest {

    private class TextField : TextCommitterTarget {
        val text = StringBuilder()
        override fun beginBatchEdit() = true
        override fun endBatchEdit() = true
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            text.setLength((text.length - beforeLength).coerceAtLeast(0))
            return true
        }
        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            this.text.append(text)
            return true
        }
        override fun sendKeyChar(char: Char): Boolean {
            text.append(char)
            return true
        }
        override fun performEditorAction(actionId: Int) = true
        override fun moveCursorBy(deltaChars: Int) = true
        override fun deletePreviousWord() = true
    }

    private inner class Session(val language: Int) {
        private val screen = TextField()
        private val settings = OpenKeySettingsStore(InMemoryKeyValueStorage()).also {
            it.language = language
            it.setCustomShorthand("brb", "be right back")
        }
        val controller = KeyboardSessionController(settingsStore = settings, committer = screen)
        val text: String get() = screen.text.toString()

        init {
            controller.onStartInput(editor)
        }

        fun type(keys: String): Session {
            for (ch in keys) {
                controller.onKeyAction(
                    when (ch) {
                        ' ' -> KeyAction.Space
                        '<' -> KeyAction.Backspace
                        else -> KeyAction.CommitChar(ch.toString())
                    }
                )
            }
            return this
        }
    }

    private val editor = EditorContext(
        inputType = InputContextEvaluator.TYPE_CLASS_TEXT,
        imeOptions = InputContextEvaluator.IME_ACTION_DONE,
        packageName = "com.test.app"
    )
    private val pending: WordEndUndo? get() = VietnameseEngineState.shared.wordEndUndo.pending

    @BeforeEach
    fun setUp() {
        VietnameseEngine.initEngine()
        VietnameseEngine.resetSession()
        VietnameseEngine.syncConfig(
            language = 1, inputType = 0, checkSpelling = 1, useModernOrthography = 1,
            restoreIfWrongSpelling = 1, bilingualAutoRestore = 1
        )
    }

    @Test
    fun bothLayoutsArmTheSameRecord() {
        for (language in 0..1) {
            val session = Session(language).type("teh ")
            assertEquals("the ", session.text)
            val record = checkNotNull(pending)
            assertEquals("teh" to "the ", record.before to record.after, "layout $language")
            session.type("<")
            assertEquals("teh", session.text)
            assertNull(pending)
            session.type(" ")
            assertEquals("teh ", session.text, "A reverted word stays verbatim, layout $language")
        }
    }

    @Test
    fun shorthandExpansionRevertsInBothLayouts() {
        for (language in 0..1) {
            val session = Session(language).type("brb ")
            assertEquals("be right back ", session.text)
            session.type("<")
            assertEquals("brb", session.text, "layout $language")
            session.type(" ")
            assertEquals("brb ", session.text, "layout $language")
        }
    }

    @Test
    fun wordsBeforeAnExpansionAreNotRewrittenAfterIt() {
        assertEquals("the be right back the ", Session(1).type("the brb the ").text)
    }

    @Test
    fun deletingPastARevertedWordReentersThePreviousOne() {
        for (separator in listOf(" ", "!")) {
            val session = Session(1).type("you was$separator")
            assertNotNull(pending, "'$separator'")
            session.type("<<<<<")
            assertEquals("yo", session.text)
            assertEquals("yo", VietnameseEngine.getComposedWord(), "'$separator'")
            assertNull(VietnameseEngine.lastPreviousWord(), "'$separator'")
        }
    }

    @Test
    fun keptWordsNeverArm() {
        val session = Session(1).type("mays ")
        assertEquals("máy ", session.text)
        assertNull(pending)
        assertEquals("máy", session.type("<").text)
    }

    @Test
    fun anythingButBackspaceEndsTheRecord() {
        for (language in 0..1) {
            val endings = mapOf<String, (Session) -> Unit>(
                "letter" to { it.type("a") },
                "space" to { it.type(" ") },
                "punctuation" to { it.type(",") },
                "cursor" to { it.controller.onMoveCursor(-1) },
                "selection" to { it.controller.onUpdateSelection(4, 4, 40, 40) },
                "word delete" to { it.controller.onDeletePreviousWord() },
                "field" to { it.controller.onStartInput(editor) },
                "language" to { it.controller.onKeyAction(KeyAction.SwitchLanguage) },
                "enter" to { it.controller.onKeyAction(KeyAction.Enter) }
            )
            for ((name, end) in endings) {
                val session = Session(language).type("teh ")
                assertNotNull(pending, "layout $language")
                end(session)
                assertNull(pending, "$name, layout $language")
            }
        }
    }

    @Test
    fun convertThenBackspaceRestoresTheScreenForRandomText() {
        val words = listOf(
            "teh", "test", "mays", "ngiax", "daats", "max", "six", "the", "dont", "brb", "tooi", "was",
            "good", "room", "khoong", "recieve", "im", "Teh", "see", "boasts", "has", "ben", "been"
        )
        val random = Random(20270101)
        var reverted = 0
        for (language in 0..1) repeat(1500) {
            val session = Session(language)
            repeat(random.nextInt(4)) { session.type(words.random(random) + " ") }
            session.type(words.random(random))
            val before = session.text
            session.type(listOf(" ", ",", ".", "!").random(random))
            val record = pending
            val converted = session.text
            session.type("<")
            if (record == null) {
                assertEquals(converted.dropLast(1), session.text, "layout $language after '$before'")
            } else {
                reverted++
                assertEquals(before, session.text, "layout $language, converted to '$converted'")
                session.type(" ")
                assertEquals("$before ", session.text, "layout $language, reverted word")
            }
        }
        assert(reverted > 500) { "Only $reverted conversions exercised" }
    }
}
