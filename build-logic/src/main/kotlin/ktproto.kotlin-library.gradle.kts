import cn.ellerotta.ktproto.build.publish.Jitpack
import cn.ellerotta.ktproto.build.publish.StrippedSources
import cn.ellerotta.ktproto.build.rust.testsLoadHostNativeLibrary
import com.vanniktech.maven.publish.KotlinJvm
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlinx.kover")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

if (project.name.startsWith("ktproto-")) {
    apply(plugin = "ktproto.dokka")
    apply(plugin = "ktproto.publishing")
    extensions.configure<MavenPublishBaseExtension> {
        configure(KotlinJvm(Jitpack.javadocJar(project), SourcesJar.Sources()))
    }
    StrippedSources.jvm(project)
    apply(plugin = "ru.vyarus.animalsniffer")
    dependencies {
        "signature"(variantOf(libs.findLibrary("gummy-bears-api31").get()) { artifactType("signature") })
    }
}

kotlin {
    explicitApi()
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
        optIn.add("cn.ellerotta.ktproto.InternalKtprotoApi")
    }
}

dependencies {
    "testImplementation"(kotlin("test"))
    "testImplementation"(platform(libs.findLibrary("junit-bom").get()))
    "testImplementation"(libs.findLibrary("junit-jupiter").get())
    "testRuntimeOnly"(libs.findLibrary("junit-platform-launcher").get())
}

testsLoadHostNativeLibrary()

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    maxHeapSize = "1g"
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
