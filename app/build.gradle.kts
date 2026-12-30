plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.droidcore.messagecore"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.droidcore.messagecore"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        // A local test server can be used in debug builds: -PstagingApi=http://10.0.2.2:PORT/droidcore-account
        buildConfigField("String", "API", "\"https://bindb.online/droidcore-account\"")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    // The encryption library is about 7 MB per processor type, so each phone gets its own file.
    splits { abi { isEnable = true; reset(); include("arm64-v8a", "armeabi-v7a", "x86_64"); isUniversalApk = false } }
    packaging { jniLibs.useLegacyPackaging = true }
    buildTypes { debug {
            // -PminifyDebug checks the shrunk code against a local server.
            if (project.hasProperty("minifyDebug")) { isDebuggable = false; isMinifyEnabled = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") }
            (findProperty("stagingApi") as String?)?.let { buildConfigField("String", "API", "\"$it\"") } }
        release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro") } }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}
kotlin { compilerOptions { optIn.addAll("androidx.compose.material3.ExperimentalMaterial3Api", "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi", "androidx.compose.foundation.ExperimentalFoundationApi") } }
dependencies {
    implementation("org.matrix.rustcomponents:crypto-android:26.12.17")
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    // Only the AOSP MMS message format classes are used. R8 removes the rest.
    implementation("com.klinkerapps:android-smsmms:5.2.6") { exclude(group = "com.squareup.okhttp"); exclude(group = "com.squareup.okhttp3") }
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
