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
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskAction
import org.gradle.api.tasks.TaskProvider
import org.gradle.jvm.tasks.Jar
import java.io.File
import javax.inject.Inject

/** copies a module's sources and removes the comments of its kotlin files ([KotlinComments]), for the published sources jar */
@CacheableTask
abstract class StripCommentsTask : DefaultTask() {
    /** the source directories, copied with their paths relative to each directory */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val sources: ConfigurableFileCollection

    /** the stripped copy (replaced on every run) */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:Inject
    abstract val files: FileSystemOperations

    @TaskAction
    fun strip() {
        files.sync {
            from(sources)
            into(outputDirectory)
            duplicatesStrategy = DuplicatesStrategy.EXCLUDE
        }
        outputDirectory.get().asFile.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val text = file.readText()
            val stripped = try {
                KotlinComments.strip(text)
            } catch (e: KotlinComments.LexException) {
                throw IllegalStateException("${file.name}: ${e.message}", e)
            }
            if (stripped != text) file.writeText(stripped)
        }
    }
}

/** makes the published sources jar of a `ktproto-*` module hold its sources without comments */
object StrippedSources {
    /** the jvm module's `sourcesJar` takes its main sources, generated ones included */
    fun jvm(project: Project) {
        val main = project.extensions.getByType(SourceSetContainer::class.java).getByName("main")
        val strip = project.registerStrip()
        strip.configure { sources.from(main.allSource) }
        project.useStripped("sourcesJar", strip)
    }

    /** the android module's sources jar of [variant] takes its java and kotlin sources */
    fun android(project: Project, variant: String) {
        val strip = project.registerStrip()
        val components = project.extensions.getByType(LibraryAndroidComponentsExtension::class.java)
        components.onVariants(components.selector().withName(variant)) { published ->
            val code: Sources = published.sources
            val dirs = listOfNotNull(code.java?.all, code.kotlin?.all)
            strip.configure { sources.from(dirs) }
        }
        project.useStripped("source${variant.replaceFirstChar(Char::uppercaseChar)}Jar", strip)
    }
}

private fun Project.strippedDirectory(): File = layout.buildDirectory.dir("stripped-sources").get().asFile

private fun Project.registerStrip(): TaskProvider<StripCommentsTask> {
    val output = strippedDirectory()
    return tasks.register("stripSourceComments", StripCommentsTask::class.java) {
        description = "Copies the main sources without comments for the published sources jar."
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
