// Novrin Parent for Android: the native parent app (docs/specs/PARENT_NATIVE.md), talking to the same Supabase project
// as the website, with an in-app update from this repository's GitHub releases.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "org.novrin.parent"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "org.novrin.parent"
        minSdk = 29
        targetSdk = 37
        // The release workflow passes both from the tag (scripts/android-version.sh): every release is an upgrade.
        versionCode = providers.gradleProperty("novrin.versionCode").getOrElse("2").toInt()
        versionName = providers.gradleProperty("novrin.versionName").getOrElse("0.1.1")
        // The same public values as Novrin Kids (gradle.properties, DEVICE_SYNC.md): the project URL and its
        // publishable key. Row-level security is what protects the data; never put a service key here.
        val supabaseUrl = providers.gradleProperty("novrin.supabaseUrl").getOrElse("https://thvgyskqesvrnzcjzviw.supabase.co")
        val supabaseKey = providers.gradleProperty("novrin.supabaseKey").getOrElse("")
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_KEY", "\"$supabaseKey\"")
    }

    // Release signing reads only environment variables (docs/ANDROID_PROVISIONING.md, "Release signing").
    // CI decodes the ANDROID_KEYSTORE_BASE64 secret to a file and points ANDROID_KEYSTORE_PATH at it.
    // Without ANDROID_KEYSTORE_PATH, assembleRelease yields parent-release-unsigned.apk, which release CI rejects.
    // The key must be the one whose SHA-256 is in apps/parent/public/.well-known/assetlinks.json.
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
            buildConfigField("boolean", "SELF_UPDATE", "true")
        }
        // The test copy: its own package and name ("Novrin Parent (test)", src/debug/res), so it installs next to
        // the released app instead of over it, and no self-update, so it never offers the release APK.
        debug {
            applicationIdSuffix = ".test"
            versionNameSuffix = "-test"
            buildConfigField("boolean", "SELF_UPDATE", "false")
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.all { test ->
            test.useJUnitPlatform()
            // The shared vectors at the repo root, so signing and codes are checked against what the phones verify.
            test.systemProperty("novrin.testVectorsDir", rootProject.layout.projectDirectory.dir("../../shared/test-vectors").asFile.absolutePath)
            test.testLogging {
                events("passed", "skipped", "failed")
                exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
            }
            test.afterSuite(KotlinClosure2<TestDescriptor, TestResult, Unit>({ desc, result ->
                if (desc.parent == null) {
                    println("PARENT TESTS: ${result.testCount} run, ${result.successfulTestCount} passed, ${result.failedTestCount} failed, ${result.skippedTestCount} skipped")
                }
            }))
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    // The background check for new requests (notify/RequestsWorker.kt).
    implementation(libs.androidx.work.runtime.ktx)
    // The shared rules (docs/specs/SHARED_RULES.md): command signing and HOTP/TOTP, the same code the phones verify with.
    implementation(project(":rules"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.okhttp.mockwebserver)
    testRuntimeOnly(libs.junit.platform.launcher)
}
