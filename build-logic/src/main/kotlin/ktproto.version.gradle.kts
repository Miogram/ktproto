import cn.ellerotta.ktproto.build.version.GenerateVersionTask
import cn.ellerotta.ktproto.build.version.GitCommit
import cn.ellerotta.ktproto.build.version.GitDirty

plugins {
    id("ktproto.kotlin-library")
}

val repository = rootDir
val gitCommit = providers.of(GitCommit::class) { parameters.directory.set(repository) }
val gitDirty = providers.of(GitDirty::class) { parameters.directory.set(repository) }
val releaseVersion = version.toString()

val generateVersion = tasks.register<GenerateVersionTask>("generateKtprotoVersion") {
    group = "build"
    description = "Generates KtprotoVersion from gradle.properties and the git state."
    version.set(releaseVersion)
    commit.set(gitCommit)
    dirty.set(gitDirty.orElse(false))
    outputDirectory.set(layout.buildDirectory.dir("generated/version/kotlin"))
}

kotlin {
    sourceSets.named("main") {
        kotlin.srcDir(generateVersion.flatMap { it.outputDirectory })
    }
}
