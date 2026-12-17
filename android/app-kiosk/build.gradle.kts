plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

android {
    namespace = "cn.cubby.kiosk"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "cn.cubby.kiosk"
        minSdk = 26
        targetSdk = 35 // 固定横屏的专用平板终端。
        versionCode = 1
        versionName = "0.1.0"
    }
    buildFeatures { compose = true }
}

dependencies {
    implementation(project(":core-network"))
    implementation(project(":core-ui"))
    implementation(project(":core-scan"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("com.google.dagger:hilt-android:2.61")
    ksp("com.google.dagger:hilt-compiler:2.61")
    testImplementation("junit:junit:4.13.2")
}
