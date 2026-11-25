plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// The music the app shows until the real sources are in: the drawn sample set in git, or your own set in the
// git-ignored app/src/personal (see docs/PERSONAL.md). Build with -Psample to force the sample set.
val dataSet = if (file("src/personal").isDirectory && !providers.gradleProperty("sample").isPresent) "personal" else "sample"

android {
    namespace = "nl.markmaaktmedia.spotcopy"
    compileSdk = 37
    defaultConfig {
        applicationId = "nl.markmaaktmedia.spotcopy"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }
    buildFeatures { compose = true }
    sourceSets {
        getByName("main") {
            kotlin.srcDir("src/$dataSet/java")
            res.srcDir("src/$dataSet/res")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3:1.5.0-beta02")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.0")
}
