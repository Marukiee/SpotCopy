package nl.markmaaktmedia.spotcopy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Navidrome's placeholder record told apart from a real cover by the first bytes of the image. */
class CoverPlaceholderTest {
    private fun riff(kind: String, body: ByteArray): ByteArray =
        "RIFF".toByteArray() + ByteArray(4) + "WEBP".toByteArray() + kind.toByteArray() + ByteArray(4) + body + ByteArray(8)

    /** Lossy: frame tag, start code, then 14 bits of width and of height. */
    private fun lossy(w: Int, h: Int) = riff("VP8 ", byteArrayOf(0, 0, 0, 0x9d.toByte(), 0x01, 0x2a, (w and 0xFF).toByte(), (w shr 8).toByte(), (h and 0xFF).toByte(), (h shr 8).toByte()))

    /** Lossless: signature, then width - 1 and height - 1 in 14 bits each. */
    private fun lossless(w: Int, h: Int): ByteArray {
        val bits = (w - 1) or ((h - 1) shl 14)
        return riff("VP8L", byteArrayOf(0x2f, (bits and 0xFF).toByte(), (bits shr 8 and 0xFF).toByte(), (bits shr 16 and 0xFF).toByte(), (bits shr 24 and 0xFF).toByte()))
    }

    /** Extended: flags, three reserved bytes, then width - 1 and height - 1 in 24 bits each. */
    private fun extended(w: Int, h: Int) = riff("VP8X", byteArrayOf(0, 0, 0, 0, ((w - 1) and 0xFF).toByte(), ((w - 1) shr 8).toByte(), 0, ((h - 1) and 0xFF).toByte(), ((h - 1) shr 8).toByte(), 0))

    @Test fun webpSizesInEachKind() {
        assertEquals(1024 to 1024, CoverPlaceholder.webpSize(lossy(1024, 1024)))
        assertEquals(600 to 600, CoverPlaceholder.webpSize(lossless(600, 600)))
        assertEquals(1024 to 768, CoverPlaceholder.webpSize(extended(1024, 768)))
    }

    @Test fun theRecordIsAWebpOf1024WhenAnotherSizeWasAsked() {
        assertTrue(CoverPlaceholder.isPlaceholder(lossy(1024, 1024), 600))
        assertTrue(CoverPlaceholder.isPlaceholder(extended(1024, 1024), null))
        // Asked for 1024, or another size: a real cover.
        assertFalse(CoverPlaceholder.isPlaceholder(lossy(1024, 1024), 1024))
        assertFalse(CoverPlaceholder.isPlaceholder(lossless(600, 600), 600))
        // A JPEG is never the record.
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + ByteArray(40)
        assertFalse(CoverPlaceholder.isPlaceholder(jpeg, 600))
        assertNull(CoverPlaceholder.webpSize(jpeg))
    }
}
