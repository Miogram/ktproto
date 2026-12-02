plugins {
    id("ktproto.kotlin-library")
}

description = "ktproto cryptography of mtproto 2.0: aes-ige, aes-ctr, rsa_pad, pq factorization, dh checks, kdf, srp and secret chat crypto"

dependencies {
    api(project(":ktproto-core"))
}
