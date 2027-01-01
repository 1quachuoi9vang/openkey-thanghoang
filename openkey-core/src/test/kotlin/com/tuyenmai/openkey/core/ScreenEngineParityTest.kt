package com.tuyenmai.openkey.core

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

/** The editor must always show exactly what the engine believes it has composed. */
class ScreenEngineParityTest {

    private class Editor : TextCommitterTarget {
        val text = StringBuilder()
        var cursor = 0
        lateinit var coordinator: BatchReplacementCoordinator
        override fun beginBatchEdit() = true
        override fun endBatchEdit() = true
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            val n = minOf(beforeLength, cursor)
            text.delete(cursor - n, cursor)
            cursor -= n
            return true
        }
        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            this.text.insert(cursor, text)
            cursor += text.length
            return true
        }
        override fun sendKeyChar(char: Char) = commitText(char.toString(), 1)
        override fun performEditorAction(actionId: Int) = true
        override fun moveCursorBy(deltaChars: Int): Boolean {
            cursor = coordinator.onCursorMovedByTrackpad(deltaChars).coerceIn(0, text.length)
            return true
        }
        override fun deletePreviousWord() = true
        val head get() = text.substring(0, cursor)
        val tail get() = text.substring(cursor)
    }

    /** `<` is backspace, `^` is a one-character trackpad drag to the left. */
    private class Keyboard(inputType: Int = 0, modern: Int = 1, quick: Int = 0) {
        val editor = Editor()
        val smartSwitch = SmartSwitchStore(InMemoryKeyValueStorage())
        val controller: KeyboardSessionController

        init {
            VietnameseEngine.initEngine()
            VietnameseEngine.syncConfig(
                language = 1, inputType = inputType, checkSpelling = 1, useModernOrthography = modern, restoreIfWrongSpelling = 1,
                useSmartSwitchKey = 1, bilingualAutoRestore = 1, standaloneW = 1, quickTelex = quick, quickConsonant = quick
            )
            AutoWordingEngine.shared.asyncCandidateExecutionEnabled = false
            controller = KeyboardSessionController(
                settingsStore = OpenKeySettingsStore(InMemoryKeyValueStorage()).apply {
                    quickTelexEnabled = quick == 1
                    quickConsonantEnabled = quick == 1
                },
                smartSwitchStore = smartSwitch, committer = editor
            )
            editor.coordinator = controller.batchCoordinator
            AutoWordingEngine.shared.syncConfig(isEnabled = true, grammarRepair = true, shorthandExpansion = false, candidateSuggestions = false)
            controller.onStartInput(EditorContext(packageName = PACKAGE))
        }

        fun press(ch: Char) {
            val old = editor.cursor
            when (ch) {
                ' ' -> controller.onKeyAction(KeyAction.Space)
                '<' -> controller.onKeyAction(KeyAction.Backspace)
                '^' -> controller.onMoveCursor(-1)
                else -> controller.onKeyAction(KeyAction.CommitChar(ch.toString()))
            }
            if (editor.cursor != old) controller.onUpdateSelection(old, old, editor.cursor, editor.cursor)
        }

        fun type(keys: String): String {
            keys.forEach(::press)
            return editor.text.toString()
        }
    }

    private companion object {
        const val PACKAGE = "com.zalo"
    }

    @AfterEach
    fun tearDown() {
        VietnameseEngine.initEngine()
        AutoWordingEngine.shared.syncConfig(isEnabled = false, grammarRepair = false, shorthandExpansion = false, candidateSuggestions = false)
    }

    @Test
    fun `trackpad drag ends composition so the next key edits only at the cursor`() {
        assertEquals("too", Keyboard().type("to^o"))
        assertEquals("tôia đi", Keyboard().type("tooi ddi^^^a"))
        assertEquals("dtiếng", Keyboard().type("tieengs^^^^^d"))
    }

    @Test
    fun `English words are temporary context and never switch or persist the app language`() {
        for ((keys, expected) in listOf(
            "ship code test tooi ddi " to "ship code test tôi đi ",
            "ib fb mess tooi " to "ib fb mess tôi ",
            "this is good, tooi ddi " to "this is good, tôi đi "
        )) {
            val kb = Keyboard()
            assertEquals(expected, kb.type(keys))
            assertEquals(1, kb.controller.editorUiState.language)
            assertEquals(1, kb.smartSwitch.getAppLanguage(PACKAGE))
        }
        assertEquals("the best of tét", Keyboard().type("the best of test <"), "Undo must also work on the third English word")
    }

    @Test
    fun `replacement covers every character the engine changed`() {
        for (keys in listOf("huowngso", "nguowio", "caaus<xuw", "chiacaw")) {
            val kb = Keyboard()
            kb.type(keys)
            assertEquals(VietnameseEngine.getComposedWord(), kb.editor.text.toString(), "Screen after '$keys'")
        }
    }

    @Test
    fun `noisy typing never desynchronizes screen and engine`() {
        val dict = VietnameseDictionary
        val phrases = dict.shared.compoundBigrams.flatMap { (first, nexts) -> nexts.map { "$first $it" } }
            .map { phrase -> phrase.split(" ").joinToString(" ") { dict.canonicalTelexKey(it).replace("đ", "dd") } } +
            listOf("test", "file", "this is", "too", "ship", "good", "deadline")
        val random = Random(7)
        val state = VietnameseEngineState.shared
        fun composing() = if (state.spaceCount == 0 && state.specialChar.isEmpty()) VietnameseEngine.getComposedWord() else ""

        repeat(6000) { round ->
            val isVni = round % 4 == 1
            val kb = Keyboard(inputType = if (isVni) 1 else 0, modern = if (round % 4 == 2) 0 else 1, quick = if (round % 4 == 3) 1 else 0)
            val noise = if (isVni) "12345678" else "aeosnw,."
            val history = StringBuilder()
            val source = List(3) { phrases[random.nextInt(phrases.size)] }.joinToString(" ")
            for (key in source) {
                val burst = when (random.nextInt(40)) {
                    0, 1, 2 -> "<$key"
                    3, 4 -> "$key${noise[random.nextInt(8)]}<"
                    5 -> "$key^"
                    6, 7, 8, 9 -> if (isVni && key != ' ') "$key${noise[random.nextInt(8)]}" else key.toString()
                    else -> key.toString()
                }
                for (ch in burst) {
                    val headBefore = kb.editor.head
                    val tailBefore = kb.editor.tail
                    val composedBefore = composing()
                    kb.press(ch)
                    history.append(ch)
                    if (ch.isLetterOrDigit() && (ch.isLetter() || composedBefore.isNotEmpty())) {
                        assertEquals(headBefore.dropLast(composedBefore.length) + composing(), kb.editor.head, "Head after '$history'")
                    } else if (ch != '^') {
                        assertTrue(kb.editor.head.endsWith(composing()), "Composition after '$history'")
                    }
                    if (ch != '^') assertEquals(tailBefore, kb.editor.tail, "Text after the cursor changed by '$history'")
                }
            }
        }
    }
}
