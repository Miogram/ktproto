plugins {
    id("ktproto.tl-schema")
}

description = "ktproto classes generated from the end-to-end schema of telegram secret chats"

tlSchema {
    schemaFile.set(rootProject.layout.projectDirectory.file("schema/secret.tl"))
    basePackage.set("cn.ellerotta.ktproto.secret")
}

dependencies {
    api(project(":ktproto-core"))
}
