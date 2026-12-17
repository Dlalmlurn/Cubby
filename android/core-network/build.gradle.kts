plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val generateClient by tasks.registering(Exec::class) {
    workingDir(rootProject.file("../server"))
    commandLine(if (System.getProperty("os.name").startsWith("Windows")) "mvn.cmd" else "mvn",
        "-q", "openapi-generator:generate@android")
    inputs.files(rootProject.file("../api/openapi.yaml"), rootProject.file("../server/pom.xml"))
    outputs.dir(layout.buildDirectory.dir("generated/openapi"))
}

android {
    sourceSets["main"].kotlin.srcDir("build/generated/openapi/src/main/kotlin")
    namespace = "cn.cubby.core.network"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    defaultConfig { minSdk = 26 }
}

dependencies {
    api("com.squareup.retrofit2:retrofit:3.0.0")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:3.0.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
}

tasks.named("preBuild") { dependsOn(generateClient) }
