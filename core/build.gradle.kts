import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
}

tasks.test {
    // Необязательная проверка на настоящей выписке: BUDGET_CSV=/путь/umsatz.csv ./gradlew :core:test
    environment("BUDGET_CSV", System.getenv("BUDGET_CSV") ?: "")
    testLogging { showStandardStreams = true }
}
