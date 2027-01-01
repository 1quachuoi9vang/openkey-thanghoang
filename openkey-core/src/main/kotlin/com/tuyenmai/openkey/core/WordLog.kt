package com.tuyenmai.openkey.core

/** Where a word's log begins: empty for a typed word, or the buffers of an earlier word the cursor moved back into. */
internal class WordSeed(
    val glyphs: List<UInt>,
    val keys: List<UInt>,
    val rawKeys: List<UInt>,
    val hasDigitPrefix: Boolean
)

/**
 * Every in-word key since [seed], backspaces included as `KEY_DELETE`, because removing keys from a log cannot
 * reproduce a deletion. Valid only while no space or punctuation follows the word.
 */
internal class WordLog {
    var seed = WordSeed(emptyList(), emptyList(), emptyList(), hasDigitPrefix = false)
        private set
    private val recorded = mutableListOf<UInt>()
    val events: List<UInt> get() = recorded

    fun restart(from: WordSeed) {
        seed = from
        recorded.clear()
    }

    fun append(keyCode: UShort, caps: Boolean) {
        recorded.add(keyCode.toUInt() or (if (caps) CAPS_MASK else 0u))
    }
}
