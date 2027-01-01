package com.tuyenmai.openkey.core

/** Vietnamese-layout buffers needed to keep editing the original word after an undo. */
class EngineWordSnapshot(
    val typingWord: List<UInt>,
    val keyStates: List<UInt>,
    val previousWords: List<PreviousWordEntry>,
    /** Length of the append-only typing history before the word ended. */
    val typingStateCount: Int
)

/**
 * One automatic word-end conversion. [before] and [after] are the full on-screen spans; [after] includes the separator.
 * [engine] is null in the English layout, which composes in [KeyboardSessionController].
 */
class WordEndUndo(
    val before: String,
    val after: String,
    val rawWord: String,
    val wordStartOk: Boolean,
    val previousWord: String = "",
    val engine: EngineWordSnapshot? = null
)

/**
 * The only undo state for word-end conversions in both layouts. Any edit other than an immediate backspace must end
 * [pending]. Confined to the key-event thread.
 */
class WordEndUndoSlot {
    var pending: WordEndUndo? = null
        private set

    /** Raw keys of the word the user just reverted; the next word end keeps it verbatim. */
    var lockedWord: String? = null
        private set

    fun arm(undo: WordEndUndo?) {
        pending = undo
    }

    fun disarm() {
        pending = null
    }

    fun take(): WordEndUndo? = pending.also { pending = null }

    fun lock(rawWord: String) {
        lockedWord = rawWord
    }

    fun unlock() {
        lockedWord = null
    }

    fun clear() {
        disarm()
        unlock()
    }
}
