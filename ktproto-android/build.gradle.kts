plugins {
    id("ktproto.android-library")
}

description = "ktproto for android: device config, keystore encrypted session, update, peer and secret chat storage, network watcher"

android {
    namespace = "cn.ellerotta.ktproto.android"
    compileSdk = providers.gradleProperty("ktproto.compileSdk").map(String::toInt).getOrElse(37)
    defaultConfig {
        minSdk = 31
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

dependencies {
    api(project(":ktproto-client"))
    testImplementation(kotlin("test-junit5"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
}
