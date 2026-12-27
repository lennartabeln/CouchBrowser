package de.couchbrowser.tv

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DataUrlTest {

    @Test
    fun decodesBase64JavascriptResource() {
        val decoded = DataUrl.decode("data:application/javascript;base64,Y29uc29sZS5sb2coMSk7")
        val payload = requireNotNull(decoded)
        assertEquals("application/javascript", payload.mimeType)
        assertEquals("utf-8", payload.charset)
        assertEquals("console.log(1);", payload.bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun decodesPercentEncodedResourceAndPreservesPlus() {
        val payload = requireNotNull(
            DataUrl.decode("data:text/plain;charset=iso-8859-1,a+b%20c%21")
        )
        assertEquals("text/plain", payload.mimeType)
        assertEquals("iso-8859-1", payload.charset)
        assertEquals("a+b c!", payload.bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun binaryResourceHasNoDefaultCharset() {
        val payload = requireNotNull(DataUrl.decode("data:image/gif;base64,R0lGODlh"))
        assertEquals("image/gif", payload.mimeType)
        assertNull(payload.charset)
        assertArrayEquals(byteArrayOf(0x47, 0x49, 0x46, 0x38, 0x39, 0x61), payload.bytes)
    }

    @Test
    fun rejectsMalformedDataUrls() {
        assertNull(DataUrl.decode("https://example.com/"))
        assertNull(DataUrl.decode("data:application/javascript"))
        assertNull(DataUrl.decode("data:application/javascript;base64,***"))
    }
}
