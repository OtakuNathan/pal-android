plugins { id("com.android.library") }
android {
 namespace = "dev.pal.android.control"
 compileSdk = 36
 testOptions { unitTests.isReturnDefaultValues = true }
 defaultConfig { minSdk = 30 }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
 implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
 testImplementation("junit:junit:4.13.2")
 testImplementation("org.json:json:20250517")
}
