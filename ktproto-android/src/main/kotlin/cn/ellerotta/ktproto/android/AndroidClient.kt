package cn.ellerotta.ktproto.android

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import cn.ellerotta.ktproto.client.ClientConfig
import cn.ellerotta.ktproto.client.EncryptedPeerStorage
import cn.ellerotta.ktproto.client.EncryptedSessionStorage
import cn.ellerotta.ktproto.client.EncryptedUpdateStateStorage
import cn.ellerotta.ktproto.client.FilePeerStorage
import cn.ellerotta.ktproto.client.FileSessionStorage
import cn.ellerotta.ktproto.client.FileUpdateStateStorage
import cn.ellerotta.ktproto.client.PeerStorage
import cn.ellerotta.ktproto.client.SessionStorage
import cn.ellerotta.ktproto.client.UpdateStateStorage
import cn.ellerotta.ktproto.client.secret.EncryptedSecretChatStorage
import cn.ellerotta.ktproto.client.secret.FileSecretChatStorage
import cn.ellerotta.ktproto.client.secret.SecretChatStorage
import java.io.File
import java.security.KeyStore
import java.security.ProviderException
import java.util.Locale
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** session file `ktproto/<name>.session` under [directory] */
public fun sessionFile(directory: File, name: String = "default"): File {
    require(name.isNotEmpty() && name.all { it.isLetterOrDigit() || it == '_' || it == '-' }) { "invalid session name $name" }
    return File(File(directory, "ktproto"), "$name.session")
}

/**
 * stores the session in the no-backup files directory, so auth keys are never part of backups.
 * [encrypted] sessions use aes-256-gcm with a key from [androidKeystoreKey] that never leaves the
 * keystore. a plaintext file loads as no session; [migratePlaintext] encrypts it on the first load
 * instead, for an app that stored its sessions unencrypted before (see [EncryptedSessionStorage])
 */
public fun androidSessionStorage(
    context: Context,
    name: String = "default",
    encrypted: Boolean = true,
    migratePlaintext: Boolean = false,
): SessionStorage {
    val file = sessionFile(context.noBackupFilesDir, name)
    if (!encrypted) return FileSessionStorage(file)
    val key by lazy { androidKeystoreKey("ktproto-session-$name") }
    return EncryptedSessionStorage(file, migratePlaintext) { key }
}

/**
 * update state file `ktproto/<name>.updates` next to the session, for
 * [cn.ellerotta.ktproto.client.UpdatesManager]. it holds the ids and access hashes of the
 * account's channels, so [encrypted] files use aes-256-gcm under their own keystore key
 * `ktproto-updates-<name>`. a plaintext file of an older version loads as no state, so the next
 * start asks telegram for its state, unless [migratePlaintext] is set: then it is encrypted on the
 * first load. a writer of the app's files could otherwise plant a state that hides updates, so
 * only an app that stored plaintext states before should turn it on, and only until its users moved
 */
public fun androidUpdateStateStorage(
    context: Context,
    name: String = "default",
    encrypted: Boolean = true,
    migratePlaintext: Boolean = false,
): UpdateStateStorage {
    val session = sessionFile(context.noBackupFilesDir, name)
    val file = File(session.parentFile, "$name.updates")
    if (!encrypted) return FileUpdateStateStorage(file)
    val key by lazy { androidKeystoreKey("ktproto-updates-$name") }
    return EncryptedUpdateStateStorage(file, migratePlaintext) { key }
}

/**
 * peer cache file `ktproto/<name>.peers` next to the session, for
 * [cn.ellerotta.ktproto.client.PeerCache]. it holds access hashes, usernames and phone numbers of
 * the account's contacts, so [encrypted] files use aes-256-gcm under their own keystore key
 */
public fun androidPeerStorage(context: Context, name: String = "default", encrypted: Boolean = true): PeerStorage {
    val session = sessionFile(context.noBackupFilesDir, name)
    val file = File(session.parentFile, "$name.peers")
    if (!encrypted) return FilePeerStorage(file)
    val key by lazy { androidKeystoreKey("ktproto-peers-$name") }
    return EncryptedPeerStorage(file) { key }
}

/**
 * secret chat directory `ktproto/<name>.secret/` next to the session, one file per chat, for
 * [cn.ellerotta.ktproto.client.secret.SecretChats]. it holds the chats' keys and pending messages,
 * so [encrypted] files use aes-256-gcm under their own keystore key, in the format of
 * [androidSessionStorage]; like the session it is never part of backups
 */
public fun androidSecretChatStorage(context: Context, name: String = "default", encrypted: Boolean = true): SecretChatStorage {
    val session = sessionFile(context.noBackupFilesDir, name)
    val directory = File(session.parentFile, "$name.secret")
    if (!encrypted) return FileSecretChatStorage(directory)
    val key by lazy { androidKeystoreKey("ktproto-secret-$name") }
    return EncryptedSecretChatStorage(directory) { key }
}

/**
 * aes-256-gcm key [alias] in the android keystore, created on first use; backed by strongbox when
 * the device has one, otherwise by the tee. a strongbox that refuses (`StrongBoxUnavailableException`,
 * or on some phones a bare `ProviderException` "Keystore key generation failed") leaves the key to the
 * tee
 */
public fun androidKeystoreKey(alias: String): SecretKey {
    val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
    (store.getKey(alias, null) as? SecretKey)?.let { return it }
    fun generate(strongBox: Boolean): SecretKey {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setIsStrongBoxBacked(strongBox)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }
    return try {
        generate(strongBox = true)
    } catch (_: ProviderException) {
        // StrongBoxUnavailableException is one; a half made entry would stand in the tee key's way
        runCatching { store.deleteEntry(alias) }
        generate(strongBox = false)
    }
}

private const val KEYSTORE = "AndroidKeyStore"

/** a [ClientConfig] with device model, os version, app version and language taken from the device */
public fun androidClientConfig(
    context: Context,
    apiId: Int,
    apiHash: String,
    testMode: Boolean = false,
    sessionName: String = "default",
): ClientConfig {
    val versionName = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    } catch (_: Exception) {
        null
    }
    val language = Locale.getDefault().language.ifEmpty { "en" }
    return ClientConfig(
        apiId = apiId,
        apiHash = apiHash,
        testMode = testMode,
        storage = androidSessionStorage(context, sessionName),
        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}",
        systemVersion = "Android ${Build.VERSION.RELEASE}",
        appVersion = versionName ?: "unknown",
        systemLangCode = language,
        langCode = language,
    )
}
