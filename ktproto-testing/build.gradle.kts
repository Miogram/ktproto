plugins {
    id("ktproto.kotlin-library")
}

description = "ktproto test fixtures: an in-process fake telegram cluster for offline tests of apps built on ktproto"

dependencies {
    api(project(":ktproto-session"))
    api(project(":ktproto-api"))
    api(project(":ktproto-secret"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
