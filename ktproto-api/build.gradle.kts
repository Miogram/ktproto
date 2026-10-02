plugins {
    id("ktproto.tl-schema")
}

tlSchema {
    schemaFile.set(rootProject.layout.projectDirectory.file("schema/api.tl"))
    basePackage.set("cn.ellerotta.ktproto.api")
}

dependencies {
    api(project(":ktproto-core"))
}
