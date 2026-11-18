pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        exclusiveContent {
            forRepository { mavenLocal() }
            filter { includeGroup("cn.ellerotta.ktproto") }
        }
        mavenCentral()
    }
}

rootProject.name = "maven-consumer"
