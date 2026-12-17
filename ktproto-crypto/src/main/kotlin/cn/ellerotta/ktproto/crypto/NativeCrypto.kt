package cn.ellerotta.ktproto.crypto

import cn.ellerotta.ktproto.InternalKtprotoApi
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * the native library `libktproto` (rust, the aes, sha-2 and pbkdf2 crates of rustcrypto) that runs aes-ige, aes-ctr,
 * whole mtproto 2.0 messages and pbkdf2; android apps get it for every abi with `ktproto-android`, jvm tests load the
 * host build named by the system property `ktproto.native.library`
 */
internal object NativeCrypto {
    private const val LIBRARY = "ktproto"
    private const val HOST_LIBRARY = "ktproto.native.library"

    init {
        val host = System.getProperty(HOST_LIBRARY)
        val failure = try {
            if (host != null) System.load(hostCopy(host)) else System.loadLibrary(LIBRARY)
            null
        } catch (e: UnsatisfiedLinkError) {
            e
        } catch (e: IOException) {
            e
        }
        if (failure != null) {
            val needed = if (host != null) {
                "the host build $host (from :ktproto-crypto:cargoHost) is missing or broken"
            } else {
                "android apps get lib$LIBRARY.so for arm64-v8a, armeabi-v7a, x86_64 and x86 with cn.ellerotta.ktproto:ktproto-android; " +
                    "jvm tests name a build for their machine with -D$HOST_LIBRARY"
            }
            throw UnsatisfiedLinkError("ktproto's native crypto library did not load (${failure.message}): $needed").apply { initCause(failure) }
        }
    }

    fun load() {}

    // a library loads into one class loader only, and test frameworks that load classes once per sandbox load it again
    private fun hostCopy(path: String): String {
        val name = File(path).name
        val copy = Files.createTempFile(name.substringBefore('.'), "." + name.substringAfter('.', "so"))
        Files.copy(File(path).toPath(), copy, StandardCopyOption.REPLACE_EXISTING)
        copy.toFile().deleteOnExit()
        return copy.toString()
    }

    @JvmStatic
    external fun ige(encrypt: Boolean, key: ByteArray, iv: ByteArray, data: ByteArray, offset: Int, length: Int)

    @JvmStatic
    external fun ctrStateSize(): Int

    @JvmStatic
    external fun ctrInit(state: ByteBuffer, key: ByteArray, iv: ByteArray)

    @JvmStatic
    external fun ctr(state: ByteBuffer, data: ByteArray, offset: Int, length: Int)

    @JvmStatic
    external fun seal(authKey: ByteArray, fromServer: Boolean, data: ByteArray): Int

    @JvmStatic
    external fun open(
        authKey: ByteArray,
        fromServer: Boolean,
        payload: ByteArray,
        encryptedLength: Int,
        header: ByteArray,
        wholeWords: Boolean,
    ): ByteArray?

    @JvmStatic
    external fun pbkdf2Sha512(password: ByteArray, salt: ByteArray, iterations: Int, output: ByteArray)
}

/** loads ktproto's native crypto library now, so a missing one fails where a client is made rather than at its first message */
@InternalKtprotoApi
public fun loadNativeCrypto() {
    NativeCrypto.load()
}
