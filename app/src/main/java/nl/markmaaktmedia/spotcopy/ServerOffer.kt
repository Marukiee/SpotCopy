package nl.markmaaktmedia.spotcopy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject

/**
 * The Navidrome address a PixelPlayer phone offers in its hello (SERVER-IN-HELLO.md, Mark 2026-12-10: fill it in once for
 * every app). Only over paired Bluetooth, only while this app has no server, and nothing is kept until you tap Use and
 * then log in with the password you type yourself. Never a password, token or login in the address: such an offer is
 * thrown away whole.
 */
data class ServerOffer(val phone: String, val url: String, val user: String, val home: String?, val cover: String?) {
    companion object {
        /** What a phone offered last, while it lasts (never saved). */
        var now by mutableStateOf<ServerOffer?>(null)

        /** After Use, for the login page: the address and user in its fields, home and cover once the login works. */
        var chosen by mutableStateOf<ServerOffer?>(null)

        /** The offer in a hello, or null when there is none or it isn't clean (as the Mac checks it). */
        fun from(hello: JSONObject, phone: String): ServerOffer? {
            val s = hello.optJSONObject("server") ?: return null
            val url = address(s.optString("url")) ?: return null
            val user = s.optString("user").trim().takeIf { it.isNotEmpty() && it.length <= 100 && it.none(Char::isISOControl) } ?: return null
            val home = s.optString("home").takeIf { it.isNotBlank() }?.let(::address)
            // Covers for the Sonos app only work over https; one over http is left out.
            val cover = s.optString("cover").takeIf { it.isNotBlank() }?.let(::address)?.takeIf { it.startsWith("https://") }
            return ServerOffer(phone.take(60), url, user, home, cover)
        }

        /** An http or https address without a login, query, fragment, spaces or control characters, at most 300 long. */
        internal fun address(raw: String): String? {
            val a = raw.trim()
            if (a.isEmpty() || a.length > 300) return null
            if (!(a.startsWith("http://", ignoreCase = true) || a.startsWith("https://", ignoreCase = true))) return null
            if (a.any { it == '@' || it == '?' || it == '#' || it.isWhitespace() || it.isISOControl() }) return null
            if (a.substringAfter("://").substringBefore('/').isEmpty()) return null
            return a.trimEnd('/')
        }

        /** Use: the login page opens with this address and user; nothing is kept yet. */
        fun use(o: ServerOffer) { chosen = o; now = null }

        /** The login worked: home and cover from the phone go in, where you hadn't set your own. */
        fun loggedIn() {
            val o = chosen ?: return
            chosen = null
            // Only for the server it offered: logged in somewhere else, its home and cover don't belong there.
            if (Navidrome.server?.trimEnd('/')?.lowercase() != o.url.lowercase()) return
            if (Prefs.sonosHome.isBlank()) o.home?.let(Prefs::changeSonosHome)
            if (Prefs.sonosCover.isBlank()) o.cover?.let(Prefs::changeSonosCover)
        }
    }
}
