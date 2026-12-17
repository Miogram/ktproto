import cn.ellerotta.ktproto.build.publish.Jitpack
import cn.ellerotta.ktproto.build.publish.StrippedSources
import cn.ellerotta.ktproto.build.rust.testsLoadHostNativeLibrary
import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar

plugins {
    id("com.android.library")
}

if (project.name.startsWith("ktproto-")) {
    apply(plugin = "ktproto.dokka")
    apply(plugin = "ktproto.publishing")
    extensions.configure<MavenPublishBaseExtension> {
        configure(AndroidSingleVariantLibrary(Jitpack.javadocJar(project), SourcesJar.Sources(), "release"))
    }
    StrippedSources.android(project, "release")
}

testsLoadHostNativeLibrary()
