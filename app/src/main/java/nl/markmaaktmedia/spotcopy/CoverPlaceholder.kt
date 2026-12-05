package nl.markmaaktmedia.spotcopy

import okhttp3.Interceptor
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/**
 * Navidrome's own placeholder (a record with "navidrome" on the label) instead of a cover: a song or album without any
 * cover then shows the plain grey square, not the record (Mark, 2026-12-05, as on the Mac). The placeholder is always a
 * WebP of 1024 x 1024, whatever size was asked; a real cover comes back at the size asked.
 */
object CoverPlaceholder : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)
        if (!response.isSuccessful || !request.url.encodedPath.substringAfterLast('/').startsWith("getCoverArt")) return response
        val asked = request.url.queryParameter("size")?.toIntOrNull()
        if (!isPlaceholder(response.peekBody(64).bytes(), asked)) return response
        response.close()
        return response.newBuilder().code(404).message("Navidrome placeholder").body(ByteArray(0).toResponseBody(null)).build()
    }

    /** Whether these first bytes of an image are Navidrome's placeholder: a WebP of 1024 x 1024 when another size was asked. */
    fun isPlaceholder(head: ByteArray, asked: Int?): Boolean {
        if (asked == 1024) return false
        return webpSize(head) == (1024 to 1024)
    }

    /** Width and height of a WebP from its first 30 bytes, or null when it isn't one. */
    fun webpSize(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 30 || String(b, 0, 4, Charsets.US_ASCII) != "RIFF" || String(b, 8, 4, Charsets.US_ASCII) != "WEBP") return null
        fun u(i: Int) = b[i].toInt() and 0xFF
        return when (String(b, 12, 4, Charsets.US_ASCII)) {
            "VP8 " -> ((u(26) or (u(27) shl 8)) and 0x3FFF) to ((u(28) or (u(29) shl 8)) and 0x3FFF)
            "VP8L" -> {
                val bits = u(21) or (u(22) shl 8) or (u(23) shl 16) or (u(24) shl 24)
                ((bits and 0x3FFF) + 1) to (((bits ushr 14) and 0x3FFF) + 1)
            }
            "VP8X" -> ((u(24) or (u(25) shl 8) or (u(26) shl 16)) + 1) to ((u(27) or (u(28) shl 8) or (u(29) shl 16)) + 1)
            else -> null
        }
    }
}
