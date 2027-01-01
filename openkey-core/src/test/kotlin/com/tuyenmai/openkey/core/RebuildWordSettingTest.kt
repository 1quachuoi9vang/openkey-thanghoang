package com.tuyenmai.openkey.core

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RebuildWordSettingTest {

    private val store = OpenKeySettingsStore(InMemoryKeyValueStorage())
    private val controller = KeyboardSessionController(settingsStore = store, committer = null)

    @AfterEach
    fun tearDown() {
        store.rebuildWordEnabled = false
        controller.dispose()
        VietnameseEngine.resetSession()
        AutoWordingEngine.shared.syncConfig(
            isEnabled = false, grammarRepair = false, shorthandExpansion = false, candidateSuggestions = false
        )
    }

    @Test
    fun `setting is off by default and switches the engine both ways`() {
        assertFalse(store.rebuildWordEnabled)
        assertFalse(store.snapshot().rebuildWordEnabled)
        assertEquals(WordStateMode.default, VietnameseEngineState.shared.wordStateMode)

        store.rebuildWordEnabled = true
        assertTrue(store.snapshot().rebuildWordEnabled)
        assertEquals(WordStateMode.REPLAY, VietnameseEngineState.shared.wordStateMode)

        store.rebuildWordEnabled = false
        assertEquals(WordStateMode.default, VietnameseEngineState.shared.wordStateMode)
    }

    @Test
    fun `a saved setting applies when the keyboard starts`() {
        val saved = OpenKeySettingsStore(InMemoryKeyValueStorage()).apply { rebuildWordEnabled = true }
        KeyboardSessionController(settingsStore = saved, committer = null).dispose()
        assertEquals(WordStateMode.REPLAY, VietnameseEngineState.shared.wordStateMode)
    }

    @Test
    fun `each mode times only its own in-word keys`() {
        val engine = VietnameseEngineState(WordStateMode.LEGACY).apply { initEngine() }
        fun type(keys: String) = keys.forEach { ch ->
            val (code, caps) = if (ch == ' ') VietnameseData.KEY_SPACE to 0 else VietnameseData.charToKeyCode(ch).let { it.first.toUShort() to it.second }
            engine.handleKeyEvent(code, caps)
        }
        assertNull(engine.keyTimings(WordStateMode.LEGACY))
        type("tieengs ")
        assertEquals(7, engine.keyTimings(WordStateMode.LEGACY)?.keyCount)
        assertNull(engine.keyTimings(WordStateMode.REPLAY))

        engine.syncConfig(wordStateMode = WordStateMode.REPLAY)
        type("vieejt")
        assertEquals(7, engine.keyTimings(WordStateMode.LEGACY)?.keyCount)
        assertEquals(6, engine.keyTimings(WordStateMode.REPLAY)?.keyCount)
    }

    @Test
    fun `timings summarize the most recent keys`() {
        val timings = KeyTimings(capacity = 200)
        assertNull(timings.summary())
        timings.record(5)
        assertEquals(KeyTimingSummary(keyCount = 1, medianNanos = 5, p99Nanos = 5), timings.summary())
        for (nanos in 1L..400L) timings.record(nanos)
        assertEquals(KeyTimingSummary(keyCount = 200, medianNanos = 300, p99Nanos = 398), timings.summary())
    }

    @Test
    fun `timing text names each engine and its numbers`() {
        val timing = KeyTimingSummary(keyCount = 1_200, medianNanos = 41_000, p99Nanos = 187_000)
        for (lang in OpenKeyL10n.Language.entries) {
            val (legacy, replay) = WordStateMode.entries.map { OpenKeyL10n.Debug.keyTiming(lang, it, timing) }
            assertNotEquals(legacy, replay)
            for (text in listOf(legacy, replay)) assertTrue(listOf("187 µs", "41 µs", "1200").all { it in text }, text)
            assertTrue(OpenKeyL10n.Debug.keyTiming(lang, WordStateMode.REPLAY, null).isNotBlank())
        }
    }
}
