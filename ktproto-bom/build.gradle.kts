import com.vanniktech.maven.publish.JavaPlatform

plugins {
    `java-platform`
    id("ktproto.publishing")
}

description = "ktproto bill of materials: one version for every ktproto module"

dependencies {
    constraints {
        api(project(":ktproto-core"))
        api(project(":ktproto-crypto"))
        api(project(":ktproto-transport"))
        api(project(":ktproto-mtproto"))
        api(project(":ktproto-api"))
        api(project(":ktproto-secret"))
        api(project(":ktproto-session"))
        api(project(":ktproto-client"))
        api(project(":ktproto-android"))
        api(project(":ktproto-testing"))
    }
}

mavenPublishing {
    configure(JavaPlatform())
}
