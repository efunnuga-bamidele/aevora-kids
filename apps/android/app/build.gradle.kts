plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "org.novrin.kids"
    // Compose 1.13 needs the 37.1+ platform; 37.2 is the current stable minor release.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "org.novrin.kids"
        minSdk = 29
        targetSdk = 37
        // The release workflow passes both from the tag (scripts/android-version.sh): every release is an upgrade.
        versionCode = providers.gradleProperty("novrin.versionCode").getOrElse("2").toInt()
        versionName = providers.gradleProperty("novrin.versionName").getOrElse("0.1.1")

        // Public values (DEVICE_SYNC.md): override with -Pnovrin.supabaseUrl / -Pnovrin.supabaseKey.
        val supabaseUrl = providers.gradleProperty("novrin.supabaseUrl").getOrElse("https://thvgyskqesvrnzcjzviw.supabase.co")
        val supabaseKey = providers.gradleProperty("novrin.supabaseKey").getOrElse("")
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_KEY", "\"$supabaseKey\"")
    }

    // Release signing reads only environment variables (docs/ANDROID_PROVISIONING.md, "Release signing").
    // CI decodes the ANDROID_KEYSTORE_BASE64 secret to a file and points ANDROID_KEYSTORE_PATH at it.
    // Without ANDROID_KEYSTORE_PATH, assembleRelease yields app-release-unsigned.apk, which release CI rejects.
    val releaseKeystore = providers.environmentVariable("ANDROID_KEYSTORE_PATH").orNull
    signingConfigs {
        create("release") {
            if (releaseKeystore != null) {
                storeFile = file(releaseKeystore)
                storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").orNull
                keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orNull
                keyPassword = providers.environmentVariable("ANDROID_KEY_PASSWORD").orNull
            }
        }
    }

    buildTypes {
        release {
            if (releaseKeystore != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.all { test ->
            test.useJUnitPlatform()
            // The shared vectors at the repo root (shared/test-vectors), as in rules/build.gradle.kts.
            val testVectorsDir = rootProject.layout.projectDirectory.dir("../../shared/test-vectors")
            test.systemProperty("novrin.testVectorsDir", testVectorsDir.asFile.absolutePath)
            test.inputs.dir(testVectorsDir).withPropertyName("testVectors").withPathSensitivity(PathSensitivity.RELATIVE)
            test.testLogging {
                events("passed", "skipped", "failed")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
            test.afterSuite(KotlinClosure2<TestDescriptor, TestResult, Unit>({ desc, result ->
                if (desc.parent == null) {
                    println("APP TESTS: ${result.testCount} run, ${result.successfulTestCount} passed, ${result.failedTestCount} failed, ${result.skippedTestCount} skipped")
                }
            }))
        }
    }
}

dependencies {
    implementation(project(":rules"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.spake2.android)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
