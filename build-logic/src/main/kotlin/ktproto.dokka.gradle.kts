plugins {
    id("org.jetbrains.dokka")
}

val docsSite = rootProject.layout.projectDirectory.dir("docs-site")
val offline = providers.gradleProperty("ktproto.docs.offline").map(String::toBoolean).orElse(false)
val sourceRevision = providers.gradleProperty("ktproto.docs.revision").orElse("v$version")

dokka {
    moduleName.set(project.name)
    moduleVersion.set(version.toString())
    dokkaPublications.configureEach {
        offlineMode.set(offline)
        suppressObviousFunctions.set(true)
    }
    dokkaSourceSets.configureEach {
        val moduleDoc = layout.projectDirectory.file("Module.md")
        if (moduleDoc.asFile.exists()) {
            includes.from(moduleDoc)
        }
        suppressGeneratedFiles.set(false)
        reportUndocumented.set(false)
        jdkVersion.set(17)
        val moduleDirectory = project.name
        sourceLink {
            localDirectory.set(layout.projectDirectory.dir("src/main/kotlin"))
            remoteUrl(sourceRevision.map { revision -> "https://github.com/Miogram/ktproto/blob/$revision/$moduleDirectory/src/main/kotlin" })
            remoteLineSuffix.set("#L")
        }
    }
    pluginsConfiguration.html {
        customStyleSheets.from(docsSite.file("dokka/tokens.css"), docsSite.file("dokka/ktproto.css"))
        customAssets.from(
            docsSite.file("dokka/logo-icon.svg"),
            docsSite.file("public/fonts/GoogleSansFlex.woff2"),
        )
        footerMessage.set("ktproto $version · GNU GPL v3 · <a href=\"/\">guides</a>")
        homepageLink.set("https://github.com/Miogram/ktproto")
    }
    val heap = if (project.name == "ktproto-api" || project == rootProject) "2g" else "1g"
    dokkaGeneratorIsolation.set(ProcessIsolation { maxHeapSize.set(heap) })
}
