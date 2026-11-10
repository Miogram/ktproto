package cn.ellerotta.ktproto.secret

import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaContact
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaDocument
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaGeoPoint
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaPhoto
import cn.ellerotta.ktproto.secret.types.DecryptedMessageMediaVenue
import cn.ellerotta.ktproto.secret.types.DocumentAttributeAudio
import cn.ellerotta.ktproto.secret.types.DocumentAttributeFilename
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** what a secret chat message carries besides its text never reaches `toString`: the server never sees it, a log must not either */
class SecretHiddenFieldsTest {
    private val bytes = byteArrayOf(0x51, 0x52, 0x53, 0x54)

    @Test
    fun captionsNamesPlacesThumbnailsAndFileNamesAreHidden() {
        val photo = DecryptedMessageMediaPhoto(bytes, 90, 90, 800, 600, 1000, bytes, bytes, "our flat").toString()
        assertEquals(
            "DecryptedMessageMediaPhoto(thumb=<hidden>, thumbW=90, thumbH=90, w=800, h=600, size=1000, key=<hidden>, iv=<hidden>, caption=<hidden>)",
            photo,
        )
        val document = DecryptedMessageMediaDocument(
            bytes, 90, 90, "audio/ogg", 1000, bytes, bytes,
            listOf(DocumentAttributeFilename("diagnosis.pdf"), DocumentAttributeAudio(duration = 3, title = "a song", performer = "a band", waveform = bytes)),
            "for you",
        ).toString()
        val contact = DecryptedMessageMediaContact("79991234567", "Ann", "Smith", 7).toString()
        assertEquals("DecryptedMessageMediaContact(phoneNumber=+7999 *** ** 67, firstName=<hidden>, lastName=<hidden>, userId=7)", contact)
        val point = DecryptedMessageMediaGeoPoint(52.3731, 4.8922).toString()
        assertEquals("DecryptedMessageMediaGeoPoint(lat=<hidden>, long=<hidden>)", point)
        val venue = DecryptedMessageMediaVenue(52.3731, 4.8922, "the bar", "main street 1", "foursquare", "4b5a").toString()
        assertEquals(
            "DecryptedMessageMediaVenue(lat=<hidden>, long=<hidden>, title=<hidden>, address=<hidden>, provider=foursquare, venueId=<hidden>)",
            venue,
        )
        val secrets = listOf("our flat", "diagnosis", "a song", "a band", "for you", "Ann", "Smith", "52.37", "4.89", "the bar", "main street", "4b5a", "51525354")
        for (text in listOf(photo, document, contact, point, venue)) {
            for (secret in secrets) assertFalse(secret in text, text)
        }
    }
}
