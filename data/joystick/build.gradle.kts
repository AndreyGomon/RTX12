import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidLibrary)
}

val nativeOs = System.getProperty("os.name").lowercase()
val nativeArch = System.getProperty("os.arch").lowercase()
val lwjglNatives = providers.gradleProperty("lwjglNatives").getOrElse(
    when {
        nativeOs.startsWith("linux") && nativeArch in listOf("amd64", "x86_64") -> "natives-linux"
        nativeOs.startsWith("linux") && nativeArch in listOf("aarch64", "arm64") -> "natives-linux-arm64"
        nativeOs.startsWith("windows") && nativeArch in listOf("amd64", "x86_64") -> "natives-windows"
        nativeOs.startsWith("windows") && nativeArch in listOf("aarch64", "arm64") -> "natives-windows-arm64"
        else -> error("Desktop joystick supports Linux/Windows x64/ARM64: $nativeOs/$nativeArch")
    },
)

kotlin {
    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    }
    sourceSets {
        commonMain.dependencies { api(project(":core:joystick")) }
        commonTest.dependencies { implementation(kotlin("test")) }
        val desktopMain by getting
        desktopMain.dependencies {
            implementation(libs.lwjgl.core)
            implementation(libs.lwjgl.glfw)
            runtimeOnly("org.lwjgl:lwjgl:${libs.versions.lwjgl.get()}:$lwjglNatives")
            runtimeOnly("org.lwjgl:lwjgl-glfw:${libs.versions.lwjgl.get()}:$lwjglNatives")
        }
    }
}

android {
    namespace = "io.github.andreygomon.rtx12.data.joystick"
    compileSdk = 35
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
