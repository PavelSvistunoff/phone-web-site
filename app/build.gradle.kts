import java.security.MessageDigest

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
        versionCode = 2
        versionName = "0.0.2"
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
// Temporary compatibility fix for the pinned ARM64 SDK. Its JNI_OnLoad only
// installs the panic hook and reports JNI 1.8, which Android ART rejects.
extractNgrok.configure {
    doLast {
        val library = nativeOutput.get().file("arm64-v8a/libngrok_java.so").asFile
        val binary = library.readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(binary)
            .joinToString("") { "%02x".format(it) }
        check(digest == "fe2fdaf8b5e6b87aeea72435c7445f6b046e865aecd69ababa51ca8cbda84f39") {
            "Unexpected ngrok binary. Recheck Android JNI compatibility before updating the SDK."
        }
        // JNI_OnLoad: mov w0, #8 becomes mov w0, #6, preserving the high word 0x0001.
        byteArrayOf(0xc0.toByte(), 0x00, 0x80.toByte(), 0x52).copyInto(binary, 0x2ed51c)
        library.writeBytes(binary)
    }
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
