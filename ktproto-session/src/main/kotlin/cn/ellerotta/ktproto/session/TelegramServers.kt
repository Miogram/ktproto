package cn.ellerotta.ktproto.session

import cn.ellerotta.ktproto.crypto.RsaPublicKey

/**
 * Address of a Telegram data center.
 *
 * @property id DC number (1..5 in production, 1..3 on the test servers).
 * @property host IP address or host name.
 * @property port TCP port.
 * @property test true for the test servers; adds 10000 to the DC id sent in the handshake.
 * @property media true for media-only DCs; makes the handshake DC id negative.
 */
public data class DcAddress(
    val id: Int,
    val host: String,
    val port: Int = 443,
    val test: Boolean = false,
    val media: Boolean = false,
) {
    /**
     * The `dc` value of `p_q_inner_data_dc`: "10000 has to be added to the DC ID when connecting
     * to the test servers; it has to be made negative if the DC we're connecting to is a media
     * (not CDN) DC" (https://core.telegram.org/mtproto/auth_key, step 4).
     */
    public val handshakeDcId: Int
        get() {
            val base = if (test) id + 10_000 else id
            return if (media) -base else base
        }
}

/**
 * Built-in Telegram server data: the RSA keys and the initial DC addresses.
 *
 * The production key is the one whose fingerprint `0xd09d1d85de64fd85` appears in
 * https://core.telegram.org/mtproto/samples-auth_key. The test key and the addresses are not
 * published on core.telegram.org (they are shown on my.telegram.org); they are taken from tdlib
 * (`PublicRsaKeySharedMain.cpp`, `ConfigManager.cpp`) and listed in docs/NOTES.md.
 */
public object TelegramServers {
    private const val PRODUCTION_KEY_PEM: String =
        "-----BEGIN RSA PUBLIC KEY-----\n" +
            "MIIBCgKCAQEA6LszBcC1LGzyr992NzE0ieY+BSaOW622Aa9Bd4ZHLl+TuFQ4lo4g\n" +
            "5nKaMBwK/BIb9xUfg0Q29/2mgIR6Zr9krM7HjuIcCzFvDtr+L0GQjae9H0pRB2OO\n" +
            "62cECs5HKhT5DZ98K33vmWiLowc621dQuwKWSQKjWf50XYFw42h21P2KXUGyp2y/\n" +
            "+aEyZ+uVgLLQbRA1dEjSDZ2iGRy12Mk5gpYc397aYp438fsJoHIgJ2lgMv5h7WY9\n" +
            "t6N/byY9Nw9p21Og3AoXSL2q/2IJ1WRUhebgAdGVMlV1fkuOQoEzR7EdpqtQD9Cs\n" +
            "5+bfo3Nhmcyvk5ftB0WkJ9z6bNZ7yxrP8wIDAQAB\n" +
            "-----END RSA PUBLIC KEY-----"

    private const val TEST_KEY_PEM: String =
        "-----BEGIN RSA PUBLIC KEY-----\n" +
            "MIIBCgKCAQEAyMEdY1aR+sCR3ZSJrtztKTKqigvO/vBfqACJLZtS7QMgCGXJ6XIR\n" +
            "yy7mx66W0/sOFa7/1mAZtEoIokDP3ShoqF4fVNb6XeqgQfaUHd8wJpDWHcR2OFwv\n" +
            "plUUI1PLTktZ9uW2WE23b+ixNwJjJGwBDJPQEQFBE+vfmH0JP503wr5INS1poWg/\n" +
            "j25sIWeYPHYeOrFp/eXaqhISP6G+q2IeTaWTXpwZj4LzXq5YOpk4bYEQ6mvRq7D1\n" +
            "aHWfYmlEGepfaYR8Q0YqvvhYtMte3ITnuSJs171+GDqpdKcSwHnd6FudwGO4pcCO\n" +
            "j4WcDuXc2CTHgH8gFTNhp/Y8/SpDOhvn9QIDAQAB\n" +
            "-----END RSA PUBLIC KEY-----"

    /** RSA keys of the production servers. */
    public fun productionKeys(): List<RsaPublicKey> = listOf(RsaPublicKey.fromPem(PRODUCTION_KEY_PEM))

    /** RSA keys of the test servers. */
    public fun testKeys(): List<RsaPublicKey> = listOf(RsaPublicKey.fromPem(TEST_KEY_PEM))

    /** Production DC addresses used for the first connection (later replaced by help.getConfig). */
    public fun productionDcs(): List<DcAddress> = listOf(
        DcAddress(1, "149.154.175.50"),
        DcAddress(2, "149.154.167.51"),
        DcAddress(3, "149.154.175.100"),
        DcAddress(4, "149.154.167.91"),
        DcAddress(5, "149.154.171.5"),
    )

    /** Test DC addresses. */
    public fun testDcs(): List<DcAddress> = listOf(
        DcAddress(1, "149.154.175.10", test = true),
        DcAddress(2, "149.154.167.40", test = true),
        DcAddress(3, "149.154.175.117", test = true),
    )
}
