// Pure Kotlin/JVM: the shared rules (docs/specs/SHARED_RULES.md). No Android dependencies.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    // Schedules.parse reads the rule_set row (the app already ships this library).
    implementation(libs.kotlinx.serialization.json)
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.kotlinx.serialization.json)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// The vectors live at the repo root, shared with the Windows and web apps.
val testVectorsDir = rootProject.layout.projectDirectory.dir("../../shared/test-vectors")

tasks.test {
    useJUnitPlatform()
    systemProperty("novrin.testVectorsDir", testVectorsDir.asFile.absolutePath)
    inputs.dir(testVectorsDir).withPropertyName("testVectors").withPathSensitivity(PathSensitivity.RELATIVE)
    // The vectors are the contract: run them on every build, never restore a cached result.
    outputs.cacheIf { false }
    outputs.upToDateWhen { false }
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    afterSuite(KotlinClosure2<TestDescriptor, TestResult, Unit>({ desc, result ->
        if (desc.parent == null) {
            println("RULES TESTS: ${result.testCount} run, ${result.successfulTestCount} passed, ${result.failedTestCount} failed, ${result.skippedTestCount} skipped")
        }
    }))
}
