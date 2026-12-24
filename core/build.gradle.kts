import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        allWarningsAsErrors = true
    }
}

// Also part of the app's device tests, because Android has a regular expression engine of its own.
sourceSets.test {
    kotlin.srcDir("src/testShared/kotlin")
    kotlin.srcDir("src/measure/kotlin")
    resources.srcDir("src/testShared/resources")
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    api(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

tasks.test {
    useJUnit()
    maxParallelForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
    // Java's regular expressions call themselves once per repeated group. A small stack finds patterns that go too deep.
    jvmArgs("-Xss320k")
}
