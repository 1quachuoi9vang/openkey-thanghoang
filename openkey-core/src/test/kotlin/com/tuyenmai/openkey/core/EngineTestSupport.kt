package com.tuyenmai.openkey.core

/** An editor that applies every edit and logs it. */
open class MockTextCommitterTarget : TextCommitterTarget {
    val callLog = mutableListOf<String>()
    val textBuffer = StringBuilder()
    var cursorPosition = 0
    var batchEditDepth = 0
    var onCommitCallback: ((CharSequence) -> Unit)? = null

    fun reset() {
        callLog.clear()
        textBuffer.clear()
        cursorPosition = 0
    }

    override fun beginBatchEdit(): Boolean {
        batchEditDepth++
        callLog.add("beginBatchEdit")
        return true
    }

    override fun endBatchEdit(): Boolean {
        batchEditDepth--
        callLog.add("endBatchEdit")
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        callLog.add("deleteSurroundingText($beforeLength, $afterLength)")
        val start = (cursorPosition - beforeLength).coerceAtLeast(0)
        textBuffer.delete(start, cursorPosition)
        cursorPosition = start
        return true
    }

    override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
        callLog.add("commitText(\"$text\", $newCursorPosition)")
        onCommitCallback?.invoke(text)
        textBuffer.insert(cursorPosition, text)
        cursorPosition += text.length
        return true
    }

    override fun textBeforeCursor(length: Int): CharSequence? =
        textBuffer.substring((cursorPosition - length).coerceAtLeast(0), cursorPosition)

    override fun performEditorAction(actionId: Int): Boolean {
        callLog.add("performEditorAction($actionId)")
        return true
    }

    override fun moveCursorBy(deltaChars: Int): Boolean {
        callLog.add("moveCursorBy($deltaChars)")
        cursorPosition = (cursorPosition + deltaChars).coerceIn(0, textBuffer.length)
        return true
    }

    override fun deletePreviousWord(): Boolean {
        callLog.add("deletePreviousWord")
        if (cursorPosition == 0) return true
        var pos = cursorPosition
        while (pos > 0 && textBuffer[pos - 1].isWhitespace()) pos--
        while (pos > 0 && !textBuffer[pos - 1].isWhitespace()) pos--
        textBuffer.delete(pos, cursorPosition)
        cursorPosition = pos
        return true
    }
}

/** What the shared engine's edits leave on screen, without a [KeyboardSessionController]. */
class VirtualScreen(var text: String = "") {
    init {
        VietnameseEngine.resetSession()
    }

    fun typeASCII(s: String): List<HookSnapshot> {
        val snapshots = mutableListOf<HookSnapshot>()
        for (ch in s) {
            snapshots.add(typeChar(ch))
        }
        return snapshots
    }

    fun typeKey(keyCode: Int, caps: Int = 0, isOtherControl: Boolean = false): HookSnapshot {
        val snap = VietnameseEngine.handleKeyEvent(keyCode, caps, isOtherControl)
        applySnapshot(snap, keyCode, caps)
        return snap
    }

    fun typeChar(ch: Char): HookSnapshot {
        val mapping = VietnameseData.charToKeyCode(ch)
        val keyCode = mapping.first
        val caps = mapping.second
        val snap = VietnameseEngine.handleKeyEvent(keyCode, caps, false)
        applySnapshot(snap, keyCode, caps, ch)
        return snap
    }

    private fun applySnapshot(snap: HookSnapshot, keyCode: Int, caps: Int, fallbackChar: Char? = null) {
        if (snap.code == HookCodeState.WILL_PROCESS ||
            snap.code == HookCodeState.RESTORE ||
            snap.code == HookCodeState.RESTORE_AND_START_NEW_SESSION
        ) {
            val bs = snap.backspaceCount
            if (bs > 0) {
                val toRemove = bs.coerceAtMost(text.length)
                text = text.dropLast(toRemove)
            }
            text += snap.decodedString
        } else {
            if (keyCode == VietnameseData.KEY_DELETE.toInt()) {
                if (text.isNotEmpty()) {
                    text = text.dropLast(1)
                }
            } else if (fallbackChar != null) {
                text += fallbackChar
            } else {
                val c = VietnameseData.keyCodeToCharacter(
                    keyCode.toUInt() or (if (caps != 0) VietnameseData.CAPS_MASK else 0u)
                )
                if (c != 0.toUShort()) {
                    text += c.toInt().toChar()
                }
            }
        }
    }
}

/** `<` is backspace. */
internal fun VietnameseEngineState.press(ch: Char): HookSnapshot {
    val (code, caps) = when (ch) {
        '<' -> KEY_DELETE to 0
        ' ' -> KEY_SPACE to 0
        else -> VietnameseData.charToKeyCode(ch).let { it.first.toUShort() to it.second }
    }
    return handleKeyEvent(code, caps)
}
