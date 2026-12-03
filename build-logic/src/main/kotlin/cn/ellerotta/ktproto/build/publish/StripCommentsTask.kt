package cn.ellerotta.ktproto.build.publish

import com.android.build.api.variant.LibraryAndroidComponentsExtension
import com.android.build.api.variant.Sources
import org.gradle.api.DefaultTask
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.DuplicatesStrategy
import org.gradle.api.file.FileSystemOperations
import org.gradle.api.file.FileTreeElement
import org.gradle.api.file.RegularFile
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.jvm.tasks.Jar
import org.gradle.process.ExecOperations
import java.io.File
import java.io.OutputStream
import javax.inject.Inject

/** copies a module's sources and removes their comments with `scripts/mirror_tool.py strip`, for the published sources jar */
@CacheableTask
abstract class StripCommentsTask : DefaultTask() {
    /** the source directories, copied with their paths relative to each directory */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val sources: ConfigurableFileCollection

    /** `scripts/mirror_tool.py` */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val script: RegularFileProperty

    /** the stripped copy (replaced on every run) */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:Inject
    abstract val files: FileSystemOperations

    @get:Inject
    abstract val exec: ExecOperations

    @TaskAction
    fun strip() {
        files.sync {
            from(sources)
            into(outputDirectory)
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        }
        exec.exec {
            commandLine("python3", script.get().asFile.absolutePath, "strip", outputDirectory.get().asFile.absolutePath)
            standardOutput = OutputStream.nullOutputStream()
        }
    }
}

/** makes the published sources jar of a `ktproto-*` module hold its sources without comments */
object StrippedSources {
    /** the jvm module's `sourcesJar` takes its main sources, generated ones included */
    fun jvm(project: Project) {
        val script = project.mirrorTool() ?: return
        val main = project.extensions.getByType(SourceSetContainer::class.java).getByName("main")
        val strip = project.registerStrip(script)
        strip.configure { sources.from(main.allSource) }
        project.useStripped("sourcesJar", strip)
    }

    /** the android module's sources jar of [variant] takes its java and kotlin sources */
    fun android(project: Project, variant: String) {
        val script = project.mirrorTool() ?: return
        val strip = project.registerStrip(script)
        val components = project.extensions.getByType(LibraryAndroidComponentsExtension::class.java)
        components.onVariants(components.selector().withName(variant)) { published ->
            val code: Sources = published.sources
            val dirs = listOfNotNull(code.java?.all, code.kotlin?.all)
            strip.configure { sources.from(dirs) }
        }
        project.useStripped("source${variant.replaceFirstChar(Char::uppercaseChar)}Jar", strip)
    }
}

/**
 * null in the public mirror, whose sources have no comments and which ships without the tool, and where `python3`
 * is not on the path (a build image without it publishes the sources as they are)
 */
private fun Project.mirrorTool(): RegularFile? =
    rootProject.layout.projectDirectory.file("scripts/mirror_tool.py").takeIf { it.asFile.isFile && hasPython() }

private fun Project.hasPython(): Boolean =
    providers.environmentVariable("PATH").orNull.orEmpty().split(File.pathSeparator)
        .any { it.isNotEmpty() && File(it, "python3").canExecute() }

private fun Project.strippedDirectory(): File = layout.buildDirectory.dir("stripped-sources").get().asFile

private fun Project.registerStrip(script: RegularFile): TaskProvider<StripCommentsTask> {
    val output = strippedDirectory()
    return tasks.register("stripSourceComments", StripCommentsTask::class.java) {
        description = "Copies the main sources without comments for the published sources jar."
        this.script.set(script)
        outputDirectory.set(output)
    }
}

private fun Project.useStripped(jarTask: String, strip: TaskProvider<StripCommentsTask>) {
    val stripped = strippedDirectory()
    tasks.withType(Jar::class.java).named { it == jarTask }.configureEach {
        exclude(OutsideOf(stripped))
        from(strip)
    }
}

/** true for files outside [directory]: the original sources a jar would take besides the stripped copy */
private class OutsideOf(private val directory: File) : Spec<FileTreeElement> {
    override fun isSatisfiedBy(element: FileTreeElement): Boolean = !element.file.startsWith(directory)
}
