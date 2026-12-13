// Novrin Parent for Android: https://novrin-parent.vercel.app full screen in the app's own WebView, with an in-app
// update from this repository's GitHub releases.
plugins {
    alias(libs.plugins.android.application)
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
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.all { test ->
            test.useJUnitPlatform()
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
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.androidx.swiperefreshlayout)

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}
