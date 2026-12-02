plugins {
    id("ktproto.kotlin-library")
}

description = "ktproto telegram client: TelegramClient, session storage, updates, peer cache, file transfers, secret chats"

dependencies {
    api(project(":ktproto-session"))
    api(project(":ktproto-api"))
    api(project(":ktproto-secret"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(project(":ktproto-testing"))
    testImplementation(libs.kotlinx.coroutines.test)
}
