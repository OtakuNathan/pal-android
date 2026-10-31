plugins { id("com.android.application") }
android {
 namespace = "dev.pal.android"
 compileSdk = 36
 ndkVersion = "28.2.13676358"
 defaultConfig { applicationId = "dev.pal.android"; minSdk = 30; targetSdk = 36; versionCode = 1; versionName = "0.1.0"; ndk { abiFilters += "arm64-v8a" }; externalNativeBuild { cmake { cppFlags += "-std=c++17" } } }
 externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }
 buildFeatures { aidl = true }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
 implementation(files("libs/sherpa-onnx-2.0.1.aar"))
 implementation(project(":control-sdk"))
 implementation("androidx.core:core-ktx:1.17.0")
 implementation("androidx.webkit:webkit:1.12.1")
 implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
 implementation("com.squareup.okhttp3:okhttp:4.12.0")
 implementation("org.conscrypt:conscrypt-android:2.7.0")
 implementation("org.nanohttpd:nanohttpd:2.3.1")
}
