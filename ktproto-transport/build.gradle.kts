plugins {
    id("ktproto.kotlin-library")
}

description = "ktproto mtproto transports: abridged, intermediate and padded intermediate over tcp, obfuscation and mtproxy"

dependencies {
    api(project(":ktproto-core"))
    implementation(project(":ktproto-crypto"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.test)
}

dependencies {
    testImplementation(project(":ktproto-testing"))
}
