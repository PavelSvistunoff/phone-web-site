plugins {
    id("com.android.application") version "8.9.2"
    id("org.jetbrains.kotlin.android") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.serialization") version "2.1.20"
    id("com.google.devtools.ksp") version "2.1.20-1.0.32"
}

android {
    namespace = "ua.phonewebsite"
    compileSdk = 35
    defaultConfig {
        applicationId = "ua.phonewebsite"
        minSdk = 33
        targetSdk = 35
        versionCode = 1
        versionName = "0.0.1"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2025.04.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.room:room-runtime:2.7.1")
    implementation("androidx.room:room-ktx:2.7.1")
    ksp("androidx.room:room-compiler:2.7.1")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("com.ngrok:ngrok-java:1.1.1")
    implementation("com.google.zxing:core:3.5.3")
    testImplementation("junit:junit:4.13.2")
}

// The SDK ships ELF at the JAR root. Android expects the library under lib/<abi>.
val ngrokNative by configurations.creating {
    isTransitive = false
}
dependencies {
    ngrokNative("com.ngrok:ngrok-java-native:1.1.1:linux-android-aarch_64")
}
val nativeOutput = layout.buildDirectory.dir("generated/ngrok/jniLibs")
val extractNgrok by tasks.registering(Sync::class) {
    from(ngrokNative.elements.map { files -> files.map { zipTree(it.asFile) } }) {
        include("libngrok_java.so")
        into("arm64-v8a")
    }
    into(nativeOutput)
}
val androidNgrokJar by tasks.registering(Jar::class) {
    archiveFileName.set("ngrok-native-android.jar")
    destinationDirectory.set(layout.buildDirectory.dir("generated/ngrok"))
    from(ngrokNative.elements.map { files -> files.map { zipTree(it.asFile) } }) {
        include("com/ngrok/**", "native.properties")
        exclude("com/ngrok/Runtime.class", "com/ngrok/Runtime\$*.class")
    }
}
android.sourceSets.getByName("main").jniLibs.srcDir(nativeOutput)
tasks.named("preBuild") { dependsOn(extractNgrok) }
dependencies {
    implementation(files(androidNgrokJar.flatMap { it.archiveFile }).builtBy(androidNgrokJar))
}
