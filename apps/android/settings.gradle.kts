pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // SPAKE2 for Wireless debugging pairing (THIRD_PARTY_NOTICES.md) is published only on JitPack.
        // Only that one group may come from there.
        exclusiveContent {
            forRepository { maven("https://jitpack.io") }
            filter { includeGroup("com.github.MuntashirAkon.spake2-java") }
        }
    }
}

rootProject.name = "novrin-kids-android"
include(":rules", ":app", ":parent")
