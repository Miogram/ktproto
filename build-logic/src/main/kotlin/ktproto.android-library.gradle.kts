import cn.ellerotta.ktproto.build.publish.StrippedSources
import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar

plugins {
    id("com.android.library")
}

if (project.name.startsWith("ktproto-")) {
    apply(plugin = "ktproto.dokka")
    apply(plugin = "ktproto.publishing")
    extensions.configure<MavenPublishBaseExtension> {
        configure(AndroidSingleVariantLibrary(JavadocJar.Dokka("dokkaGeneratePublicationHtml"), SourcesJar.Sources(), "release"))
    }
    StrippedSources.android(project, "release")
}
