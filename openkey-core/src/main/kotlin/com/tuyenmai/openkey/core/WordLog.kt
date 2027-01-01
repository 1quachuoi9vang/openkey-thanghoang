package com.tuyenmai.openkey.core

/** Which state an in-word key starts from: the buffers the last key left, or a rebuild of the word from its [WordLog]. */
enum class WordStateMode {
    LEGACY, REPLAY;

    companion object {
        @Volatile internal var default = LEGACY
    }
}

/** Every setting the in-word rules read. */
internal data class WordRules(
    val inputType: Int,
    val checkSpelling: Int,
    val modernOrthography: Int,
    val bilingualAutoRestore: Int,
    val standaloneW: Int,
    val quickTelex: Int,
    val quickConsonant: Int,
    val grammarRepair: Boolean
)

/** The word a log begins from. Empty for a typed word. */
internal class WordSeed(
    val glyphs: List<UInt> = emptyList(),
    val overflow: List<UInt> = emptyList(),
    val keys: List<UInt> = emptyList(),
    val rawKeys: List<UInt> = emptyList(),
    val droppedKeys: List<Pair<UInt, Int>> = emptyList(),
    val postToneEscapedWord: List<UInt>? = null,
    val hasDigitPrefix: Boolean = false,
    val tempDisableKey: Boolean = false
)

/**
 * Every in-word key since [seed], backspaces included as `KEY_DELETE`, because removing keys from a log cannot
 * reproduce a deletion. Valid only while no space or punctuation follows the word.
 */
internal class WordLog {
    var seed = WordSeed()
        private set
    var rules: WordRules? = null
        private set
    private val recorded = mutableListOf<UInt>()
    val events: List<UInt> get() = recorded

    fun restart(from: WordSeed, under: WordRules) {
        seed = from
        rules = under
        recorded.clear()
    }

    fun resume(saved: WordLog) {
        seed = saved.seed
        rules = saved.rules
        recorded.clear()
        recorded.addAll(saved.recorded)
    }

    /** A copy without the last [dropLast] events. Null unless the log covers the word from its first character. */
    fun save(dropLast: Int): WordLog? {
        if (seed.glyphs.isNotEmpty()) return null
        return WordLog().also {
            it.resume(this)
            repeat(dropLast) { _ -> it.recorded.removeLast() }
        }
    }

    /** False once the log is full or [current] differs from the rules its events were typed under. */
    fun accepts(current: WordRules): Boolean = recorded.size < MAX_EVENTS && rules == current

    fun append(keyCode: UShort, caps: Boolean) {
        recorded.add(keyCode.toUInt() or (if (caps) CAPS_MASK else 0u))
    }

    companion object {
        const val MAX_EVENTS = 64
    }
}

/** A finished word in the typing history. [log] is null when the engine rewrote the word or did not see all of its keys. */
internal class SavedWord(private val glyphs: List<UInt>, val log: WordLog?, val wordStartOk: Boolean) : AbstractList<UInt>() {
    override val size get() = glyphs.size
    override fun get(index: Int) = glyphs[index]
}
