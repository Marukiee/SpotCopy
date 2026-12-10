package nl.markmaaktmedia.spotcopy

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Which Navidrome address the speakers get, the same as the Mac app (SonosAddresses there) and PixelPlayer. The phone
 * may log in over an address the speakers can't reach (Tailscale): the home address moves the streams onto one they can.
 * The Sonos app only shows covers over https (Mark, 2026-12-10: no covers in the Sonos app): covers go to the cover
 * address, or to the login address when that is https already. Plain Kotlin, tested on the computer.
 */
object SonosAddresses {
    /** [login]: the address the app logged in with; [home] and [cover] as typed in Settings (empty when not set). */
    data class Settings(val login: String?, val home: String = "", val cover: String = "")

    /** Cleans up a typed address: adds http:// (home servers rarely have https), drops the trailing slash. */
    fun normalize(input: String?): String? {
        val raw = input?.trim().orEmpty()
        var scheme = "http"
        var rest = raw
        Regex("^(https?)://", RegexOption.IGNORE_CASE).find(raw)?.let { scheme = it.groupValues[1].lowercase(); rest = raw.substring(it.range.last + 1) }
        rest = rest.trimEnd('/')
        if (rest.isEmpty() || "://" in rest || rest.startsWith(":")) return null
        val url = "$scheme://$rest".toHttpUrlOrNull() ?: return null
        return url.toString().trimEnd('/')
    }

    /** Like [normalize], but assumes https and refuses http: the Sonos app shows no covers over http. */
    fun normalizeCover(input: String?): String? {
        val raw = input?.trim().orEmpty()
        val url = normalize(if ("://" in raw) raw else "https://$raw") ?: return null
        return url.takeIf { it.startsWith("https://") }
    }

    /** The login address as a cover address, when it is https and not Tailscale. */
    fun suggestCoverAddress(login: String?): String? {
        val url = login?.trim()?.toHttpUrlOrNull() ?: return null
        if (url.scheme != "https" || isTailscaleHost(url.host)) return null
        return normalizeCover(login)
    }

    /** Swaps [loginBase] at the start of [url] for [homeBase]; other URLs stay as they are. */
    fun rebase(url: String, loginBase: String, homeBase: String): String =
        if (url.startsWith("$loginBase/")) homeBase + url.removePrefix(loginBase) else url

    fun isTailscaleHost(host: String): Boolean {
        if (host.lowercase().endsWith(".ts.net")) return true
        val parts = host.split(".").map { it.toIntOrNull() }
        // 100.64.0.0/10 is the carrier-grade NAT range Tailscale hands out.
        return parts.size == 4 && parts.all { it != null } && parts[0] == 100 && parts[1]!! in 64..127
    }

    fun loginBase(s: Settings): String? {
        val login = s.login?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return normalize(login) ?: login.trimEnd('/')
    }

    fun homeBase(s: Settings): String? = normalize(s.home)

    /** The cover address: as set in Settings, else the login address when it is https. */
    fun coverBase(s: Settings): String? = normalizeCover(s.cover) ?: suggestCoverAddress(s.login)

    /** The Navidrome address the speakers will use. */
    fun speakerBase(s: Settings): String? = homeBase(s) ?: loginBase(s)

    /** Moves a URL built for the app (maybe over Tailscale) onto the address the speakers can reach. */
    fun streamForSonos(url: String, s: Settings): String = homeBase(s)?.let { rebase(url, s, it) } ?: url

    /** Covers go through their own https address when there is one, else they follow the stream URLs. */
    fun coverForSonos(url: String, s: Settings): String = coverBase(s)?.let { rebase(url, s, it) } ?: streamForSonos(url, s)

    private fun rebase(url: String, s: Settings, onto: String): String {
        val login = loginBase(s) ?: return url
        val moved = rebase(url, login, onto)
        if (moved != url) return moved
        // A URL built from the address exactly as typed (other case, trailing slash) still counts as the login address.
        val raw = s.login?.trim()?.trimEnd('/') ?: return url
        return if (raw == login) url else rebase(url, raw, onto)
    }
}
