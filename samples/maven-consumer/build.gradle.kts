import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    kotlin("jvm") version "2.4.20"
    application
}

val ktproto = Properties().apply { file("../../gradle.properties").inputStream().use { load(it) } }.getProperty("version")

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("cn.ellerotta.ktproto:ktproto-bom:$ktproto"))
    implementation("cn.ellerotta.ktproto:ktproto-client")
    implementation("cn.ellerotta.ktproto:ktproto-testing")
}

application {
    mainClass.set("MainKt")
}
