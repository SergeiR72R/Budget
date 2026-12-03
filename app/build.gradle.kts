import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "family.budget.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "family.budget.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 17
        versionName = "0.16"
    }

    // Постоянный ключ подписи лежит вне репозитория (свойство budgetKeystore в ~/.gradle/gradle.properties):
    // обновление ставится поверх старой версии, только если подпись та же.
    val keystore = providers.gradleProperty("budgetKeystore").orNull?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (keystore != null) create("family") {
            storeFile = keystore
            storePassword = providers.gradleProperty("budgetKeystorePassword").orNull ?: "android"
            keyAlias = providers.gradleProperty("budgetKeyAlias").orNull ?: "androiddebugkey"
            keyPassword = providers.gradleProperty("budgetKeyPassword").orNull ?: "android"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    // sms — основной вариант; nosms — для второго телефона семьи: без разрешений на SMS
    // (Play Защита блокирует установку из файла приложений, которые читают SMS).
    flavorDimensions += "edition"
    productFlavors {
        create("sms") { dimension = "edition" }
        create("nosms") { dimension = "edition" }
    }

    buildTypes {
        debug {
            signingConfigs.findByName("family")?.let { signingConfig = it }
        }
        release {
            isMinifyEnabled = false
            // Без своего ключа сборка подписывается отладочным, чтобы её всё равно можно было установить.
            signingConfig = signingConfigs.findByName("family") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { test ->
                // Снимки экранов пишутся в app/build/outputs/roborazzi — так интерфейс проверяется без телефона.
                test.systemProperty("roborazzi.test.record", "true")
                test.environment("BUDGET_CSV", System.getenv("BUDGET_CSV") ?: "")
                // Необязательное зеркало Maven для Robolectric (свойство robolectricRepo в ~/.gradle/gradle.properties).
                providers.gradleProperty("robolectricRepo").orNull?.let { test.systemProperty("robolectric.dependency.repo.url", it) }
            }
        }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.androidx.lifecycle.compose)
    implementation(libs.androidx.work)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)

    debugImplementation(libs.compose.ui.test.manifest)
    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.compose.ui.test.junit4)
}
