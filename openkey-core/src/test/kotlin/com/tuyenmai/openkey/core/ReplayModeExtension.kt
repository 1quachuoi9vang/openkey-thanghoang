package com.tuyenmai.openkey.core

import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.ExtensionContext

/** Loaded only by the `replayTest` Gradle task, which reruns the whole suite in [WordStateMode.REPLAY]. */
class ReplayModeExtension : BeforeAllCallback {
    override fun beforeAll(context: ExtensionContext) {
        WordStateMode.default = WordStateMode.REPLAY
        VietnameseEngineState.shared.wordStateMode = WordStateMode.REPLAY
    }
}
