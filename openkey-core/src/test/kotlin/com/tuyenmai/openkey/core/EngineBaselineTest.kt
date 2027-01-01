package com.tuyenmai.openkey.core

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.text.Normalizer
import java.util.Random
import java.util.zip.CRC32

/**
 * Pins what every lexicon entry shows on screen. Baseline files list only entries that deviate from the ideal result
 * for a check, plus a checksum of every intermediate screen. `scripts/update_engine_baseline.sh` regenerates them.
 * A listed line is current behaviour, not approved behaviour: `retype-last-space` lines, for one, are a known fault
 * where backspace pops one raw key per deleted character. `replay/` holds the files that differ in [WordStateMode.REPLAY].
 */
class EngineBaselineTest {

    private data class Setup(val name: String, val inputType: Int = 0, val modern: Int = 1, val quick: Int = 0)

    private enum class KeyOrder(val label: String) { TONE_LAST("tone-last"), TONE_AFTER_VOWEL("tone-after-vowel"), MARKS_LAST("marks-last") }

    private class Entry(val target: String, val keys: String)

    /** `<` is backspace. */
    private class Typist(setup: Setup) {
        val text = StringBuilder()
        private val engine = VietnameseEngineState().apply {
            initEngine()
            syncConfig(
                language = 1, inputType = setup.inputType, checkSpelling = 1, useModernOrthography = setup.modern,
                restoreIfWrongSpelling = 1, bilingualAutoRestore = 1, standaloneW = 1, quickTelex = setup.quick, quickConsonant = setup.quick
            )
        }

        fun type(keys: String, onKey: (CharSequence) -> Unit = {}): Typist {
            for (ch in keys) {
                press(ch)
                onKey(text)
            }
            return this
        }

        private fun press(ch: Char) {
            val (code, caps) = when (ch) {
                '<' -> VietnameseData.KEY_DELETE to 0
                ' ' -> VietnameseData.KEY_SPACE to 0
                else -> VietnameseData.charToKeyCode(ch).let { it.first.toUShort() to it.second }
            }
            val snapshot = engine.handleKeyEvent(code, caps)
            when {
                snapshot.code != HookCodeState.DO_NOTHING -> {
                    text.setLength(maxOf(0, text.length - snapshot.backspaceCount))
                    text.append(snapshot.decodedString)
                }
                ch == '<' -> text.setLength(maxOf(0, text.length - 1))
                else -> text.append(ch)
            }
        }
    }

    private val telex = Setup("telex")
    private val vni = Setup("vni", inputType = 1)
    private val telexOld = Setup("telex-old-orthography", modern = 0)
    private val telexQuick = Setup("telex-quick", quick = 1)

    private val syllables = corpus("vietnamese_syllables.txt")
    private val englishWords = corpus("english_words.tsv").flatMap { it.split('\t') }.filter { it.matches(Regex("[a-z]{2,20}")) }.distinct()

    @BeforeEach
    fun setUp() = AutoWordingEngine.shared.syncConfig(
        isEnabled = true, grammarRepair = true, shorthandExpansion = false, candidateSuggestions = false, doubleSpacePeriod = false
    )

    @AfterEach
    fun tearDown() = AutoWordingEngine.shared.syncConfig(
        isEnabled = false, grammarRepair = false, shorthandExpansion = false, candidateSuggestions = false
    )

    @Test
    fun `composition and backspace inside a word`() = verify("in-word") {
        for (setup in listOf(telex, vni, telexOld, telexQuick)) {
            for (order in KeyOrder.entries) inWord("${setup.name}/${order.label}", setup, vietnamese(setup, order))
        }
        inWord("telex/english", telex, english())
    }

    @Test
    fun `word end and re-entry after Vietnamese syllables`() = verify("word-end-vietnamese") {
        for (setup in listOf(telex, vni)) wordEnd(setup.name, setup, vietnamese(setup, KeyOrder.TONE_LAST))
    }

