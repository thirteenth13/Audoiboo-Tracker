package org.audoiboo.tracker

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CiLintGateContractTest {
    @Test fun androidWorkflowRunsLintWithoutContinueOnError() {
        val workflow = listOf(File("../.github/workflows/android.yml"), File(".github/workflows/android.yml")).first(File::isFile).readText()
        val lintBlock = workflow.substringAfter("gradle :app:lintDebug", missingDelimiterValue = "")
        assertTrue("android.yml must run lintDebug", lintBlock.isNotEmpty())
        val stepSection = workflow.substringBefore("gradle :app:lintDebug").substringAfterLast("- name:")
        assertFalse("lintDebug step must not use continue-on-error: true", stepSection.contains("continue-on-error: true"))
    }

    @Test fun appBuildGradleUsesVersionCatalogAndLintBaseline() {
        val buildGradle = listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).first(File::isFile).readText()
        val depsBlock = buildGradle.substringAfter("dependencies {")
        assertFalse(
            "app/build.gradle.kts must not hardcode string dependency coordinates",
            Regex("""\b(?:implementation|testImplementation|debugImplementation|androidTestImplementation|api|compileOnly|runtimeOnly|ksp)\s*\(\s*"""").containsMatchIn(depsBlock)
        )
        assertTrue("app/build.gradle.kts must reference libs.sherpa.onnx", depsBlock.contains("libs.sherpa.onnx"))
        assertTrue("app/build.gradle.kts must reference libs.commons.compress", depsBlock.contains("libs.commons.compress"))
        assertTrue("app/build.gradle.kts must reference libs.org.json", depsBlock.contains("libs.org.json"))
        assertTrue("app/build.gradle.kts must configure lint-baseline.xml", buildGradle.contains("""baseline = file("lint-baseline.xml")"""))
        assertTrue("app/build.gradle.kts must set abortOnError = true", buildGradle.contains("abortOnError = true"))

        val baselineFile = listOf(File("lint-baseline.xml"), File("app/lint-baseline.xml")).firstOrNull(File::isFile)
        assertTrue("app/lint-baseline.xml must exist", baselineFile != null)

        val catalog = listOf(File("../gradle/libs.versions.toml"), File("gradle/libs.versions.toml")).first(File::isFile).readText()
        assertTrue("libs.versions.toml must pin sherpaOnnx", catalog.contains("""sherpaOnnx = "v1.13.8""""))
        assertTrue("libs.versions.toml must pin commonsCompress", catalog.contains("""commonsCompress = "1.28.0""""))
        assertTrue("libs.versions.toml must pin orgJson", catalog.contains("""orgJson = "20250517""""))
    }
}
