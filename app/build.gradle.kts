plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.protobuf")
}

val envFile = rootProject.file(".env")
val envProps = java.util.Properties().apply {
    if (envFile.exists()) envFile.inputStream().use { load(it) }
}
val updateHost: String = envProps.getProperty("UPDATE_HOST", "localhost")

android {
    namespace = "com.aria.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.aria.app"
        minSdk = 28
        targetSdk = 34
        versionCode = 87
        versionName = "1.37.0"

        buildConfigField("String", "DEFAULT_UPDATE_URL", "\"http://$updateHost/manifest.json\"")
    }

    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "AndroidDebugKey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

val generateNetworkSecurityConfig by tasks.registering {
    val outputFile = file("src/main/res/xml/network_security_config.xml")
    outputs.file(outputFile)
    doLast {
        outputFile.parentFile.mkdirs()
        outputFile.writeText("""<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <domain-config cleartextTrafficPermitted="true">
        <domain includeSubdomains="true">$updateHost</domain>
    </domain-config>
</network-security-config>
""")
    }
}
tasks.named("preBuild") { dependsOn(generateNetworkSecurityConfig) }

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:3.25.1"
    }
    generateProtoTasks {
        all().forEach { task ->
            task.builtins {
                create("java") {
                    option("lite")
                }
                create("kotlin") {
                    option("lite")
                }
            }
        }
    }
}

dependencies {
    // Core Android
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    // Compose BOM
    implementation(platform("androidx.compose:compose-bom:2024.11.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // SAF helper
    implementation("androidx.documentfile:documentfile:1.0.1")

    // OkHttp for HTTP requests
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // MediaPipe LLM Inference
    implementation("com.google.mediapipe:tasks-genai:0.10.27")

    // Google Sign-In for Tasks API
    implementation("com.google.android.gms:play-services-auth:21.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.7.3")

    // Debug tooling
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // BLE - Kable (Kotlin-first BLE library with coroutines)
    implementation("com.juul.kable:core:0.31.0")

    // Protobuf runtime (lite version for Android)
    implementation("com.google.protobuf:protobuf-kotlin-lite:3.25.1")

    // Opus decoding - Concentus (pure Java implementation)
    implementation("org.gagravarr:vorbis-java-core:0.8")

    // Lazysodium for X25519 + ChaCha20-Poly1305 decryption (pendant audio)
    implementation("com.goterl:lazysodium-android:5.1.0@aar")
    implementation("net.java.dev.jna:jna:5.14.0@aar")

    // Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.7.3")
    testImplementation("io.mockk:mockk:1.13.8")
}