    @Test
    fun `word end and re-entry after English words`() = verify("word-end-english") { wordEnd("telex", telex, english()) }

    /** Each word seeds its own sentence, so adding a lexicon entry changes one checksum rather than all of them. */
    @Test
    fun `noisy sentences with corrections, capitals and punctuation`() = verify("random") {
        for (setup in listOf(telex, vni, telexOld, telexQuick)) {
            val neighbours = listOf("tôi", "không", "được", "nước").map { keystrokes(it, setup.inputType == 1, KeyOrder.TONE_LAST) } +
                listOf("this", "is", "good", "test")
            val noise = if (setup.inputType == 1) "aeiouydnghtc12345678" else "aeiouydnghtcwsfrxj"
            val sampled = (vietnamese(setup, KeyOrder.TONE_LAST) + english()).filter { it.target.hashCode().mod(4) == 0 }
            for ((bucket, entries) in sampled.groupBy { it.target.hashCode().mod(80) / 4 }.toSortedMap()) {
                val trace = Trace()
                for (entry in entries) {
                    val random = Random(entry.target.hashCode().toLong())
                    val typist = Typist(setup)
                    for (word in listOf(neighbours[random.nextInt(8)], entry.keys, neighbours[random.nextInt(8)], entry.keys)) {
                        val keys = if (random.nextInt(8) == 0) word.replaceFirstChar(Char::uppercaseChar) else word
                        val end = if (random.nextInt(6) == 0) ",."[random.nextInt(2)] else ' '
                        for (key in keys + end) {
                            val burst = when (random.nextInt(25)) {
                                0 -> "$key${noise[random.nextInt(noise.length)]}<"
                                1 -> "$key<$key"
                                2 -> "$key<"
                                else -> key.toString()
                            }
                            typist.type(burst, trace::add)
                        }
                    }
                }
                checksum("${setup.name}/$bucket", trace)
            }
        }
    }

    private fun Baseline.inWord(scope: String, setup: Setup, entries: List<Entry>) {
        val trace = Trace()
        for (entry in entries) {
            val typist = Typist(setup)
            val word = typist.type(entry.keys, trace::add).text.toString()
            expect("$scope/typed", entry.keys, entry.target, word)
            for (count in 1..minOf(3, word.length - 1)) {
                expect("$scope/backspace-$count", entry.keys, word.dropLast(count), typist.type("<", trace::add).text.toString())
            }
        }
        checksum(scope, trace)
    }

    private fun Baseline.wordEnd(scope: String, setup: Setup, entries: List<Entry>) {
        fun screen(keys: String) = Typist(setup).type(keys).text.toString()
        val probes = if (setup.inputType == 1) "126n" else "sfwn"
        for (entry in entries) {
            val keys = entry.keys
            val word = screen(keys)
            for ((name, end) in listOf("space" to " ", "comma" to ",", "period" to ".")) expect("$scope/$name", keys, entry.target + end, screen(keys + end))
            expect("$scope/space-backspace", keys, word, screen("$keys <"))
            for (probe in probes) expect("$scope/space-backspace-$probe", keys, screen(keys + probe), screen("$keys <$probe"))
            if (word.length < 2) continue
            val shortened = screen("$keys<")
            expect("$scope/backspace-space", keys, "$shortened ", screen("$keys< "))
            val last = word.last()
            if (last in 'a'..'z' && screen("$keys<$last") == word) {
                expect("$scope/retype-last-space", keys, screen("$keys "), screen("$keys<$last "))
            }
        }
    }

    private class Trace {
        private val crc = CRC32()
        fun add(text: CharSequence) {
            for (ch in text) { crc.update(ch.code and 0xFF); crc.update(ch.code shr 8) }
            crc.update(0)
        }
        override fun toString() = "%08x".format(crc.value)
    }

