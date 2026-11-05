plugins {
    id("ktproto.tl-schema")
}

tlSchema {
    schemaFile.set(rootProject.layout.projectDirectory.file("schema/secret.tl"))
    basePackage.set("cn.ellerotta.ktproto.secret")
}

dependencies {
    api(project(":ktproto-core"))
}
