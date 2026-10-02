plugins {
    id("ktproto.kotlin-library")
}

dependencies {
    api(project(":ktproto-core"))
    implementation(project(":ktproto-crypto"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.test)
}

dependencies {
    testImplementation(project(":ktproto-testing"))
}
