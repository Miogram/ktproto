package cn.ellerotta.ktproto.secret

import cn.ellerotta.ktproto.secret.types.DecryptedMessage
import cn.ellerotta.ktproto.secret.types.DecryptedMessageActionNotifyLayer
import cn.ellerotta.ktproto.secret.types.DecryptedMessageLayer
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument
import cn.ellerotta.ktproto.secret.types.DecryptedMessageService
import cn.ellerotta.ktproto.secret.types.MessageEntityBold
import cn.ellerotta.ktproto.secret.types.SendMessageTypingAction
import cn.ellerotta.ktproto.secret.types.TypeDecryptedMessage
import cn.ellerotta.ktproto.tl.decode
import cn.ellerotta.ktproto.tl.toByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/** the end-to-end schema of https://core.telegram.org/schema/end-to-end, flattened to its newest layer */
class SecretSchemaTest {
    private fun hex(s: String) = s.replace(" ", "").hexToByteArray()

    @Test
    fun layerIsTheNewestSecretChatLayer() {
        assertEquals(144, LAYER)
    }

    @Test
    fun notifyLayerHasTheDocumentedBytes() {
        // decryptedMessageActionNotifyLayer#f3048883 layer:int
        assertContentEquals(hex("83 88 04 f3 90 00 00 00"), DecryptedMessageActionNotifyLayer(144).toByteArray())
    }

    @Test
    fun messageLayerWrapsTheNewestMessageConstructor() {
        val message = DecryptedMessage(silent = true, randomId = 0x0102030405060708, ttl = 0, message = "hi", entities = listOf(MessageEntityBold(0, 2)))
        val layer = DecryptedMessageLayer(ByteArray(15) { 7 }, LAYER, 2, 1, message)
        val bytes = layer.toByteArray()
        // decryptedMessageLayer#1be31789, then random_bytes as tl bytes: length 15 plus 15 bytes
        assertContentEquals(hex("89 17 e3 1b 0f"), bytes.copyOf(5))
        // decryptedMessage#91cc4674 follows the four ints: flags 5 (silent) and 7 (entities)
        assertContentEquals(hex("74 46 cc 91 a0 00 00 00 08 07 06 05 04 03 02 01"), bytes.copyOfRange(32, 48))
        assertEquals(layer, DecryptedMessageLayer.decode(bytes))
    }

    @Test
    fun oldServiceMessagesStillDecode() {
        val service = DecryptedMessageService(5, cn.ellerotta.ktproto.secret.types.DecryptedMessageActionTyping(SendMessageTypingAction))
        assertIs<DecryptedMessageService>(TypeDecryptedMessage.decode(service.toByteArray()))
    }

    @Test
    fun fileKeysNeverReachToString() {
        val media = DecryptedMessageMediaDocument(ByteArray(0), 0, 0, "image/png", 10, ByteArray(32) { 1 }, ByteArray(32) { 2 }, emptyList(), "")
        val text = media.toString()
        assertFalse("1, 1" in text || "[1" in text, text)
        assertEquals(true, "key=<hidden>" in text && "iv=<hidden>" in text, text)
    }
}
