package org.audoiboo.tracker

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class ProguardRulesContractTest {
    @Test fun keepsSherpaOnnxJniClassesAndTtsReceiver() {
        val rulesFile = listOf(File("proguard-rules.pro"), File("app/proguard-rules.pro")).first(File::isFile)
        val rules = rulesFile.readText()
        assertTrue(rules.contains("-keep class com.k2fsa.sherpa.onnx.** { *; }"))
        assertTrue(rules.contains("-keep public class org.audoiboo.tracker.tts.TtsPauseReceiver"))
    }
}
