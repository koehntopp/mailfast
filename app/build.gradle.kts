plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.mailfast"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.mailfast"
        minSdk = 29
        targetSdk = 37
        versionCode = 15
        versionName = "1.14"
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // The key of the published app. Only the release build on GitHub has it; see .github/workflows/release.yml.
    val keyFile = providers.environmentVariable("MAILFAST_KEYSTORE").orNull
    val keyPassword = providers.environmentVariable("MAILFAST_KEYSTORE_PASSWORD").orNull
    if (keyFile != null) signingConfigs.create("published") {
        storeFile = file(keyFile)
        storePassword = keyPassword
        keyAlias = "mailfast"
        this.keyPassword = keyPassword
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // Without that key, the debug key of this computer signs, so that the app can be installed.
            signingConfig = signingConfigs.getByName(if (keyFile != null) "published" else "debug")
        }
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.browser:browser:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")
    implementation("androidx.pdf:pdf-compose:1.0.0-beta01")
    implementation("androidx.pdf:pdf-document-service:1.0.0-beta01")
    implementation("androidx.work:work-runtime:2.12.0")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
}
