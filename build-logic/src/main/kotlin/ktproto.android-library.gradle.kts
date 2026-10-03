plugins {
    id("com.android.library")
    `maven-publish`
}

extensions.configure<com.android.build.api.dsl.LibraryExtension> {
    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

afterEvaluate {
    publishing {
        publications {
            create<MavenPublication>("release") {
                from(components["release"])
                pom {
                    name.set(project.name)
                    description.set("ktproto for android: device config, keystore encrypted sessions and update state storage")
                }
            }
        }
    }
}
