plugins {
    id("ktproto.tl-schema")
}

tlSchema {
    schemaFile.set(rootProject.layout.projectDirectory.file("schema/mtproto.tl"))
    basePackage.set("cn.ellerotta.ktproto.mtproto")
}

dependencies {
    api(project(":ktproto-core"))
}
