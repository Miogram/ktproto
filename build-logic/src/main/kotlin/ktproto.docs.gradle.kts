plugins {
    id("ktproto.dokka")
}

val site = layout.projectDirectory.dir("docs-site")
val npm = providers.gradleProperty("ktproto.docs.npm").orElse("npm")

dokka {
    moduleName.set("ktproto")
    dokkaPublications.html {
        includes.from(site.file("dokka/ktproto.md"))
        outputDirectory.set(layout.buildDirectory.dir("dokka/html"))
    }
}

dependencies {
    dokka(project(":ktproto-core"))
    dokka(project(":ktproto-crypto"))
    dokka(project(":ktproto-transport"))
    dokka(project(":ktproto-mtproto"))
    dokka(project(":ktproto-api"))
    dokka(project(":ktproto-secret"))
    dokka(project(":ktproto-session"))
    dokka(project(":ktproto-client"))
    dokka(project(":ktproto-android"))
    dokka(project(":ktproto-testing"))
}

val docsInstall = tasks.register<Exec>("docsInstall") {
    group = "documentation"
    description = "Installs the pinned site generator from docs-site/package-lock.json."
    workingDir(site)
    commandLine(npm.get(), "ci", "--prefer-offline", "--no-audit", "--no-fund", "--ignore-scripts")
    inputs.file(site.file("package-lock.json"))
    outputs.dir(site.dir("node_modules"))
}

val docsGuides = tasks.register<Exec>("docsGuides") {
    group = "documentation"
    description = "Renders the guides in docs-site with VitePress."
    dependsOn(docsInstall)
    workingDir(site)
    commandLine("node", "node_modules/vitepress/bin/vitepress.js", "build", ".")
    inputs.files(
        fileTree(site) {
            exclude("node_modules/**", ".vitepress/cache/**", ".vitepress/dist/**")
        },
    )
    inputs.dir(layout.projectDirectory.dir("docs-samples/src"))
    outputs.dir(site.dir(".vitepress/dist"))
}

tasks.register<Sync>("docs") {
    group = "documentation"
    description = "Builds the documentation site (guides and API reference) into build/docs-site."
    from(docsGuides.map { it.outputs.files })
    into("api") {
        from(tasks.named("dokkaGeneratePublicationHtml"))
    }
    into(layout.buildDirectory.dir("docs-site"))
}
