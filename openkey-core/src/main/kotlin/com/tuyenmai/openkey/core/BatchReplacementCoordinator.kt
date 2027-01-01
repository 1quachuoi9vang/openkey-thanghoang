package com.tuyenmai.openkey.core

interface TextCommitterTarget {
    fun beginBatchEdit(): Boolean
    fun endBatchEdit(): Boolean
    fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean
    fun commitText(text: CharSequence, newCursorPosition: Int): Boolean
    fun performEditorAction(actionId: Int): Boolean
    fun moveCursorBy(deltaChars: Int): Boolean
    fun deletePreviousWord(): Boolean
    fun deleteSelectionIfAny(): Boolean = false
    fun deleteSingleBackward(): Int = if (deleteSurroundingText(1, 0)) 1 else 0
    fun sendEnterKey(): Boolean = false

    /** Up to [length] characters before the cursor, or null if the editor cannot say. */
    fun textBeforeCursor(length: Int): CharSequence? = null
}

class BatchReplacementCoordinator {
    var expectedCursorPosition: Int = 0
        private set
    var currentSelEnd: Int = 0
        private set
    var hasKnownSelection: Boolean = false
        private set
    var isCursorAnchorKnown: Boolean = true
        private set

    val hasActiveSelection: Boolean
        get() = (isCursorAnchorKnown || hasKnownSelection) && expectedCursorPosition >= 0 && currentSelEnd != expectedCursorPosition

    private val pendingExpectedCursors = ArrayDeque<Int>(32)
    private var unanchoredPendingOps: Int = 0

    /** What this keyboard last wrote before the cursor; empty once the cursor went anywhere else. */
    private val writtenTail = StringBuilder()

    private fun recordTail(deletedCount: Int, text: CharSequence = "") {
        writtenTail.setLength((writtenTail.length - deletedCount).coerceAtLeast(0))
        writtenTail.append(text)
        if (writtenTail.length > TAIL_LENGTH) writtenTail.delete(0, writtenTail.length - TAIL_LENGTH)
    }

    /** True unless the editor shows other text before its cursor than this keyboard last wrote there. */
    private fun cursorIsAfterWrittenText(target: TextCommitterTarget?): Boolean {
        if (writtenTail.isEmpty()) return true
        val shown = target?.textBeforeCursor(writtenTail.length) ?: return true
        // Web editors show a trailing space as a no-break space.
        return shown.toString().replace('\u00A0', ' ') == writtenTail.toString().replace('\u00A0', ' ')
    }

    private fun enqueueExpectedCursor(pos: Int) {
        if (pendingExpectedCursors.lastOrNull() == pos) return
        if (pendingExpectedCursors.size >= 32) {
            pendingExpectedCursors.removeFirst()
        }
        pendingExpectedCursors.addLast(pos)
    }

    fun resetExpectedCursor(position: Int = 0, knownSelection: Boolean = false) {
        writtenTail.setLength(0)
        pendingExpectedCursors.clear()
        unanchoredPendingOps = 0
        if (position < 0) {
            isCursorAnchorKnown = false
            expectedCursorPosition = 0
            currentSelEnd = 0
            hasKnownSelection = false
        } else {
            isCursorAnchorKnown = true
            expectedCursorPosition = position
            currentSelEnd = position
            hasKnownSelection = knownSelection
        }
    }

    fun resetExpectedSelection(selStart: Int, selEnd: Int) {
        writtenTail.setLength(0)
        pendingExpectedCursors.clear()
        unanchoredPendingOps = 0
        if (selStart < 0) {
            isCursorAnchorKnown = false
            expectedCursorPosition = 0
            currentSelEnd = 0
            hasKnownSelection = false
        } else {
            isCursorAnchorKnown = true
            expectedCursorPosition = selStart
            currentSelEnd = selEnd
            hasKnownSelection = true
        }
    }

    fun onSelectionDeleted() {
        writtenTail.setLength(0)
        val collapsed = minOf(expectedCursorPosition, currentSelEnd).coerceAtLeast(0)
        pendingExpectedCursors.clear()
        unanchoredPendingOps = 0
        expectedCursorPosition = collapsed
        currentSelEnd = collapsed
        hasKnownSelection = false
        enqueueExpectedCursor(collapsed)
    }

    fun recordSelfDelete(deletedCount: Int) {
        if (deletedCount <= 0) return
        recordTail(deletedCount)
        hasKnownSelection = false
        if (!isCursorAnchorKnown) {
            unanchoredPendingOps++
            return
        }
        expectedCursorPosition = (expectedCursorPosition - deletedCount).coerceAtLeast(0)
        currentSelEnd = expectedCursorPosition
        enqueueExpectedCursor(expectedCursorPosition)
    }

