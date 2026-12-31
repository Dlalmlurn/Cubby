plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("com.google.dagger.hilt.android")
}

android {
    namespace = "cn.cubby.student"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig {
        applicationId = "cn.cubby.student"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        val baseUrl = providers.gradleProperty("cubbyApiUrl").orElse("http://10.0.2.2:8081/api/").get()
        buildConfigField("String", "API_URL", "\"" + baseUrl + "\"")
    }
    buildFeatures { compose = true; buildConfig = true }
}

dependencies {
    implementation(project(":core-network"))
    implementation(project(":core-ui"))
    implementation("androidx.navigation:navigation-compose:2.10.2")
    implementation(project(":core-scan"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("com.google.dagger:hilt-android:2.61")
    ksp("com.google.dagger:hilt-compiler:2.61")
    testImplementation("junit:junit:4.13.2")
}
