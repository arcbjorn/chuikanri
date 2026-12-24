// Posts invented Slack-like notifications for testing. It is a separate app and never ships with the main one.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.arcbjorn.chuikanri.publisher"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "io.github.arcbjorn.chuikanri.publisher"
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        warningsAsErrors = true
        disable += setOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion")
    }
}

// A release build of a test tool would only invite mistakes.
androidComponents { beforeVariants(selector().withBuildType("release")) { it.enable = false } }

kotlin {
    compilerOptions { allWarningsAsErrors = true }
}

dependencies {
    implementation(project(":core"))
}
