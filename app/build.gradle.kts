plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "nl.markmaaktmedia.spotcopy"
    compileSdk = 37
    defaultConfig {
        applicationId = "nl.markmaaktmedia.spotcopy"
        minSdk = 29
        targetSdk = 36
        versionCode = 28
        versionName = "0.7.8"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        // Releases are signed with the key every build on Mark's phone had so far (this Mac's debug key, also v0.3.0 and
        // v0.4.0), so an update goes over the installed app without removing it and its data.
        release { signingConfig = signingConfigs.getByName("debug") }
    }
    buildFeatures { compose = true }
    // What's new reads the changelog in the repo root (the update sheet reads it there on the release's tag), one copy to write.
    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/changelog").get().asFile)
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
    // Media3 stays on 1.10.1: 1.11.1 drops next and previous from the media session (PixelPlayer found this).
    val media3 = "1.10.1"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-common:$media3")
    implementation("io.coil-kt:coil-compose:2.7.0")
    // Newer versions of two of Coil's helpers, the ones the rest of the project already uses.
    implementation("com.google.accompanist:accompanist-drawablepainter:0.37.3")
    implementation("androidx.appcompat:appcompat-resources:1.7.1")
    implementation("androidx.lifecycle:lifecycle-service:2.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.0")
    implementation(project(":markupdate:core"))
    // Unit tests of the plain Kotlin parts (chord sheets), run on the computer with ./gradlew testDebugUnitTest.
    testImplementation("junit:junit:4.13.2")
    // Android's own org.json is only a stub in unit tests; this is the real one, for reading JSON exports there.
    testImplementation("org.json:json:20250517")
    // Frame-by-frame checks of animations on an emulator, on the test's own clock (./gradlew connectedDebugAndroidTest).
    androidTestImplementation(bom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}

// Copies the changelog next to the other assets before anything is packaged.
val syncChangelog by tasks.registering(Copy::class) {
    from(rootProject.file("changelog.json"))
    into(layout.buildDirectory.dir("generated/changelog"))
}
tasks.named("preBuild") { dependsOn(syncChangelog) }
