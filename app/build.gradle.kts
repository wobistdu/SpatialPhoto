import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

val generatedAssets = layout.buildDirectory.dir("generated/w8Assets")
fun registerWeights(taskName:String,partsPattern:String,graph:String,weights:String,graphHash:String,weightsHash:String) = tasks.register(taskName) {
    val parts=rootProject.fileTree("model-weights") { include(partsPattern) }
    val mergedWeights=generatedAssets.map { it.file("models/$weights") }
    inputs.files(parts)
    inputs.file("src/main/assets/models/$graph")
    outputs.file(mergedWeights)
    doLast {
        fun hash(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                DigestInputStream(input, digest).use { it.copyTo(OutputStream.nullOutputStream()) }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        check(hash(file("src/main/assets/models/$graph")) == graphHash)
        val target = mergedWeights.get().asFile
        target.parentFile.mkdirs()
        val temp = File.createTempFile("w8-", ".partial", target.parentFile)
        try {
            temp.outputStream().buffered().use { output ->
                for (part in parts.files.sortedBy { it.name }) {
                    part.inputStream().use { it.copyTo(output, 1024 * 1024) }
                }
            }
            check(hash(temp) == weightsHash) { "Model weights do not match the selected model" }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }
}

val prepareW8Weights=registerWeights("prepareW8Weights","w8-*.bin","sharp-w8.onnx","sharp-w8.onnx.data",
    "11b0a7e6332e6a736c2e717d173ff6ef42d4724425ab272f50065bd696f53489","39a785d63590114d99bc06a12d97ce141092887d752244ab1838e4e2c076b0cd")
val prepareHdWeights=registerWeights("prepareHdWeights","hd-*.bin","sharp-1024.onnx","sharp-fp16.onnx.data",
    "b32837eff3107b7c679546217784de223ba15d0579301d67b55495b92c04b36a","3bf4dc9f4a52ebd7eee9349f65f435cefb6d7e7a62dd88f560250437cbed2285")

android {
    namespace = "com.example.spatialphoto"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }

    defaultConfig {
        applicationId = if (providers.gradleProperty("localW8").orNull == "true") "com.example.spatialphoto.w8" else "com.example.spatialphoto"
        manifestPlaceholders["migrationBridgeEnabled"] = "false"
        manifestPlaceholders["applicationLabel"] = "@string/app_name"
        minSdk = 35
        targetSdk = 35
        versionCode = 54
        versionName = "0.54"
        buildConfigField("boolean", "DEPTH_SMALL_MODEL", "false")
        buildConfigField("boolean", "WEIGHT_ONLY_MODEL", "true")
        buildConfigField("long", "WEIGHT_ONLY_GRAPH_BYTES", "6742651L")
        buildConfigField("long", "WEIGHT_ONLY_DATA_BYTES", "740485504L")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters.add("arm64-v8a") }
    }
    sourceSets.getByName("main").assets.srcDir(generatedAssets)
    tasks.named("preBuild") { dependsOn(prepareW8Weights,prepareHdWeights) }

    androidResources { noCompress += listOf("onnx","data") }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlinOptions {
        jvmTarget = "11"
    }
    // Models are read as streams then copied to private storage, never mmap'ed
    // from APK assets. ZIP compression preserves the validated weights exactly.
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(platform(libs.spatial.bom))
    implementation(libs.spatial.core)
    implementation(libs.spatial.ui.platform)
    implementation(libs.spatial.ui.foundation)
    implementation(libs.spatial.ui.design)
    implementation(libs.spatial.ui.sense)
    implementation(libs.spatial.ui.tracking)
    debugImplementation(libs.androidx.ui.tooling)
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    implementation("com.pico.spatial.ml:securemr")
    implementation("com.pico.spatial.ml:readback")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.1")
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    debugImplementation(libs.androidx.ui.tooling.preview)
}

configurations.all {
    resolutionStrategy {
        exclude("androidx.compose.ui", "ui")
        exclude("androidx.compose.ui", "ui-graphics")
        exclude("androidx.compose.ui", "ui-text")
        exclude("androidx.compose.foundation", "foundation")
    }
}
