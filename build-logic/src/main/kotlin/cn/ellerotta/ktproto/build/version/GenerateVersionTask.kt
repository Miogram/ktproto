package cn.ellerotta.ktproto.build.version

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject

/** writes `cn.ellerotta.ktproto.KtprotoVersion` from the project version and the git state */
@CacheableTask
abstract class GenerateVersionTask : DefaultTask() {
    /** the release version, `version` in gradle.properties */
    @get:Input
    abstract val version: Property<String>

    /** short hash of HEAD, absent without git */
    @get:Input
    @get:Optional
    abstract val commit: Property<String>

    /** true when the tree has uncommitted changes */
    @get:Input
    abstract val dirty: Property<Boolean>

    /** directory that receives the source (cleared on every run) */
    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val out = outputDirectory.get().asFile
        out.deleteRecursively()
        val file = out.resolve("cn/ellerotta/ktproto/KtprotoVersion.kt")
        file.parentFile.mkdirs()
        file.writeText(versionSource(version.get(), commit.orNull, dirty.get()))
    }
}

/** `<version>-<commit>`, `-dirty` with uncommitted changes, the plain version without a commit */
fun versionName(version: String, commit: String?, dirty: Boolean): String =
    if (commit == null) version else "$version-$commit" + if (dirty) "-dirty" else ""

/** the kotlin source of `KtprotoVersion` */
fun versionSource(version: String, commit: String?, dirty: Boolean): String = """
    |// generated from gradle.properties and git by build-logic, do not edit
    |package cn.ellerotta.ktproto
    |
    |/**
    | * the version of this ktproto build: `<version>-<commit>`, `-dirty` when the tree had
    | * uncommitted changes, or the plain version when it was built without git (from a sources
    | * jar). the tl layer of the api schema is `cn.ellerotta.ktproto.api.LAYER` in `ktproto-api`
    | */
    |public object KtprotoVersion {
    |    /** the full version, e.g. `0.2.0-370a651` or `0.2.0-370a651-dirty` */
    |    public const val NAME: String = "${versionName(version, commit, dirty)}"
    |
    |    /** the release version, also the maven version of the artifacts */
    |    public const val VERSION: String = "$version"
    |
    |    /** the short commit hash the build was made from, null without git */
    |    public val COMMIT: String? = ${commit?.let { "\"$it\"" } ?: "null"}
    |
    |    /** true when the build had uncommitted changes */
    |    public const val DIRTY: Boolean = ${commit != null && dirty}
    |}
    |""".trimMargin()

/** runs git in [Parameters.directory]; null when git is missing or the directory is not a repository */
abstract class GitValueSource<T : Any> : ValueSource<T, GitValueSource.Parameters> {
    interface Parameters : ValueSourceParameters {
        val directory: Property<File>
    }

    @get:Inject
    abstract val exec: ExecOperations

    protected fun git(vararg args: String): String? = try {
        val output = ByteArrayOutputStream()
        val result = exec.exec {
            workingDir = parameters.directory.get()
            commandLine("git", *args)
            standardOutput = output
            errorOutput = ByteArrayOutputStream()
            isIgnoreExitValue = true
        }
        if (result.exitValue == 0) output.toString().trim() else null
    } catch (_: Exception) {
        null
    }
}

/** the short hash of HEAD */
abstract class GitCommit : GitValueSource<String>() {
    override fun obtain(): String? = git("rev-parse", "--short=7", "HEAD")?.ifEmpty { null }
}

/** true when tracked files have uncommitted changes */
abstract class GitDirty : GitValueSource<Boolean>() {
    override fun obtain(): Boolean? = git("status", "--porcelain", "--untracked-files=no")?.isNotEmpty()
}
