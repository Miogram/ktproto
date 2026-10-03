plugins {
    kotlin("jvm") version "2.4.20"
    application
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("cn.ellerotta.ktproto:ktproto-client:0.1.0")
    implementation("cn.ellerotta.ktproto:ktproto-testing:0.1.0")
}

application {
    mainClass.set("MainKt")
}
