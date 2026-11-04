package cn.ellerotta.ktproto.tl

import kotlin.test.Test
import kotlin.test.assertEquals

/** the string forms generated `toString` uses: byte previews, hidden secrets, masked phones */
class TlFormatTest {
    @Test
    fun bytesShowTheirSizeAndFirstBytes() {
        assertEquals("[2 bytes 0aff]", tlBytesToString(byteArrayOf(10, -1)))
        assertEquals("null", tlBytesToString(null))
    }

    @Test
    fun secretsAreHiddenAbsentOnesStayNull() {
        assertEquals("<hidden>", tlHidden("c0ffee"))
        assertEquals("<hidden>", tlHidden(byteArrayOf(1)))
        assertEquals("null", tlHidden(null))
    }

    @Test
    fun phonesKeepTheirFirstAndLastDigits() {
        assertEquals("+7999 *** ** 67", tlMaskPhone("79991234567"))
        assertEquals("+7999 *** ** 67", tlMaskPhone("+7 999 123-45-67"))
        assertEquals("+999 *** ** 42", tlMaskPhone("9996614242"))
        assertEquals("+4479 *** *** 21", tlMaskPhone("447911123421"))
        assertEquals("+1 *** * 67", tlMaskPhone("1234567"))
        assertEquals("*****", tlMaskPhone("42777"))
        assertEquals("", tlMaskPhone(""))
        assertEquals("null", tlMaskPhone(null))
    }
}
