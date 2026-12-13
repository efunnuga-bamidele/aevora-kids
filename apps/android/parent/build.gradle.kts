// Aevora Parent for Android: a Trusted Web Activity that opens https://aevora-parent.vercel.app full screen.
// No app code: androidbrowserhelper's LauncherActivity is configured entirely in AndroidManifest.xml.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "org.aevora.parent"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "org.aevora.parent"
        minSdk = 29
        targetSdk = 37
        // The release workflow passes both from the tag (scripts/android-version.sh): every release is an upgrade.
        versionCode = providers.gradleProperty("aevora.versionCode").getOrElse("2").toInt()
        versionName = providers.gradleProperty("aevora.versionName").getOrElse("0.1.1")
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

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.androidbrowserhelper)
    implementation(libs.androidx.browser)
}