    fun onCursorMovedByTrackpad(deltaChars: Int): Int {
        writtenTail.setLength(0)
        if (!isCursorAnchorKnown) {
            unanchoredPendingOps++
            return 0
        }
        expectedCursorPosition = (expectedCursorPosition + deltaChars).coerceAtLeast(0)
        currentSelEnd = expectedCursorPosition
        enqueueExpectedCursor(expectedCursorPosition)
        return expectedCursorPosition
    }

    /**
     * Replaces [backspaceCount] characters before the cursor with [replacement]. False if the editor refused:
     * nothing is written after a refused delete, because [replacement] only fits the text without those characters.
     */
    fun commitBatch(
        target: TextCommitterTarget,
        backspaceCount: Int,
        replacement: CharSequence
    ): Boolean {
        val deletes = backspaceCount > 0
        val inserts = replacement.isNotEmpty()
        var deleted = false
        var inserted = false
        target.beginBatchEdit()
        try {
            // Some editors delete and still answer false, so a refusal counts only while the text is still there.
            deleted = deletes && (target.deleteSurroundingText(backspaceCount, 0) || !cursorIsAfterWrittenText(target))
            inserted = inserts && (deleted || !deletes) && target.commitText(replacement, 1)
        } finally {
            target.endBatchEdit()
        }
        if (deleted || inserted) {
            hasKnownSelection = false
            recordTail(if (deleted) backspaceCount else 0, if (inserted) replacement else "")
            if (isCursorAnchorKnown) {
                if (deleted) {
                    expectedCursorPosition = (expectedCursorPosition - backspaceCount).coerceAtLeast(0)
                    enqueueExpectedCursor(expectedCursorPosition)
                }
                if (inserted) {
                    expectedCursorPosition += replacement.length
                    enqueueExpectedCursor(expectedCursorPosition)
                }
            } else {
                unanchoredPendingOps++
            }
            currentSelEnd = expectedCursorPosition
        }
        return deleted == deletes && inserted == inserts
    }

    /**
     * Called when the framework reports cursor/selection updates. A report of an earlier position is either late
     * or the user's tap on it, and only the text before the cursor in [target] tells them apart.
     * Returns true if an external jump occurred and the engine session was reset.
     */
    fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        target: TextCommitterTarget? = null
    ): Boolean {
        if (newSelStart != newSelEnd) {
            hasKnownSelection = true
            isCursorAnchorKnown = true
            pendingExpectedCursors.clear()
            unanchoredPendingOps = 0
            expectedCursorPosition = newSelStart
            currentSelEnd = newSelEnd
            writtenTail.setLength(0)
            VietnameseEngine.resetSession()
            return true
        }

        hasKnownSelection = false
        currentSelEnd = newSelEnd

        if (newSelStart < 0) {
            pendingExpectedCursors.clear()
            unanchoredPendingOps = 0
            isCursorAnchorKnown = false
            return false
        }

        if (!isCursorAnchorKnown) {
            isCursorAnchorKnown = true
            expectedCursorPosition = newSelStart
            if (unanchoredPendingOps > 0) {
                unanchoredPendingOps--
            }
            return false
        }

        val matchIdx = pendingExpectedCursors.indexOf(newSelStart)
        if (matchIdx >= 0 && (newSelStart == expectedCursorPosition || cursorIsAfterWrittenText(target))) {
            repeat(matchIdx + 1) {
                pendingExpectedCursors.removeFirst()
            }
            currentSelEnd = expectedCursorPosition
            return false
        }

        if (unanchoredPendingOps > 0 &&
            newSelStart >= expectedCursorPosition &&
            (newSelStart - expectedCursorPosition) <= unanchoredPendingOps
        ) {
            val consumed = (newSelStart - expectedCursorPosition).coerceAtLeast(1)
            unanchoredPendingOps = (unanchoredPendingOps - consumed).coerceAtLeast(0)
            expectedCursorPosition = newSelStart
            return false
        }

        if (pendingExpectedCursors.isEmpty() && newSelStart == expectedCursorPosition) {
            return false
        }

        // External cursor jump
        pendingExpectedCursors.clear()
        unanchoredPendingOps = 0
        expectedCursorPosition = newSelStart
        writtenTail.setLength(0)
        VietnameseEngine.resetSession()
        return true
    }

    private companion object {
        const val TAIL_LENGTH = 16
    }
}

