import java.io.OutputStream
import java.security.DigestInputStream
import java.util.zip.ZipFile
import java.security.MessageDigest
import groovy.json.JsonSlurper

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.compose.compiler)
}

val vendorRuntime by configurations.creating { isTransitive = false }
dependencies {
    add(vendorRuntime.name, "com.qualcomm.qti:qnn-runtime:2.51.0@aar")
    add(vendorRuntime.name, "com.qualcomm.qti:onnxruntime-android-qnn:2.7.0@aar")
}

val runtimeAssets = layout.buildDirectory.dir("generated/spatialRuntimeAssets")
val weights = rootProject.file("model-weights")
val inventory = file("src/main/assets/hd-index.json")
val ndkPath = androidComponents.sdkComponents.ndkDirectory
val prepareRuntime by tasks.registering {
    inputs.dir(weights)
    inputs.file(inventory)
    inputs.files(vendorRuntime)
    outputs.dir(runtimeAssets)
    doLast {
        val root = runtimeAssets.get().asFile
        root.deleteRecursively()
        val runtime = root.resolve("hd-runtime").apply { mkdirs() }
        val notices = root.resolve("vendor-notices").apply { mkdirs() }
        val entries = JsonSlurper().parse(inventory) as Map<*, *>
        for ((key, _) in entries) {
            val name = key as String
            if (name.endsWith(".so")) continue
            val parts = weights.listFiles { f -> f.name.startsWith("$name.part-") }!!.sortedBy { it.name }
            require(parts.isNotEmpty()) { "Missing model parts for $name" }
            runtime.resolve(name).outputStream().buffered().use { output ->
                for (part in parts) part.inputStream().use { it.copyTo(output, 1024 * 1024) }
            }
        }
        for (aar in vendorRuntime.files) {
            ZipFile(aar).use { zip ->
                for (entry in zip.entries()) {
                    val name = entry.name.substringAfterLast('/')
                    val dest = when {
                        entry.name == "jni/arm64-v8a/$name" && name in entries -> runtime.resolve(name)
                        entry.name in listOf("LICENSE.pdf", "NOTICE.txt") -> notices.resolve("${aar.nameWithoutExtension}-$name")
                        else -> continue
                    }
                    zip.getInputStream(entry).use { input -> dest.outputStream().use { input.copyTo(it) } }
                }
            }
        }
        val provider = runtime.resolve("libonnxruntime_providers_qnn.so")
        val prebuilt = ndkPath.get().asFile.resolve("toolchains/llvm/prebuilt")
        val strip = prebuilt.listFiles().orEmpty().map { it.resolve("bin/llvm-strip") }
            .firstNotNullOfOrNull { listOf(it, File("${it.path}.exe")).firstOrNull(File::isFile) }
            ?: error("NDK llvm-strip missing")
        check(ProcessBuilder(strip.path, "--strip-unneeded", provider.path).inheritIO().start().waitFor() == 0)
        for ((key, value) in entries) {
            val file = runtime.resolve(key as String)
            val expected = value as Map<*, *>
            val hash = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                DigestInputStream(input, hash).use { it.copyTo(OutputStream.nullOutputStream()) }
            }
            check(file.length() == (expected["size"] as Number).toLong() &&
                hash.digest().joinToString("") { "%02x".format(it) } == expected["sha256"]) { "Invalid runtime file: $key" }
        }
    }
}

val previewInstall = providers.gradleProperty("spatialPhotoPreview").orNull == "true"

android {
    namespace = "com.example.spatialphoto"
    compileSdk = 35
    ndkVersion = "27.2.12479018"
    externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt"); version = "3.22.1" } }

    defaultConfig {
        applicationId = if (previewInstall) "com.example.spatialphoto.preview07" else "com.example.spatialphoto"
        manifestPlaceholders["migrationBridgeEnabled"] = "false"
        manifestPlaceholders["applicationLabel"] = if (previewInstall) "空间拍照 0.8 体验版" else "@string/app_name"
        minSdk = 35
        targetSdk = 35
        versionCode = 80
        versionName = "V0.8.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters.add("arm64-v8a") }
    }

    sourceSets.getByName("main").assets.srcDir(runtimeAssets)
    tasks.named("preBuild") { dependsOn(prepareRuntime) }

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
