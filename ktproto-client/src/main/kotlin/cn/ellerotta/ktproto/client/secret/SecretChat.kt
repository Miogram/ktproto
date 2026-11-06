package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.api.types.TypeEncryptedFile
import cn.ellerotta.ktproto.secret.types.DecryptedMessage
import cn.ellerotta.ktproto.secret.types.TypeSendMessageAction

/** where a secret chat is in its life, see https://core.telegram.org/api/end-to-end */
public enum class SecretChatState {
    /** this client asked for the chat and waits for the other user to accept */
    Waiting,

    /** the other user asked for the chat: [SecretChats.accept] or [SecretChats.decline] it */
    Requested,

    /** the key is exchanged, messages go both ways */
    Ready,

    /** closed by either side or aborted after a failed check; it never opens again */
    Discarded,
}

/**
 * a secret chat as the app shows it
 *
 * @property isCreator this client asked for the chat (the `admin_id` of the server's constructors)
 * @property date when the chat was created, unix seconds
 * @property layer the layer messages are sent with: the lower of ktproto's and the peer's, at least 73
 * @property peerLayer the newest layer the other client announced
 * @property ttlSeconds self-destruct time of new messages, 0 for none
 * @property keyFingerprint 64-bit fingerprint of the key in use, 0 before the chat is ready
 * @property keyVisualization the 36 bytes clients draw to compare keys (16 of sha1 of the original
 *   key and 20 of its sha256), empty before the chat is ready; it stays the same after re-keying,
 *   see https://core.telegram.org/api/end-to-end/pfs#key-visualization
 * @property historyDeleted the chat was discarded with its history deleted
 */
public class SecretChat(
    public val id: Int,
    public val accessHash: Long,
    public val peerUserId: Long,
    public val isCreator: Boolean,
    public val state: SecretChatState,
    public val date: Int,
    public val layer: Int,
    public val peerLayer: Int,
    public val ttlSeconds: Int,
    public val keyFingerprint: Long,
    public val keyVisualization: ByteArray,
    public val historyDeleted: Boolean,
) {
    override fun equals(other: Any?): Boolean = other is SecretChat && id == other.id && accessHash == other.accessHash &&
        peerUserId == other.peerUserId && isCreator == other.isCreator && state == other.state && date == other.date &&
        layer == other.layer && peerLayer == other.peerLayer && ttlSeconds == other.ttlSeconds &&
        keyFingerprint == other.keyFingerprint && keyVisualization.contentEquals(other.keyVisualization) &&
        historyDeleted == other.historyDeleted

    override fun hashCode(): Int = 31 * (31 * id + state.hashCode()) + keyFingerprint.hashCode()

    override fun toString(): String =
        "SecretChat(id=$id, peerUserId=$peerUserId, isCreator=$isCreator, state=$state, layer=$layer, ttlSeconds=$ttlSeconds)"
}

/**
 * a message this client sent: [message] as the other side decrypts it, with the server's [date]
 * and, for files, the stored [file]; [date] is 0 while it waits to be sent again
 */
public class SentSecretMessage(
    public val chatId: Int,
    public val randomId: Long,
    public val date: Int,
    public val message: DecryptedMessage,
    public val file: TypeEncryptedFile?,
)

/** what [SecretChats] reports, in the order things happened in a chat */
public sealed interface SecretChatEvent {
    /** the chat the event belongs to */
    public val chatId: Int

    /** a chat appeared or changed: requested, accepted, ready, new layer or ttl, discarded */
    public class ChatChanged(public val chat: SecretChat) : SecretChatEvent {
        override val chatId: Int get() = chat.id

        override fun toString(): String = "ChatChanged($chat)"
    }

    /**
     * a message from the other side, older layers' constructors already turned into
     * [DecryptedMessage]; a media message with a file carries it in [file], to download with
     * [downloadSecretFile] and the key and iv of [DecryptedMessage.media] (see [secretFileKey])
     */
    public class NewMessage(
        override val chatId: Int,
        public val randomId: Long,
        public val date: Int,
        public val message: DecryptedMessage,
        public val file: TypeEncryptedFile?,
    ) : SecretChatEvent {
        override fun toString(): String = "NewMessage(chatId=$chatId, randomId=$randomId, date=$date)"
    }

    /** the other side deleted these messages (`decryptedMessageActionDeleteMessages`) */
    public class MessagesDeleted(override val chatId: Int, public val randomIds: List<Long>) : SecretChatEvent

    /** the other side cleared the history (`decryptedMessageActionFlushHistory`) */
    public class HistoryCleared(override val chatId: Int) : SecretChatEvent

    /** the other side set the self-destruct time of new messages, 0 for none */
    public class TtlChanged(override val chatId: Int, public val ttlSeconds: Int) : SecretChatEvent

    /**
     * the other side opened these messages (`decryptedMessageActionReadMessages`), which starts
     * their self-destruct timers
     */
    public class MessagesRead(override val chatId: Int, public val randomIds: List<Long>) : SecretChatEvent

    /** the other side read this client's messages sent up to [maxDate] (`updateEncryptedMessagesRead`) */
    public class HistoryRead(override val chatId: Int, public val maxDate: Int) : SecretChatEvent

    /**
     * the other side is typing: [action] from `decryptedMessageActionTyping`, null for the
     * server's `updateEncryptedChatTyping`; it lasts about 6 seconds unless repeated
     */
    public class Typing(override val chatId: Int, public val action: TypeSendMessageAction?) : SecretChatEvent

    /** the other side took a screenshot of these messages */
    public class ScreenshotTaken(override val chatId: Int, public val randomIds: List<Long>) : SecretChatEvent

    /** the chat was closed by either side or aborted after a failed check */
    public class ChatDiscarded(override val chatId: Int, public val historyDeleted: Boolean) : SecretChatEvent
}
