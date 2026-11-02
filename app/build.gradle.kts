plugins { id("com.android.application") }
android {
 namespace = "dev.pal.android"
 compileSdk = 36
 ndkVersion = "28.2.13676358"
 defaultConfig { applicationId = "dev.pal.android"; testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"; minSdk = 30; targetSdk = 36; versionCode = 6; versionName = "0.4.2"; ndk { abiFilters += listOf("arm64-v8a", "x86_64") }; externalNativeBuild { cmake { cppFlags += "-std=c++17" } } }
 externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
 signingConfigs {
  getByName("debug") {
   System.getenv("PAL_ANDROID_SIGNING_FILE")?.let { path ->
    storeFile = file(path);storePassword = "android";keyAlias = "androiddebugkey";keyPassword = "android"
   }
  }
 }
 testOptions { unitTests.isReturnDefaultValues = true }
 buildFeatures { aidl = true }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
 implementation("com.google.android.filament:filament-android:1.66.0")
 implementation("com.google.android.filament:gltfio-android:1.66.0")
 implementation("com.google.android.filament:filament-utils-android:1.66.0")
 testImplementation("junit:junit:4.13.2")
 testImplementation("org.json:json:20250517")
 implementation(files("libs/sherpa-onnx-2.0.1.aar"))
 androidTestImplementation("androidx.test:runner:1.6.2")
 androidTestImplementation("androidx.test.ext:junit:1.2.1")
 implementation(project(":control-sdk"))
 implementation("androidx.core:core-ktx:1.17.0")
 implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
 implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
 implementation("com.squareup.okhttp3:okhttp:4.12.0")
 implementation("org.conscrypt:conscrypt-android:2.7.0")
 implementation("org.nanohttpd:nanohttpd:2.3.1")
}
