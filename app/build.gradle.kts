plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.fgm.downloaderng"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.fgm.downloaderng"
        manifestPlaceholders["fgmAppLabel"] = "FGMDownloader NG"
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        targetSdk = 35
        versionCode = if (providers.gradleProperty("recLab").orNull == "true") 2 else 1
        versionName = "1.0.0"
        ndk { abiFilters += listOf(providers.gradleProperty("fgmAbi").orElse("arm64-v8a").get()) }
    }
    buildTypes {
        debug {
            if (providers.gradleProperty("recLab").orNull == "true") {
                applicationIdSuffix = ".reclab"
                versionNameSuffix = "-rec-lab-v2"
                manifestPlaceholders["fgmAppLabel"] = "FGMDownloader NG · REC Lab"
            } else if (providers.gradleProperty("sessionsLab").orNull == "true") {
                applicationIdSuffix = ".sessionslab"
                versionNameSuffix = "-sessions-lab"
                manifestPlaceholders["fgmAppLabel"] = "FGMDownloader NG · Sessioni Lab"
            } else if (providers.gradleProperty("modulesLab").orNull == "true") {
                applicationIdSuffix = ".moduleslab"
                versionNameSuffix = "-modules-lab"
                manifestPlaceholders["fgmAppLabel"] = "FGMDownloader NG · Motori Lab"
            } else if (providers.gradleProperty("xStreamRecovery").orNull == "true") {
                applicationIdSuffix = ".xstreamlab.recovery"
                versionNameSuffix = "-recovery"
                manifestPlaceholders["fgmAppLabel"] = "FGMDownloader NG · Ripristino"
            } else if (providers.gradleProperty("dotDevBuild").orNull == "true") {
                applicationIdSuffix = ".dotdev"
                versionNameSuffix = "-dot-dev"
                manifestPlaceholders["fgmAppLabel"] = "FGMDownloader NG · Dev"
            }
        }
        release { isMinifyEnabled = false }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    if (providers.gradleProperty("fgmRecFixture").orNull == "true" &&
        providers.gradleProperty("recLab").orNull == "true" &&
        providers.gradleProperty("fgmAbi").orNull == "x86_64") {
        sourceSets.named("debug") {
            manifest.srcFile("src/recFixture/AndroidManifest.xml")
            java.srcDir("src/recFixture/java")
        }
        sourceSets.named("androidTest") { java.srcDir("src/recFixtureTest/java") }
    }
    buildFeatures { compose = true }
    packaging {
        jniLibs {
            useLegacyPackaging = true
            pickFirsts += listOf("lib/**/libc++_shared.so")
        }
    }
}
dependencies {
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    implementation("org.mozilla.geckoview:geckoview:140.0.20250707120347")
    val bom = platform("androidx.compose:compose-bom:2024.12.01")
    androidTestImplementation(bom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    implementation(bom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.github.junkfood02.youtubedl-android:library:0.18.1")
    implementation("io.github.junkfood02.youtubedl-android:ffmpeg:0.18.1")
}
