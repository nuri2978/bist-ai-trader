// The Android Gradle Plugin is put on the classpath only where an Android SDK exists
// (see settings.gradle.kts); a JVM-only machine can still build and test :core.

buildscript {
    repositories {
        google()
        mavenCentral()
    }
    dependencies {
        val sdk = System.getenv("ANDROID_HOME") != null || System.getenv("ANDROID_SDK_ROOT") != null ||
            rootProject.file("local.properties").let { it.exists() && it.readText().contains("sdk.dir") }
        if (sdk) classpath("com.android.tools.build:gradle:8.7.3")
    }
}

plugins {
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}
