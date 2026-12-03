val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

fun RepositoryHandler.mirrorFirst() {
    val mirror = maven {
        name = "GoogleMavenCentralMirror"
        url = uri(centralMirror)
    }
    remove(mirror)
    addFirst(mirror)
}

settingsEvaluated {
    if (pluginManagement.repositories.isEmpty()) {
        pluginManagement.repositories.gradlePluginPortal()
    }
    pluginManagement.repositories.mirrorFirst()
    dependencyResolutionManagement.repositories.mirrorFirst()
}
