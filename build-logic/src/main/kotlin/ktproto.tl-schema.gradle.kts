// Generates Kotlin sources from a TL schema at build time and adds them to the main source set.
import cn.ellerotta.ktproto.build.tl.GenerateTlSourcesTask
import cn.ellerotta.ktproto.build.tl.TlSchemaExtension

plugins {
    id("ktproto.kotlin-library")
}

val tlSchema = extensions.create<TlSchemaExtension>("tlSchema")

val generateTlSources = tasks.register<GenerateTlSourcesTask>("generateTlSources") {
    group = "build"
    description = "Generates Kotlin classes from the TL schema."
    schemaFile.set(tlSchema.schemaFile)
    basePackage.set(tlSchema.basePackage)
    outputDirectory.set(layout.buildDirectory.dir("generated/tl/kotlin"))
    testOutputDirectory.set(layout.buildDirectory.dir("generated/tl/test-kotlin"))
    reportDirectory.set(layout.buildDirectory.dir("reports/tl"))
}

kotlin {
    sourceSets.named("main") {
        kotlin.srcDir(generateTlSources.flatMap { it.outputDirectory })
    }
    sourceSets.named("test") {
        kotlin.srcDir(generateTlSources.flatMap { it.testOutputDirectory })
    }
}