    private class Baseline {
        val lines = ArrayList<String>()
        fun expect(check: String, keys: String, ideal: String, actual: String) {
            if (ideal != actual) lines.add("$check\t$keys\t$ideal\t$actual")
        }
        fun checksum(scope: String, trace: Trace) {
            lines.add("$scope/checksum\t$trace")
        }
    }

    private fun verify(name: String, record: Baseline.() -> Unit) {
        val actual = Baseline().apply(record).lines
        val shared = File("src/test/resources/engine-baseline/$name.tsv")
        val replay = File("src/test/resources/engine-baseline/replay/$name.tsv")
        val isReplay = WordStateMode.default == WordStateMode.REPLAY
        val file = if (isReplay && replay.exists()) replay else shared
        if (System.getenv("OPENKEY_UPDATE_BASELINE") == "1") {
            if (isReplay) {
                replay.delete()
                if (shared.readLines().drop(1) == actual) return
            }
            val file = if (isReplay) replay else shared
            file.parentFile.mkdirs()
            file.writeText("# check\tkeys\tideal\tactual\n" + actual.joinToString("\n", postfix = "\n"))
            return
        }
        val expected = file.readLines().drop(1)
        if (expected == actual) return
        val added = (actual - expected.toSet()).map { "+ $it" }
        val removed = (expected - actual.toSet()).map { "- $it" }
        fail<Unit>(
            "$name: ${removed.size} baseline lines gone, ${added.size} new. If intended, run scripts/update_engine_baseline.sh and review the diff.\n" +
                (removed.take(20) + added.take(20)).joinToString("\n")
        )
    }

    private fun english() = englishWords.map { Entry(it, it) }

    private fun vietnamese(setup: Setup, order: KeyOrder) = syllables.map { Entry(it, keystrokes(it, setup.inputType == 1, order)) }

    private fun keystrokes(syllable: String, isVni: Boolean, order: KeyOrder): String {
        val keys = StringBuilder()
        val lateMarks = LinkedHashSet<Char>()
        var lateTone = ""
        for (ch in syllable) {
            if (ch == 'đ') {
                keys.append('d')
                val stroke = if (isVni) '9' else 'd'
                if (order == KeyOrder.MARKS_LAST) lateMarks.add(stroke) else keys.append(stroke)
                continue
            }
            val parts = Normalizer.normalize(ch.toString(), Normalizer.Form.NFD)
            keys.append(parts[0])
            var tone = ""
            for (mark in parts.drop(1)) {
                val toneIndex = TONES.indexOf(mark)
                if (toneIndex >= 0) {
                    tone = (if (isVni) "12345" else "sfrxj")[toneIndex].toString()
                    continue
                }
                val key = when (mark) {
                    CIRCUMFLEX -> if (isVni) '6' else parts[0]
                    HORN -> if (isVni) '7' else 'w'
                    BREVE -> if (isVni) '8' else 'w'
                    else -> error("Unexpected mark in '$syllable'")
                }
                if (order == KeyOrder.MARKS_LAST) lateMarks.add(key) else keys.append(key)
            }
            if (order == KeyOrder.TONE_AFTER_VOWEL) keys.append(tone) else lateTone += tone
        }
        // One horn key marks both vowels of `ươ`.
        return (keys.toString() + lateMarks.joinToString("") + lateTone).replace("uwow", "uow").replace("u7o7", "uo7")
    }

    private fun corpus(name: String): List<String> {
        val lines = File("../shared-data/$name").readLines().map(String::trim).filter { it.isNotEmpty() && !it.startsWith("#") }
        assertTrue(lines.size > 1_000, "$name must hold the full corpus")
        return lines
    }

    private companion object {
        /** Sắc, huyền, hỏi, ngã, nặng. */
        const val TONES = "\u0301\u0300\u0309\u0303\u0323"
        const val CIRCUMFLEX = '\u0302'
        const val BREVE = '\u0306'
        const val HORN = '\u031B'
    }
}
