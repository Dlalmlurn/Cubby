plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "cn.cubby.core.ui"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    buildFeatures { compose = true }
    defaultConfig { minSdk = 26 }
}

dependencies {
    api(platform("androidx.compose:compose-bom:2026.12.00"))
    api("androidx.compose.material3:material3")
    implementation("androidx.navigation:navigation-compose:2.10.2")
}
