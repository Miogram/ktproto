package cn.ellerotta.ktproto.client.secret

import cn.ellerotta.ktproto.secret.LAYER
import cn.ellerotta.ktproto.tl.TlDecodeException
import cn.ellerotta.ktproto.tl.TlReader
import cn.ellerotta.ktproto.tl.TlWriter

/** a sent message kept until the other side confirms it, so a `decryptedMessageActionResend` can be answered */
internal class Outgoing(
    /** raw out_seq_no */
    val seq: Int,
    val randomId: Long,
    /** the serialized `decryptedMessageLayer`, encrypted again with the key in use whenever it is sent */
    var payload: ByteArray,
    var service: Boolean,
    val silent: Boolean,
    /** serialized `InputEncryptedFile` to send with it, empty for none */
    var file: ByteArray,
    var sent: Boolean,
    /** a protocol reply made while handling the other side's messages (layer, resend request, re-keying) */
    val reply: Boolean = false,
) {
    /**
     * [payload] encrypted with the key in use when it took its place in the sequence, for its first
     * send only (a commit of a re-keying is the last message under the old key); not stored, a
     * retry or a resend encrypts again with the key then in use
     */
    var encrypted: ByteArray? = null
}

/** a message received in order or ahead of a gap, decrypted, kept until the app took it and the messages before it came */
internal class Held(
    /** raw out_seq_no of the other side */
    val seq: Int,
    val randomId: Long,
    val date: Int,
    /** the serialized `decryptedMessageLayer` */
    val payload: ByteArray,
    /** serialized `EncryptedFile`, empty for none */
    val file: ByteArray,
)

/** an encrypted message for a chat this side asked for that came before the chat was ready, as in a difference */
internal class Early(
    val date: Int,
    /** the encrypted message as received */
    val bytes: ByteArray,
    /** serialized `EncryptedFile`, empty for none */
    val file: ByteArray,
)

/** a re-keying in progress, see https://core.telegram.org/api/end-to-end/pfs */
internal class Rekey(
    val exchangeId: Long,
    /** [REQUESTED]: this side sent `requestKey`; [ACCEPTED]: this side sent `acceptKey` */
    val stage: Int,
    /** the private exponent while [REQUESTED], empty otherwise */
    val exponent: ByteArray,
    /** the new key once known, empty otherwise */
    val key: ByteArray,
    val fingerprint: Long,
) {
    companion object {
        const val REQUESTED = 1
        const val ACCEPTED = 2
    }
}

