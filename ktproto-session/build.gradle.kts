plugins {
    id("ktproto.kotlin-library")
}

dependencies {
    api(project(":ktproto-core"))
    api(project(":ktproto-crypto"))
    api(project(":ktproto-transport"))
    api(project(":ktproto-mtproto"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.test)
}

dependencies {
    testImplementation(project(":ktproto-testing"))
}
