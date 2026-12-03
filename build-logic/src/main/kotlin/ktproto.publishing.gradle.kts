import cn.ellerotta.ktproto.build.publish.Jitpack

plugins {
    id("com.vanniktech.maven.publish.base")
}

val forgejoUrl = providers.gradleProperty("ktproto.forgejo.url")
val githubPackagesUrl = providers.gradleProperty("ktproto.githubPackages.url")
    .orElse("https://maven.pkg.github.com/Miogram/ktproto")
val stagingDirectory = providers.gradleProperty("ktproto.staging.dir")
    .map { rootProject.layout.projectDirectory.dir(it) }
    .orElse(rootProject.layout.buildDirectory.dir("maven-repo"))
val public = providers.gradleProperty("ktproto.public").map(String::toBoolean).orElse(false)
val signingKey = providers.gradleProperty("signingInMemoryKey")

mavenPublishing {
    if (Jitpack.active(project)) {
        coordinates(Jitpack.group(project), project.name, Jitpack.version(project))
    } else {
        coordinates(group.toString(), project.name, version.toString())
    }
    pomFromGradleProperties()
    pom {
        name.set(project.name)
        description.set(provider { project.description ?: error("${project.path} needs a description for its pom") })
    }
    if (public.get()) {
        publishToMavenCentral()
    }
    if (signingKey.isPresent) {
        signAllPublications()
    }
}

publishing {
    repositories {
        if (forgejoUrl.isPresent) {
            maven {
                name = "forgejo"
                url = uri(forgejoUrl.get())
                isAllowInsecureProtocol = url.scheme == "http"
                credentials(PasswordCredentials::class)
            }
        }
        maven {
            name = "githubPackages"
            url = uri(githubPackagesUrl.get())
            credentials(PasswordCredentials::class)
        }
        maven {
            name = "staging"
            url = uri(stagingDirectory.get().asFile)
        }
    }
}
