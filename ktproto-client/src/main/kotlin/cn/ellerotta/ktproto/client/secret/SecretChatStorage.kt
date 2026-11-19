package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.client.AtomicFile
import cn.ellerotta.ktproto.client.GcmEnvelope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey

/**
 * persists the state of every secret chat of one account: keys, sequence numbers, layer, ttl,
 * sent messages the other side may ask for again and the re-keying in progress. the bytes are
 * opaque and hold key material, so a custom implementation must keep them encrypted at rest.
 * implementations must be safe to call from any thread
 */
public interface SecretChatStorage {
    /** every stored chat by id; throws if a stored chat cannot be read now but may be later (a busy key store), never leaves it out */
    public suspend fun load(): Map<Int, ByteArray>

    /** stores the state of chat [chatId], replacing the previous one */
    public suspend fun save(chatId: Int, state: ByteArray)

    /** removes chat [chatId] */
    public suspend fun delete(chatId: Int)

    /** removes every chat, e.g. after a log out */
    public suspend fun clear()
}

/** keeps secret chats in memory only: they end with the process */
public class InMemorySecretChatStorage : SecretChatStorage {
    private val chats = ConcurrentHashMap<Int, ByteArray>()

    override suspend fun load(): Map<Int, ByteArray> = chats.toMap()

    override suspend fun save(chatId: Int, state: ByteArray) {
        chats[chatId] = state
    }

    override suspend fun delete(chatId: Int) {
        chats.remove(chatId)
    }

    override suspend fun clear() {
        chats.clear()
    }
}

/**
 * stores each chat as `<chat id>.chat` in [directory], written atomically, in plaintext: anyone
 * who can read the files can read the chats. for tests and desktop tools; apps use
 * [EncryptedSecretChatStorage]
 */
public class FileSecretChatStorage(private val directory: File) : SecretChatStorage {
    private val files = ConcurrentHashMap<Int, AtomicFile>()

    private fun file(chatId: Int) = files.getOrPut(chatId) { AtomicFile(chatFile(directory, chatId)) }

    override suspend fun load(): Map<Int, ByteArray> = withContext(Dispatchers.IO) {
        chatIds(directory).mapNotNull { id -> file(id).read()?.let { id to it } }.toMap()
    }

    override suspend fun save(chatId: Int, state: ByteArray): Unit = file(chatId).write(state)

    override suspend fun delete(chatId: Int): Unit = file(chatId).delete()

    override suspend fun clear() {
        chatIds(directory).forEach { delete(it) }
    }
}

/**
 * stores each chat as `<chat id>.chat` in [directory] encrypted with aes-256-gcm in the format of
 * [cn.ellerotta.ktproto.client.EncryptedSessionStorage]: `KTPE`, the format version, the file's
 * own key wrapped by [key] (for example a non-exportable android keystore key), the iv and the
 * ciphertext, with the file name authenticated so one chat's file does not open as another's. a
 * file that can never decrypt is skipped; any other failure of the key is thrown from [load], so a
 * chat is not missing while the key store is busy
 */
public class EncryptedSecretChatStorage(private val directory: File, private val key: () -> SecretKey) : SecretChatStorage {
    private class Entry(val file: AtomicFile, val envelope: GcmEnvelope)

    private val entries = ConcurrentHashMap<Int, Entry>()

    private fun entry(chatId: Int) = entries.getOrPut(chatId) {
        val file = chatFile(directory, chatId)
        Entry(AtomicFile(file), GcmEnvelope(file.name, key))
    }

    override suspend fun load(): Map<Int, ByteArray> = withContext(Dispatchers.IO) {
        chatIds(directory).mapNotNull { id ->
            val entry = entry(id)
            val bytes = entry.file.read() ?: return@mapNotNull null
            val plain = entry.envelope.openReadable(bytes) ?: return@mapNotNull null
            if (!entry.envelope.isCurrent(bytes)) entry.file.write(entry.envelope.seal(plain))
            id to plain
        }.toMap()
    }

    override suspend fun save(chatId: Int, state: ByteArray) {
        val entry = entry(chatId)
        entry.file.write(entry.envelope.seal(state))
    }

    override suspend fun delete(chatId: Int): Unit = entry(chatId).file.delete()

    override suspend fun clear() {
        chatIds(directory).forEach { delete(it) }
    }
}

private const val CHAT_SUFFIX = ".chat"

private fun chatFile(directory: File, chatId: Int) = File(directory, "$chatId$CHAT_SUFFIX")

private fun chatIds(directory: File): List<Int> =
    directory.listFiles().orEmpty().mapNotNull { it.name.removeSuffix(CHAT_SUFFIX).takeIf { _ -> it.name.endsWith(CHAT_SUFFIX) }?.toIntOrNull() }
