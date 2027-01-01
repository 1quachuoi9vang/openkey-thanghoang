package com.tuyenmai.openkey.core

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.random.Random

/**
 * Gates for the word-end scores. Typos are random single edits with fixed seeds, so the rates compare versions of the
 * policy; they do not predict real typing. Scores may be tuned on [Half.TUNING] only.
 */
class WordEndCorpusTest {
    private enum class Half { TUNING, HELD_OUT }

    private class Case(val typed: String, val target: String)

    private class Outcome(val total: Int, val right: Int, val wrong: Int) {
        val rightRate get() = 100.0 * right / total
        val wrongRate get() = 100.0 * wrong / total
        override fun toString() = "%d/%d right (%.1f%%), %d wrong (%.1f%%)".format(right, total, rightRate, wrong, wrongRate)
    }

    private val dict = VietnameseDictionary.shared
    private val priorities = VietnameseDictionaryCorpus.priorityMap

    private fun type(word: String, after: String): Pair<String, String> {
        val screen = SmoothArchitectureTest.MockTextCommitterTarget()
        val store = OpenKeySettingsStore(InMemoryKeyValueStorage()).apply { language = 1 }
        val controller = KeyboardSessionController(settingsStore = store, committer = screen)
        controller.onStartInput(EditorContext(InputContextEvaluator.TYPE_CLASS_TEXT, InputContextEvaluator.IME_ACTION_DONE, "corpus"))
        fun send(text: String) = text.forEach { controller.onKeyAction(if (it == ' ') KeyAction.Space else KeyAction.CommitChar(it.toString())) }
        send("$after ")
        val start = screen.textBuffer.length
        send(word)
        val composed = screen.textBuffer.substring(start)
        send(" ")
        controller.dispose()
        return composed to screen.textBuffer.substring(start).trim()
    }

    /** Wrong means replaced with something that is neither the target nor what was on screen or typed. */
    private fun measure(cases: List<Case>, after: List<String>): Map<Half, Outcome> =
        cases.groupBy { if (it.target.hashCode() and 1 == 0) Half.TUNING else Half.HELD_OUT }.toSortedMap().mapValues { (half, items) ->
            var right = 0
            var wrong = 0
            items.forEachIndexed { i, case ->
                val (composed, result) = type(case.typed, after[i % after.size])
                if (result == case.target) right++ else if (result != case.typed && result != composed) wrong++
            }
            Outcome(items.size, right, wrong)
        }

    private fun Map<Half, Outcome>.gate(name: String, minRight: Double, maxWrong: Double) = forEach { (half, outcome) ->
        assertTrue(outcome.rightRate >= minRight, "$name, $half: $outcome, needs at least $minRight% right")
        assertTrue(outcome.wrongRate <= maxWrong, "$name, $half: $outcome, allows at most $maxWrong% wrong")
    }

    private fun telex(word: String) = VietnameseDictionary.canonicalTelexKey(word)

    private fun isRealWord(keys: String) = dict.isEnglishWord(keys) || keys in dict.validTelexKeys || dict.telexKeyToSyllable[keys] != null

    private fun mutate(keys: String, random: Random): String? {
        val i = random.nextInt(keys.length)
        return when (random.nextInt(4)) {
            0 -> if (i + 1 < keys.length && keys[i] != keys[i + 1]) keys.substring(0, i) + keys[i + 1] + keys[i] + keys.substring(i + 2) else null
            1 -> VietnameseDictionary.QWERTY_NEIGHBORS[keys[i]]?.let { keys.replaceRange(i, i + 1, it[random.nextInt(it.length)].toString()) }
            2 -> keys.substring(0, i) + keys[i] + keys.substring(i)
            else -> if (i > 0) keys.removeRange(i, i + 1) else null
        }
    }

    private fun typos(words: List<String>, keys: (String) -> String, perWord: Int) = words.flatMap { word ->
        val random = Random(word.hashCode())
        List(perWord) { mutate(keys(word), random) }.filterNotNull().distinct().filterNot(::isRealWord).map { Case(it, word) }
    }

    private val unknownEnglish by lazy {
        File("src/test/resources/word-end/scowl-20.txt").readLines()
            .filter { !it.startsWith("#") && !dict.isEnglishWord(it) }.map { Case(it, it) }
    }

    private val commonVietnamese by lazy {
        priorities.filter { it.value > 50 }.keys
            .filter { word -> dict.isValidVietnameseSyllable(word) && word.any { it.code > 127 } && !dict.isEnglishWord(telex(word)) }.sorted()
    }

    private val rankedEnglish = (dict.englishFrequencyRanked + dict.englishPriorityWords).toSet()

    private fun englishTypos(words: Collection<String>) = typos(words.filter { it.length >= 4 && it.all { ch -> ch in 'a'..'z' } }.sorted(), { it }, perWord = 2)

    @Test
    fun `English words outside the lexicon survive`() {
        measure(unknownEnglish, ENGLISH).gate("unknown English after English", minRight = 97.3, maxWrong = 0.5)
        measure(unknownEnglish, VIETNAMESE).gate("unknown English after Vietnamese", minRight = 97.3, maxWrong = 0.5)
    }

    @Test
    fun `common Vietnamese words come out as typed`() {
        val cases = commonVietnamese.map { Case(telex(it), it) }
        measure(cases, VIETNAMESE).gate("Vietnamese after Vietnamese", minRight = 98.5, maxWrong = 0.0)
        measure(cases, ENGLISH).gate("Vietnamese after English", minRight = 98.5, maxWrong = 0.0)
    }

    @Test
    fun `typos are fixed without inventing other words`() {
        val vietnameseTypos = typos(commonVietnamese, ::telex, perWord = 6)
        measure(vietnameseTypos, VIETNAMESE).gate("Vietnamese typos after Vietnamese", minRight = 49.5, maxWrong = 7.5)
        measure(vietnameseTypos, ENGLISH).gate("Vietnamese typos after English", minRight = 46.0, maxWrong = 6.8)
        measure(englishTypos(rankedEnglish), ENGLISH).gate("English typos after English", minRight = 46.0, maxWrong = 2.5)
        val otherTypos = englishTypos(dict.englishWords - rankedEnglish)
        measure(otherTypos, ENGLISH).gate("other English typos after English", minRight = 36.3, maxWrong = 1.5)
        measure(otherTypos, VIETNAMESE).gate("other English typos after Vietnamese", minRight = 36.3, maxWrong = 1.6)
    }

    private companion object {
        val ENGLISH = listOf("the", "with", "good", "please")
        val VIETNAMESE = listOf("tooi", "khoong", "vaf", "cos")
    }
}
