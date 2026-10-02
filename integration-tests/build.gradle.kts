import java.util.Properties

plugins {
    id("ktproto.kotlin-library")
}

val integrationTest: SourceSet = sourceSets.create("integrationTest") {
    compileClasspath += sourceSets.main.get().output
    runtimeClasspath += sourceSets.main.get().output
}

configurations[integrationTest.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[integrationTest.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())

dependencies {
    "integrationTestImplementation"(project(":ktproto-client"))
    "integrationTestImplementation"(libs.kotlinx.coroutines.test)
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}

tasks.register<Test>("integrationTest") {
    description = "Runs the tests against the Telegram test servers."
    group = "verification"
    testClassesDirs = integrationTest.output.classesDirs
    classpath = integrationTest.runtimeClasspath
    useJUnitPlatform()
    outputs.upToDateWhen { false }
    val apiId = providers.environmentVariable("TELEGRAM_API_ID").orElse(localProperties.getProperty("telegram.apiId") ?: "")
    val apiHash = providers.environmentVariable("TELEGRAM_API_HASH").orElse(localProperties.getProperty("telegram.apiHash") ?: "")
    systemProperty("telegram.apiId", apiId.get())
    systemProperty("telegram.apiHash", apiHash.get())
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = true
    }
}

kover {
    currentProject {
        instrumentation {
            disabledForTestTasks.add("integrationTest")
        }
    }
}
