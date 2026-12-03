package cn.ellerotta.ktproto.build.publish

import com.vanniktech.maven.publish.JavadocJar
import org.gradle.api.Project

/**
 * a build on jitpack (https://jitpack.io/docs/BUILDING/): it sets `JITPACK`, `GROUP`, `ARTIFACT` and `VERSION`
 * and serves the artifacts as `com.github.Miogram.ktproto:<module>:<tag or commit>`, so the poms, the module
 * metadata and the bom must name the modules that way
 */
object Jitpack {
    /** true on jitpack */
    fun active(project: Project): Boolean = project.env("JITPACK") == "true"

    /** the group jitpack serves a multi-module build under, `com.github.Miogram.ktproto` */
    fun group(project: Project): String =
        "${project.env("GROUP") ?: "com.github.Miogram"}.${project.env("ARTIFACT") ?: "ktproto"}"

    /** the tag or commit jitpack builds */
    fun version(project: Project): String = project.env("VERSION") ?: project.version.toString()

    /** dokka's javadoc jar, an empty one on jitpack (its time limit; the api reference is on the docs site) */
    fun javadocJar(project: Project): JavadocJar =
        if (active(project)) JavadocJar.Empty() else JavadocJar.Dokka("dokkaGeneratePublicationHtml")

    private fun Project.env(name: String): String? = providers.environmentVariable(name).orNull
}
