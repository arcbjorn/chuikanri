import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget = JvmTarget.JVM_17 }
    // The same engine source that ships in the app.
    sourceSets.main { kotlin.srcDirs(rootDir.resolve("app/src/litert/kotlin"), rootDir.resolve("core/src/measure/kotlin")) }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.litertlm.jvm)
}

application {
    mainClass = "io.github.arcbjorn.chuikanri.eval.MainKt"
    applicationDefaultJvmArgs = listOf("--enable-native-access=ALL-UNNAMED")
}
