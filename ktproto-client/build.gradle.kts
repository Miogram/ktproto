plugins {
    id("ktproto.kotlin-library")
}

dependencies {
    api(project(":ktproto-session"))
    api(project(":ktproto-api"))
    api(project(":ktproto-secret"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(project(":ktproto-testing"))
    testImplementation(libs.kotlinx.coroutines.test)
}
