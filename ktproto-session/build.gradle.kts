plugins {
    id("ktproto.kotlin-library")
}

description = "ktproto session layer: auth key exchange with the security guidelines' checks, the encrypted mtproto 2.0 session and pfs"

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
