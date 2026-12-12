plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.hipotv.player"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.hipotv.player"
        minSdk = 23
        targetSdk = 35
        versionCode = 21
        versionName = "0.9.10"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    // A stable key from GitHub secrets lets a new build update the installed app.
    val keystore = System.getenv("HIPO_KEYSTORE")
    if (!keystore.isNullOrEmpty()) {
        signingConfigs {
            create("ci") {
                storeFile = file(keystore)
                storeType = "pkcs12"
                storePassword = System.getenv("HIPO_KEYSTORE_PASSWORD")
                keyAlias = "hipotv"
                keyPassword = System.getenv("HIPO_KEYSTORE_PASSWORD")
            }
        }
        buildTypes {
            getByName("debug") { signingConfig = signingConfigs.getByName("ci") }
            getByName("release") { signingConfig = signingConfigs.getByName("ci") }
        }
    }
    // The GitHub repository releases are read from. CI passes its own repository, so a fork updates from itself.
    val updateRepo = System.getenv("HIPO_UPDATE_REPO")?.takeIf { it.isNotBlank() } ?: "hipotech-dev/hipotv"
    defaultConfig { buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"") }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // Room's migration tests open the exported schema of every version as an asset.
    sourceSets.getByName("androidTest").assets.srcDir("$projectDir/schemas")
}

ksp {
    // Commit the generated files in app/schemas: they are the record of every released database version.
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("androidx.media3:media3-session:1.5.1")
    implementation("com.google.guava:guava:33.3.1-android")
    implementation("io.coil-kt:coil-compose:2.7.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.room:room-testing:2.6.1")
}
