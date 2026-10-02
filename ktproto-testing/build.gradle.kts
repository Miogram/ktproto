plugins {
    id("ktproto.kotlin-library")
}

// Test fixtures shared by the test suites: in-memory connections, scripted randomness, the
// official auth key sample and the in-process fake Telegram server. Not shipped to apps.
dependencies {
    api(project(":ktproto-session"))
    api(project(":ktproto-api"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
