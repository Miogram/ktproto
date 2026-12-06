package cn.ellerotta.ktproto.build.tl

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/** generates Kotlin sources from a TL schema file with [KotlinGenerator] */
@CacheableTask
abstract class GenerateTlSourcesTask : DefaultTask() {
    /** the `.tl` schema file */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val schemaFile: RegularFileProperty

    /** earlier layers' constructors that decode as the current ones of their names, if any */
    @get:InputFile
    @get:Optional
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val legacyFile: RegularFileProperty

    /** base package of the generated classes */
    @get:Input
    abstract val basePackage: Property<String>

    /** directory that receives the generated sources (cleared on every run) */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    /** directory that receives generated test-only sample values (cleared on every run) */
    @get:OutputDirectory
    abstract val testOutputDirectory: DirectoryProperty

    /** text report listing generated and skipped combinators */
    @get:OutputDirectory
    abstract val reportDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val source = schemaFile.get().asFile
        val schema = TlParser.parse(source.readText())
        val legacy = legacyFile.orNull?.asFile?.let { TlParser.parse(it.readText()) }
        require(legacy == null || legacy.functions.isEmpty()) { "a legacy schema holds constructors only" }
        val generator = KotlinGenerator(schema, basePackage.get(), source.name, legacy = legacy?.constructors.orEmpty())
        val out = outputDirectory.get().asFile
        out.deleteRecursively()
        for ((path, content) in generator.generate()) {
            val file = out.resolve(path)
            file.parentFile.mkdirs()
            file.writeText(content)
        }
        val testOut = testOutputDirectory.get().asFile
        testOut.deleteRecursively()
        for ((path, content) in generator.generateSamples()) {
            val file = testOut.resolve(path)
            file.parentFile.mkdirs()
            file.writeText(content)
        }
        val report = reportDirectory.get().asFile
        report.mkdirs()
        report.resolve("tl-generation.txt").writeText(buildString {
            appendLine("schema: ${source.name}, layer: ${schema.layer}")
            appendLine("constructors generated: ${generator.supportedConstructors.size} of ${schema.constructors.size}")
            appendLine("functions generated: ${generator.supportedFunctions.size} of ${schema.functions.size}")
            appendLine("skipped:")
            generator.skipped.forEach { (name, reason) -> appendLine("  $name: $reason") }
        })
        logger.lifecycle(
            "TL ${source.name}: ${generator.supportedConstructors.size} constructors, " +
                "${generator.supportedFunctions.size} functions, ${generator.skipped.size} skipped",
        )
    }
}
