import cn.ellerotta.ktproto.build.rust.ANDROID_TARGETS
import cn.ellerotta.ktproto.build.rust.CargoBuildTask
import cn.ellerotta.ktproto.build.rust.NATIVE_CRATE
import cn.ellerotta.ktproto.build.rust.cargoCommand

plugins {
    id("ktproto.android-library")
}

description = "ktproto for android: the native crypto library for every abi, device config, keystore encrypted session, update, peer and secret chat storage, network watcher"

android {
    namespace = "cn.ellerotta.ktproto.android"
    compileSdk = providers.gradleProperty("ktproto.compileSdk").map(String::toInt).getOrElse(37)
    ndkVersion = "29.0.14206865"
    defaultConfig {
        minSdk = 31
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.all { it.useJUnitPlatform() }
    }
}

kotlin {
    explicitApi()
    compilerOptions {
        allWarningsAsErrors.set(true)
        optIn.add("cn.ellerotta.ktproto.InternalKtprotoApi")
    }
}

val cargoAndroid = tasks.register<CargoBuildTask>("cargoAndroid") {
    val crateDir = rootProject.layout.projectDirectory.dir(NATIVE_CRATE)
    crate.set(crateDir)
    sources.from(fileTree(crateDir))
    cargo.set(cargoCommand(providers))
    abis.set(ANDROID_TARGETS.keys.toList())
    ndk.set(androidComponents.sdkComponents.ndkDirectory)
    minSdk.set(31)
    targetDirectory.set(layout.buildDirectory.dir("cargo"))
    outputDirectory.set(layout.buildDirectory.dir("rustJniLibs"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.jniLibs?.addGeneratedSourceDirectory(cargoAndroid, CargoBuildTask::outputDirectory)
    }
}

dependencies {
    api(project(":ktproto-client"))
    testImplementation(kotlin("test-junit5"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
}
