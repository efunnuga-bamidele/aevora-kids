// Plugins are declared once here so every module shares one classloader.
// Declaring kotlin-jvm also pins the Kotlin Gradle plugin that AGP's built-in Kotlin uses.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
