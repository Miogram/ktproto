plugins {
    id("ktproto.tl-schema")
}

description = "ktproto classes generated from the telegram api schema, one class per constructor and method, no registry"

tlSchema {
    schemaFile.set(rootProject.layout.projectDirectory.file("schema/api.tl"))
    basePackage.set("cn.ellerotta.ktproto.api")
    legacyFile.set(rootProject.layout.projectDirectory.file("schema/legacy.tl"))
}

dependencies {
    api(project(":ktproto-core"))
}
