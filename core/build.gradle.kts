plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    api("com.anthropic:anthropic-java:3.15.0")
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}

// 本地 / CI 的 JVM 测试需要宿主机版本的 libmoonnative（CMake 构建，见 native/）。
val nativeHostDir = layout.buildDirectory.dir("native-host")
val buildNativeHost by tasks.registering(Exec::class) {
    val src = rootProject.file("native")
    inputs.dir(src)
    outputs.dir(nativeHostDir)
    val out = nativeHostDir.get().asFile
    commandLine("bash", "-c",
        "cmake -S '${src}' -B '${out}/build' -G Ninja -DCMAKE_BUILD_TYPE=Release -DMOON_HOST_JNI=ON >/dev/null && " +
        "cmake --build '${out}/build' && cp '${out}/build/libmoonnative.so' '${out}/'")
}

tasks.test {
    dependsOn(buildNativeHost)
    systemProperty("moon.native.lib", nativeHostDir.get().file("libmoonnative.so").asFile.absolutePath)
    systemProperty("moon.export.dir", rootProject.layout.buildDirectory.dir("exported-glb").get().asFile.absolutePath)
    maxHeapSize = "3g"
    testLogging {
        events("failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
