import cn.ellerotta.ktproto.build.rust.CargoBuildTask
import cn.ellerotta.ktproto.build.rust.cargoCommand

plugins {
    id("ktproto.kotlin-library")
}

description = "ktproto cryptography of mtproto 2.0: aes-ige, aes-ctr and whole messages in native code, rsa_pad, pq factorization, dh checks, kdf, srp and secret chat crypto"

dependencies {
    api(project(":ktproto-core"))
}

tasks.register<CargoBuildTask>("cargoHost") {
    crate.set(layout.projectDirectory.dir("src/main/rust"))
    sources.from(fileTree("src/main/rust"))
    cargo.set(cargoCommand(providers))
    targetDirectory.set(layout.buildDirectory.dir("cargo"))
    outputDirectory.set(layout.buildDirectory.dir("rustHost"))
}