/** the whole state of one secret chat, what [SecretChatStorage] keeps */
internal class SecretChatRecord(
    val id: Int,
    var accessHash: Long,
    val peerUserId: Long,
    val creator: Boolean,
    var state: SecretChatState,
    val date: Int,
    var historyDeleted: Boolean = false,
    /** `g` and `p` the chat's keys come from, for re-keying */
    var g: Int = 0,
    var prime: ByteArray = ByteArray(0),
    /** the private exponent while [SecretChatState.Waiting] */
    var exponent: ByteArray = ByteArray(0),
    /** the other side's `g_a` while [SecretChatState.Requested] */
    var gA: ByteArray = ByteArray(0),
    var key: ByteArray = ByteArray(0),
    var fingerprint: Long = 0,
    /** the key before the last re-keying, until no message can need it any more */
    var oldKey: ByteArray = ByteArray(0),
    var oldFingerprint: Long = 0,
    var visualization: ByteArray = ByteArray(0),
    /** messages encrypted or decrypted with [key] */
    var keyUses: Int = 0,
    /** when [key] came into use, unix seconds */
    var keySince: Long = 0,
    var peerLayer: Int = INITIAL_PEER_LAYER,
    var ttl: Int = 0,
    /** raw sequence numbers: messages sent, messages received in order, the other side's last in_seq_no */
    var outSeq: Int = 0,
    var inSeq: Int = 0,
    var peerInSeq: Int = 0,
    /** raw out_seq_no from which the last resend was asked, -1 for none */
    var resendFrom: Int = -1,
    val outgoing: MutableList<Outgoing> = mutableListOf(),
    val held: MutableList<Held> = mutableListOf(),
    var rekey: Rekey? = null,
    /** discarded here, the server not told yet: [SecretChats] tells it on start and flush */
    var discardPending: Boolean = false,
    /** messages that came before `updateEncryption` made the chat ready, decrypted once it is */
    val early: MutableList<Early> = mutableListOf(),
) {
    /** the layer messages are sent with, as tdlib does: the lower of both, at least the first one of mtproto 2.0 */
    val layer: Int get() = maxOf(MIN_LAYER, minOf(LAYER, peerLayer))

    fun toChat(): SecretChat = SecretChat(
        id = id, accessHash = accessHash, peerUserId = peerUserId, isCreator = creator, state = state, date = date,
        layer = layer, peerLayer = peerLayer, ttlSeconds = ttl, keyFingerprint = fingerprint,
        keyVisualization = visualization.copyOf(), historyDeleted = historyDeleted,
    )

    /** forgets every key and message, for a discarded chat */
    fun wipe() {
        listOf(exponent, gA, key, oldKey).forEach { it.fill(0) }
        rekey?.let { it.exponent.fill(0); it.key.fill(0) }
        exponent = ByteArray(0)
        gA = ByteArray(0)
        key = ByteArray(0)
        oldKey = ByteArray(0)
        oldFingerprint = 0
        rekey = null
        outgoing.clear()
        held.clear()
        early.clear()
    }

    /** the stored form; an older [version] only for tests of reading it */
    fun encode(version: Int = VERSION): ByteArray {
        val w = TlWriter()
        w.writeInt(version)
        w.writeInt(id)
        w.writeLong(accessHash)
        w.writeLong(peerUserId)
        w.writeBool(creator)
        w.writeInt(state.ordinal)
        w.writeInt(date)
        w.writeBool(historyDeleted)
        w.writeInt(g)
        w.writeBytes(prime)
        w.writeBytes(exponent)
        w.writeBytes(gA)
        w.writeBytes(key)
        w.writeLong(fingerprint)
        w.writeBytes(oldKey)
        w.writeLong(oldFingerprint)
        w.writeBytes(visualization)
        w.writeInt(keyUses)
        w.writeLong(keySince)
        w.writeInt(peerLayer)
        w.writeInt(ttl)
        w.writeInt(outSeq)
        w.writeInt(inSeq)
        w.writeInt(peerInSeq)
        w.writeInt(resendFrom)
        w.writeBareVector(outgoing) {
            writeInt(it.seq)
            writeLong(it.randomId)
            writeBytes(it.payload)
            writeBool(it.service)
            writeBool(it.silent)
            writeBytes(it.file)
            writeBool(it.sent)
            if (version >= 2) writeBool(it.reply)
        }
        w.writeBareVector(held) {
            writeInt(it.seq)
            writeLong(it.randomId)
            writeInt(it.date)
            writeBytes(it.payload)
            writeBytes(it.file)
        }
        val rekey = rekey
        w.writeBool(rekey != null)
        if (rekey != null) {
            w.writeLong(rekey.exchangeId)
            w.writeInt(rekey.stage)
            w.writeBytes(rekey.exponent)
            w.writeBytes(rekey.key)
            w.writeLong(rekey.fingerprint)
        }
        if (version >= 3) w.writeBool(discardPending)
        if (version >= 4) {
            w.writeBareVector(early) {
                writeInt(it.date)
                writeBytes(it.bytes)
                writeBytes(it.file)
            }
        }
        return w.toByteArray()
    }

    companion object {
        /** 2: [Outgoing.reply]; 3: [discardPending]; 4: [early] */
        const val VERSION = 4

        /** the peer's layer until it says otherwise, https://core.telegram.org/api/end-to-end#updating-to-new-layers */
        const val INITIAL_PEER_LAYER = 46

        /** the first layer of mtproto 2.0, the only encryption ktproto speaks */
        const val MIN_LAYER = 73

        fun decode(bytes: ByteArray): SecretChatRecord {
            val r = TlReader(bytes)
            val version = r.readInt()
            if (version !in 1..VERSION) throw TlDecodeException("unsupported secret chat version")
            val record = SecretChatRecord(
                id = r.readInt(),
                accessHash = r.readLong(),
                peerUserId = r.readLong(),
                creator = r.readBool(),
                state = SecretChatState.entries.getOrNull(r.readInt()) ?: throw TlDecodeException("unknown secret chat state"),
                date = r.readInt(),
                historyDeleted = r.readBool(),
                g = r.readInt(),
                prime = r.readBytes(),
                exponent = r.readBytes(),
                gA = r.readBytes(),
                key = r.readBytes(),
                fingerprint = r.readLong(),
                oldKey = r.readBytes(),
                oldFingerprint = r.readLong(),
                visualization = r.readBytes(),
                keyUses = r.readInt(),
                keySince = r.readLong(),
                peerLayer = r.readInt(),
                ttl = r.readInt(),
                outSeq = r.readInt(),
                inSeq = r.readInt(),
                peerInSeq = r.readInt(),
                resendFrom = r.readInt(),
            )
            record.outgoing += r.readBareVector { Outgoing(readInt(), readLong(), readBytes(), readBool(), readBool(), readBytes(), readBool(), version >= 2 && readBool()) }
            record.held += r.readBareVector { Held(readInt(), readLong(), readInt(), readBytes(), readBytes()) }
            if (r.readBool()) record.rekey = Rekey(r.readLong(), r.readInt(), r.readBytes(), r.readBytes(), r.readLong())
            if (version >= 3) record.discardPending = r.readBool()
            if (version >= 4) record.early += r.readBareVector { Early(readInt(), readBytes(), readBytes()) }
            return record
        }
    }
}
