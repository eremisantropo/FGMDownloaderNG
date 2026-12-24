plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
// A separately installed, non-debuggable package for repeat updates signed with
// the owner's persistent key. Never sign this package with a CI debug key.
val persistentLocalAuth = providers.gradleProperty("localAuthStable").orNull == "true"
if (persistentLocalAuth) {
    require(providers.gradleProperty("localAuthLab").orNull == "true" &&
        providers.gradleProperty("localAuthCombined").orNull == "true")
}
android {
    namespace = "com.fgm.downloaderng"
    compileSdk = 35
    defaultConfig {
        applicationId = if (persistentLocalAuth) "com.fgm.downloaderng.localauthlabxstable" else "com.fgm.downloaderng"
        manifestPlaceholders["fgmAppLabel"] = if (persistentLocalAuth) "FGMDownloader NG · IG+X" else "FGMDownloader NG"
        minSdk = 29
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        targetSdk = 35
        versionCode = if (persistentLocalAuth) {
            requireNotNull(providers.gradleProperty("fgmStableVersionCode").orNull?.toIntOrNull())
                .also { require(it in 3..2100000000) }
        } else if (providers.gradleProperty("localAuthLab").orNull == "true") 2 else 1
        versionName = "1.0.0"
        ndk { abiFilters += listOf(providers.gradleProperty("fgmAbi").orElse("arm64-v8a").get()) }
    }
    buildTypes {
        debug {
            if (persistentLocalAuth) {
                // Do not publish this debug variant; release alone is the signed target.
                applicationIdSuffix = ".debug"
            } else if (providers.gradleProperty("localAuthLab").orNull == "true") {
                val combined = providers.gradleProperty("localAuthCombined").orNull == "true"
                applicationIdSuffix = if (combined) ".localauthlabx" else ".localauthlab"
                versionNameSuffix = if (combined) "-local-auth-ig-x" else "-local-auth-lab"
                manifestPlaceholders["fgmAppLabel"] =
                    if (combined) "FGMDownloader NG · IG+X Lab" else "FGMDownloader NG · Local Auth Lab"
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
    // AGP 8.7.3's release lint crashes against the androidx lifecycle detector's
    // Kotlin analysis API (IncompatibleClassChangeError in AccountAccess.kt).
    // Only quarantine that detector for the experimental release; all other
    // release lint gates and existing debug/ordinary configurations stay enabled.
    if (persistentLocalAuth) {
        lint { disable += "NullSafeMutableLiveData" }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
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
    implementation("androidx.webkit:webkit:1.12.1")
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
