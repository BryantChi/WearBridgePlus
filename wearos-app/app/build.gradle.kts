plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.gitlab.arturbosch.detekt")
    id("org.cyclonedx.bom")
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom("$rootDir/detekt.yml")
    // 上游既有的寫法先記在 baseline，不為了格式大改原始碼；新寫的程式碼要通過檢查
    baseline = file("$rootDir/detekt-baseline.xml")
}

// SBOM 只列出真正會打包進 APK 的套件
tasks.cyclonedxDirectBom {
    includeConfigs = listOf("releaseRuntimeClasspath")
}

android {
    namespace = "com.wearos.ancsbridge"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.wearos.ancsbridge"
        minSdk = 33 // Wear OS 4
        targetSdk = 35
        // 每次交付安裝檔都要遞增 versionCode，否則從手錶上分不出是哪一版
        versionCode = 15
        versionName = "1.0.14"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        // JVM unit tests have no android.util.Log; without this every parser test throws.
        unitTests.isReturnDefaultValues = true
        // 畫面測試（Robolectric）要讀取字串與版面資源
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    // Wear OS
    // Ongoing activity chip on the watch face for a call in progress
    implementation("androidx.wear:wear-ongoing:1.0.0")

    // Compose for Wear OS
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.wear.compose:compose-material3:1.5.6")
    implementation("androidx.wear.compose:compose-foundation:1.5.6")
    implementation("androidx.wear.compose:compose-navigation:1.5.6")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Activity + Lifecycle
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    // Media3 session — exposes the iPhone's playback (AMS) to the watch's media controls
    implementation("androidx.media3:media3-session:1.5.1")
    constraints {
        implementation("com.google.guava:guava:33.7.2-android") {
            because("media3 帶入的 33.3.1 有 CVE-2026-102554")
        }
    }

    // 步數、心率與運動紀錄。只在手錶內部與系統的 Health Services 溝通，不連網
    implementation("androidx.health:health-services-client:1.1.0")

    // Core
    implementation("androidx.core:core-ktx:1.15.0")

    detektPlugins("io.gitlab.arturbosch.detekt:detekt-formatting:1.23.8") // ktlint 規則

    // Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    // 在電腦上模擬圓形手錶執行畫面測試，CI 不需要模擬器
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
