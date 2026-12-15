import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.noema.room"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.noema.room"
        minSdk = 26 // Android 8: old spare phones
        targetSdk = 36
        versionCode = 1
        versionName = "0.2.0"
        // Real phones only (64- and 32-bit ARM). Keeps the APK small for old phones.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug") // hackathon builds
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        noCompress += listOf("tflite", "task")
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

kotlin {
    compilerOptions {
        jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-service:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.1")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.05.00"))
    implementation("androidx.compose.ui:ui")
    // Material 3 Expressive (ButtonGroup, SplitButton, wavy progress, MaterialShapes, LoadingIndicator...)
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.camera:camera-core:1.4.2")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")

    // On-device AI: YAMNet (sounds) and EfficientDet-Lite0 (people/objects) via MediaPipe Tasks
    // Sound classes (YAMNet) run on the TensorFlow Lite runtime: MediaPipe's audio and vision
    // libraries can't be used together (each ships its own MediaPipe core and the vision tasks crash).
    implementation("com.google.ai.edge.litert:litert:1.4.0")
    implementation("com.google.mediapipe:tasks-vision:0.10.20")
    // QR pairing (bundled on-device model)
    implementation("com.google.mlkit:barcode-scanning:17.3.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.getstream:stream-webrtc-android:1.3.8")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
}

// The two MediaPipe model files are fetched once from Google's public model storage into
// src/main/assets (git-ignored). Run explicitly: gradlew :app:downloadModels
val models = mapOf(
    "yamnet.tflite" to
        "https://storage.googleapis.com/mediapipe-models/audio_classifier/yamnet/float32/1/yamnet.tflite",
    "efficientdet_lite0.tflite" to
        "https://storage.googleapis.com/mediapipe-models/object_detector/efficientdet_lite0/int8/1/efficientdet_lite0.tflite",
    "face_landmarker.task" to
        "https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task",
    "mobilenet_v3_small.tflite" to
        "https://storage.googleapis.com/mediapipe-models/image_embedder/mobilenet_v3_small/float32/1/mobilenet_v3_small.tflite",
)

tasks.register("downloadModels") {
    val assets = layout.projectDirectory.dir("src/main/assets")
    doLast {
        models.forEach { (name, url) ->
            val out = assets.file(name).asFile
            if (!out.exists()) {
                out.parentFile.mkdirs()
                URI(url).toURL().openStream().use { input -> out.outputStream().use { input.copyTo(it) } }
                println("Downloaded $name (${out.length() / 1024} KB)")
            }
        }
    }
}

tasks.named("preBuild") {
    doFirst {
        val missing = models.keys.filterNot { file("src/main/assets/$it").exists() }
        check(missing.isEmpty()) { "Missing models $missing. Run: gradlew :app:downloadModels" }
    }
}
