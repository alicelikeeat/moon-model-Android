import java.net.URI
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val appVersion = providers.gradleProperty("moonstudio.versionName").get()
val runNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "com.moonmodel.studio"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.moonmodel.studio"
        minSdk = 26
        targetSdk = 37
        versionCode = runNumber
        versionName = appVersion
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_static") } }
    }

    externalNativeBuild {
        cmake {
            path = file("../native/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    // CI 用自签 keystore（RELEASE_KEYSTORE 等环境变量）签 release；本地没有时退回 debug 签名。
    signingConfigs {
        create("release") {
            val ks = System.getenv("RELEASE_KEYSTORE")
            if (ks != null && file(ks).exists()) {
                storeFile = file(ks)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
            } else {
                val debug = getByName("debug")
                storeFile = debug.storeFile
                storePassword = debug.storePassword
                keyAlias = debug.keyAlias
                keyPassword = debug.keyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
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

    packaging {
        resources {
            excludes += listOf(
                "/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST", "META-INF/LICENSE*",
                "META-INF/NOTICE*", "META-INF/*.version", "META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/FastDoubleParser-*",
            )
        }
        jniLibs { useLegacyPackaging = false }
    }

    // 仪器测试直接用 core 的测试 fixture（fox.glb、samba-fbx.zip、Moon-Seraph.glb …）
    sourceSets["androidTest"].assets.srcDir("../core/src/test/resources")

    androidResources { noCompress += listOf("task", "glb", "zip") }

    testOptions { animationsDisabled = true }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

// MediaPipe 姿态模型（world landmarks）。构建时下载到 assets，不提交进仓库。
val poseModel = layout.projectDirectory.file("src/main/assets/pose_landmarker_full.task")
val downloadPoseModel by tasks.registering {
    outputs.file(poseModel)
    doLast {
        val f = poseModel.asFile
        if (!f.exists() || f.length() < 1_000_000) {
            f.parentFile.mkdirs()
            val url = "https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task"
            URI(url).toURL().openStream().use { input -> f.outputStream().use { input.copyTo(it) } }
        }
    }
}
tasks.named("preBuild") { dependsOn(downloadPoseModel) }

dependencies {
    implementation(project(":core"))

    val composeBom = platform("androidx.compose:compose-bom:2025.08.00")
    implementation(composeBom)
    androidTestImplementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    val filament = "1.81.0"
    implementation("com.google.android.filament:filament-android:$filament")
    implementation("com.google.android.filament:gltfio-android:$filament")
    implementation("com.google.android.filament:filament-utils-android:$filament")

    implementation("com.google.mediapipe:tasks-vision:0.10.26")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
