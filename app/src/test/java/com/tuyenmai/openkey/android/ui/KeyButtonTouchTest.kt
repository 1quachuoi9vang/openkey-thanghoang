package com.tuyenmai.openkey.android.ui

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.core.app.ApplicationProvider
import com.tuyenmai.openkey.core.ComputedKeyboardMetrics
import com.tuyenmai.openkey.core.KeyAction
import com.tuyenmai.openkey.core.KeyModel
import com.tuyenmai.openkey.core.KeyboardGestureController
import com.tuyenmai.openkey.core.KeyboardLayoutDefinition
import com.tuyenmai.openkey.core.PhoneLayoutConfig
import com.tuyenmai.openkey.core.PhoneLayoutMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowInputMethodManager

private var inputMethodPickerShownCount = 0

@Implements(InputMethodManager::class)
class PickerRecordingInputMethodManagerShadow : ShadowInputMethodManager() {
    @Implementation
    fun showInputMethodPicker() {
        inputMethodPickerShownCount++
    }
}

/**
 * Drives the production [KeyButton] with injected touches on a virtual clock (REQ-008, REQ-020, REQ-026).
 *
 * Cells are [CELL] px square at mdpi. They must stay above Compose's 48dp minimum touch target:
 * below that, near-miss hit testing would hide dead seams between keys.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-mdpi", shadows = [PickerRecordingInputMethodManagerShadow::class])
class KeyButtonTouchTest {

    private companion object {
        const val CELL = 64f
        const val MID = CELL / 2
        const val LONG_PRESS_MS = KeyboardGestureController.LONG_PRESS_TIMEOUT_MS
        const val SETTLE_MS = 32L
        const val ROW_TAG = "keys"

        val A = KeyModel("a")
        val S = KeyModel("s")
        val K = KeyModel("k")
        val SHIFT = KeyModel("⇧", isFunctional = true, action = KeyAction.Shift)
        val LAYER = KeyModel("!#1", isFunctional = true, action = KeyAction.SwitchLayer)
        val GLOBE = KeyModel("🌐", isFunctional = true, action = KeyAction.SwitchLanguage)
        val ENTER = KeyModel("↵", isFunctional = true, action = KeyAction.Enter)
        val SPACE = KeyModel("Tiếng Việt", action = KeyAction.Space)
        val BACKSPACE = KeyModel("⌫", isFunctional = true, action = KeyAction.Backspace)
    }

    private val composeRule = createComposeRule()

    // Registered here rather than through ui-test-manifest: CI ships the debug APK, and that
    // artifact would add an exported activity to it.
    private val registerHostActivity = object : ExternalResource() {
        override fun before() {
            val app = ApplicationProvider.getApplicationContext<android.app.Application>()
            shadowOf(app.packageManager)
                .addActivityIfNotPresent(ComponentName(app.packageName, ComponentActivity::class.java.name))
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(registerHostActivity).around(composeRule)

    private val palette = KeyboardLayoutDefinition.OneUiLightTheme
    private val metrics = PhoneLayoutMetrics.compute(
        PhoneLayoutConfig(
            screenWidthDp = 411,
            screenHeightDp = 891,
            isLandscape = false,
            showNumberRow = true,
            inputType = 0
        )
    )
    private val events = mutableListOf<String>()
    private lateinit var hostView: View

    @Before
    fun resetPickerCount() {
        inputMethodPickerShownCount = 0
    }

    private fun describe(action: KeyAction): String = when (action) {
        is KeyAction.CommitChar -> action.char
        is KeyAction.Backspace -> "backspace"
        is KeyAction.Space -> "space"
        is KeyAction.Shift -> "shift"
        is KeyAction.Enter -> "enter"
        is KeyAction.SwitchLayer -> "layer"
        is KeyAction.SwitchLanguage -> "language"
    }

    private fun showKeys(
        vararg keys: KeyModel,
        haptics: Boolean = false,
        preview: Boolean = false,
        keyMetrics: ComputedKeyboardMetrics = metrics
    ) {
        val controller = KeyboardGestureController()
        composeRule.setContent {
            hostView = LocalView.current
            Row(Modifier.testTag(ROW_TAG)) {
                keys.forEach { model ->
                    KeyButton(
                        keyItem = model,
                        metrics = keyMetrics,
                        palette = palette,
                        hapticFeedbackEnabled = haptics,
                        keyPopupPreviewEnabled = preview,
                        gestureController = controller,
                        onKeyPressed = { events += describe(it) },
                        onMoveCursor = { events += "cursor:$it" },
                        onDeleteWord = { events += "word" },
                        modifier = Modifier.size(CELL.dp)
                    )
                }
            }
        }
        freezeClock()
    }

    private fun freezeClock() {
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
    }

    private fun touch(block: TouchInjectionScope.() -> Unit) {
        composeRule.onNodeWithTag(ROW_TAG).performTouchInput(block)
    }

    private fun press(keyIndex: Int = 0, pointer: Int = 0) =
        touch { down(pointer, Offset(keyIndex * CELL + MID, MID)) }

    private fun release(pointer: Int = 0) = touch { up(pointer) }

    private fun dragTo(x: Float, y: Float = MID) = touch { moveTo(Offset(x, y)) }

    private fun advance(ms: Long) = composeRule.mainClock.advanceTimeBy(ms, ignoreFrameDuration = true)

    private fun tapAt(x: Float, y: Float) {
        touch { down(Offset(x, y)) }
        release()
    }

    private fun assertEvents(vararg expected: String) = assertEquals(expected.toList(), events)

    // --- Tap ---

    @Test
    fun `tap commits the key once, on release`() {
        showKeys(A)
        press()
        advance(50)
        assertEvents()
        release()
        advance(2_000)
        assertEvents("a")
    }

    @Test
    fun `tap on each functional key dispatches its own action`() {
        showKeys(SHIFT, LAYER, GLOBE, ENTER, SPACE, BACKSPACE)
        repeat(6) { index ->
            press(index)
            release()
        }
        assertEvents("shift", "layer", "language", "enter", "space", "backspace")
    }

    @Test
    fun `visual gap around a keycap still belongs to that key`() {
        showKeys(S, A, K)
        tapAt(CELL + 1f, MID)
        tapAt(2 * CELL - 1f, MID)
        tapAt(CELL + MID, 1f)
        tapAt(CELL + MID, CELL - 1f)
        assertEvents("a", "a", "a", "a")

        events.clear()
        tapAt(CELL - 1f, MID)
        tapAt(2 * CELL + 1f, MID)
        assertEvents("s", "k")
    }

    @Test
    fun `relabelling a held key keeps the gesture and uses the latest callback`() {
        var model by mutableStateOf(A)
        var sink by mutableStateOf("old")
        val controller = KeyboardGestureController()
        composeRule.setContent {
            val target = sink
            Row(Modifier.testTag(ROW_TAG)) {
                KeyButton(
                    keyItem = model,
                    metrics = metrics,
                    palette = palette,
                    hapticFeedbackEnabled = false,
                    keyPopupPreviewEnabled = false,
                    gestureController = controller,
                    onKeyPressed = { events += "$target:${describe(it)}" },
                    onMoveCursor = {},
                    onDeleteWord = {},
                    modifier = Modifier.size(CELL.dp)
                )
            }
        }
        freezeClock()

        press()
        composeRule.runOnUiThread {
            model = KeyModel("A")
            sink = "new"
        }
        advance(SETTLE_MS)
        composeRule.onNodeWithText("A", useUnmergedTree = true).assertExists()
        assertEvents()
        release()
        assertEvents("new:a")
    }

    // --- Two-thumb rollover ---

    @Test
    fun `overlapping letters commit in down order without duplicates`() {
        showKeys(A, S)
        press(0, pointer = 0)
        press(1, pointer = 1)
        assertEvents("a")
        release(pointer = 1)
        release(pointer = 0)
        assertEvents("a", "s")
    }

    @Test
    fun `space pressed while a letter is held commits the letter first`() {
        showKeys(A, SPACE)
        press(0, pointer = 0)
        press(1, pointer = 1)
        release(pointer = 1)
        release(pointer = 0)
        assertEvents("a", "space")
    }

    // --- Long press ---

    @Test
    fun `long press opens variants at the timeout and release commits the first`() {
        showKeys(A)
        press()
        advance(LONG_PRESS_MS - 20)
        composeRule.onAllNodesWithText("ă").assertCountEquals(0)
        advance(20 + SETTLE_MS)
        composeRule.onAllNodesWithText("ă").assertCountEquals(1)
        assertEvents()
        release()
        advance(SETTLE_MS)
        assertEvents("ă")
        composeRule.onAllNodesWithText("ă").assertCountEquals(0)
    }

    @Test
    fun `sliding during a long press picks another variant and clamps at the last`() {
        showKeys(A)
        press()
        advance(LONG_PRESS_MS + SETTLE_MS)
        dragTo(MID + 72f)
        release()
        assertEvents("á")

        events.clear()
        advance(SETTLE_MS)
        press()
        advance(LONG_PRESS_MS + SETTLE_MS)
        dragTo(MID + 350f)
        release()
        assertEvents("ạ")
    }

    @Test
    fun `holding a key without variants commits it once on release`() {
        showKeys(K, LAYER)
        press(0)
        advance(1_000)
        assertEvents()
        release()
        press(1)
        advance(1_000)
        release()
        assertEvents("k", "layer")
    }

    @Test
    fun `long press on the language key opens the picker instead of switching`() {
        showKeys(GLOBE)
        press()
        advance(LONG_PRESS_MS + SETTLE_MS)
        assertEquals(1, inputMethodPickerShownCount)
        release()
        assertEvents()
    }

    @Test
    fun `haptics fire on press and on long press only when enabled`() {
        showKeys(A, haptics = true)
        press()
        assertEquals(HapticFeedbackConstants.KEYBOARD_TAP, shadowOf(hostView).lastHapticFeedbackPerformed())
        advance(LONG_PRESS_MS + SETTLE_MS)
        assertEquals(HapticFeedbackConstants.LONG_PRESS, shadowOf(hostView).lastHapticFeedbackPerformed())
        release()
    }

    @Test
    fun `haptics stay silent when disabled`() {
        showKeys(A)
        val untouched = shadowOf(hostView).lastHapticFeedbackPerformed()
        press()
        advance(LONG_PRESS_MS + SETTLE_MS)
        release()
        assertEquals(untouched, shadowOf(hostView).lastHapticFeedbackPerformed())
        assertNotEquals(HapticFeedbackConstants.LONG_PRESS, untouched)
    }

    // --- Key repeat ---

    @Test
    fun `backspace repeats after 400ms, escalates to words, and stops on release`() {
        showKeys(BACKSPACE)
        press()
        advance(380)
        assertEvents()
        advance(40)
        assertEvents("backspace")
        advance(50)
        assertEvents("backspace", "backspace")

        // Ticks 1-15 delete characters every 50ms (400..1100ms); tick 16 onwards deletes words every 110ms.
        val characters = Array(15) { "backspace" }
        advance(655)
        assertEvents(*characters)
        advance(45)
        assertEvents(*characters, "word")
        advance(110)
        assertEvents(*characters, "word", "word")

        release()
        advance(2_000)
        assertEvents(*characters, "word", "word")
    }

    // --- Dragging ---

    @Test
    fun `drag past the cancel boundary drops the tap for every side`() {
        showKeys(A, S, K)
        val centre = CELL + MID
        // Cancel bounds are 0.75 key widths and 1.5 key heights beyond each edge.
        listOf(
            Offset(CELL - 0.80f * CELL, MID),
            Offset(2 * CELL + 0.80f * CELL, MID),
            Offset(centre, -1.55f * CELL),
            Offset(centre, CELL + 1.55f * CELL)
        ).forEach { outside ->
            press(1)
            dragTo(outside.x, outside.y)
            release()
            assertEvents()
        }
        press(1)
        release()
        assertEvents("s")
    }

    @Test
    fun `drag onto a neighbour inside the tolerance still commits the original key`() {
        showKeys(A, S)
        press(0)
        dragTo(CELL + 0.70f * CELL)
        release()
        assertEvents("a")
    }

    @Test
    fun `a cancelled drag stays cancelled after returning or when another key goes down`() {
        showKeys(A, S, K)
        press(0)
        dragTo(CELL + 0.80f * CELL)
        dragTo(MID)
        release()
        assertEvents()

        press(0, pointer = 0)
        dragTo(CELL + 0.80f * CELL)
        press(2, pointer = 1)
        release(pointer = 1)
        release(pointer = 0)
        assertEvents("k")
    }

    @Test
    fun `movement beyond the slop disarms the long press but not the tap`() {
        showKeys(A)
        press()
        dragTo(MID + 20f)
        advance(1_000)
        composeRule.onAllNodesWithText("ă").assertCountEquals(0)
        release()
        assertEvents("a")
    }

    @Test
    fun `dragging the spacebar scrubs the cursor both ways and commits no space`() {
        showKeys(SPACE)
        press()
        dragTo(MID + 30f)
        assertEvents("cursor:1", "cursor:1")
        dragTo(MID + 6f)
        assertEvents("cursor:1", "cursor:1", "cursor:-1", "cursor:-1")
        release()
        assertEvents("cursor:1", "cursor:1", "cursor:-1", "cursor:-1")

        events.clear()
        press()
        dragTo(MID + 5f)
        release()
        assertEvents("space")
    }

    @Test
    fun `swiping left on backspace deletes words and stops the repeat`() {
        showKeys(S, BACKSPACE)
        val start = CELL + MID
        press(1)
        dragTo(start - 30f)
        assertEvents("word")
        dragTo(start - 54f)
        assertEvents("word", "word")
        advance(2_000)
        release()
        assertEvents("word", "word")
    }

    // --- Cancelled touches ---

    @Test
    fun `system cancel commits nothing and leaves every key usable`() {
        val keys = arrayOf(A, BACKSPACE, SPACE, ENTER)
        showKeys(*keys)
        keys.indices.forEach { index ->
            press(index)
            touch { cancel() }
            advance(1_000)
            assertEvents()
        }
        keys.indices.forEach { index ->
            press(index)
            release()
        }
        assertEvents("a", "backspace", "space", "enter")
    }

    @Test
    fun `system cancel during a long press closes the variants without committing`() {
        showKeys(A)
        press()
        advance(LONG_PRESS_MS + SETTLE_MS)
        composeRule.onAllNodesWithText("ă").assertCountEquals(1)
        touch { cancel() }
        advance(SETTLE_MS)
        composeRule.onAllNodesWithText("ă").assertCountEquals(0)
        assertEvents()
    }

    @Test
    fun `a letter key removed while held is not committed by the next key`() {
        var model by mutableStateOf(A)
        val controller = KeyboardGestureController()
        composeRule.setContent {
            Row(Modifier.testTag(ROW_TAG).size(CELL.dp)) {
                key(model.stableTouchIdentity) {
                    KeyButton(
                        keyItem = model,
                        metrics = metrics,
                        palette = palette,
                        hapticFeedbackEnabled = false,
                        keyPopupPreviewEnabled = false,
                        gestureController = controller,
                        onKeyPressed = { events += describe(it) },
                        onMoveCursor = {},
                        onDeleteWord = {},
                        modifier = Modifier.size(CELL.dp)
                    )
                }
            }
        }
        freezeClock()

        press()
        composeRule.runOnUiThread { model = S }
        advance(SETTLE_MS)
        release()
        assertEvents()
        press()
        release()
        assertEvents("s")
    }

    // --- Rendering ---

    private fun keycapColor(keyIndex: Int): Int = composeRule.runOnUiThread {
        val bitmap = Bitmap.createBitmap(hostView.width, hostView.height, Bitmap.Config.ARGB_8888)
        hostView.draw(Canvas(bitmap))
        bitmap.getPixel((keyIndex * CELL).toInt() + 8, MID.toInt())
    }

    @Test
    fun `keycaps show the pressed colour only while held`() {
        showKeys(A, LAYER)
        listOf(
            Triple(0, palette.keycapColor, palette.pressedKeycapColor),
            Triple(1, palette.functionalKeycapColor, palette.pressedFunctionalKeycapColor)
        ).forEach { (index, idle, pressed) ->
            assertEquals(idle.toInt(), keycapColor(index))
            press(index)
            advance(SETTLE_MS)
            assertEquals(pressed.toInt(), keycapColor(index))
            release()
            advance(SETTLE_MS)
            assertEquals(idle.toInt(), keycapColor(index))
        }
    }

    @Test
    fun `preview bubble shows the letter only while held`() {
        showKeys(A, preview = true)
        composeRule.onAllNodesWithText("a", useUnmergedTree = true).assertCountEquals(1)
        press()
        advance(SETTLE_MS)
        composeRule.onAllNodesWithText("a", useUnmergedTree = true).assertCountEquals(2)
        release()
        advance(SETTLE_MS)
        composeRule.onAllNodesWithText("a", useUnmergedTree = true).assertCountEquals(1)
    }

    private fun renderedFontSize(label: String): TextUnit {
        val results = mutableListOf<TextLayoutResult>()
        composeRule.onNodeWithText(label, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single().layoutInput.style.fontSize
    }

    @Test
    fun `labels render at One UI sizes and action keys render icons instead of glyphs`() {
        showKeys(A, KeyModel("S"), KeyModel("1"), SHIFT, BACKSPACE, ENTER)
        assertEquals(23.sp, renderedFontSize("a"))
        assertEquals(21.sp, renderedFontSize("S"))
        assertEquals(20.sp, renderedFontSize("1"))
        listOf("⇧", "⌫", "↵").forEach {
            composeRule.onAllNodesWithText(it, useUnmergedTree = true).assertCountEquals(0)
        }
    }
}
