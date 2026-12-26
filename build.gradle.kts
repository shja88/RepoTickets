// Top-level build file where you can add configuration options common to all sub-projects/modules.
buildscript {
    dependencies {
        // replaces the older Kotlin version bundled with the Android plugin, must match the Compose plugin below
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.3.21")
    }
}

plugins {
    // also compiles Kotlin, no separate Kotlin plugin is needed
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
}
