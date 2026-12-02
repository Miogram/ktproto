plugins {
    id("ktproto.coverage")
    id("ktproto.docs")
}

dependencies {
    kover(project(":ktproto-core"))
    kover(project(":ktproto-crypto"))
    kover(project(":ktproto-transport"))
    kover(project(":ktproto-mtproto"))
    kover(project(":ktproto-api"))
    kover(project(":ktproto-secret"))
    kover(project(":ktproto-session"))
    kover(project(":ktproto-client"))
}
