package nl.markmaaktmedia.spotcopy

/**
 * What a Sonos group plays when it isn't SpotCopy from this phone: another app, the Sonos app, Spotify, the radio or the
 * TV (Mark, 2026-12-02, as on the Mac). Read from the group's lead with GetTransportInfo, GetPositionInfo and GetMediaInfo,
 * only reading. Connect shows it under the room, and a tap asks whether to keep that playing or to play your own music.
 * Plain Kotlin, tested on the computer.
 */
data class SpeakerNow(
    val state: State,
    val source: Source,
    val title: String,
    val artist: String = "",
    val album: String = "",
    /** The cover, made absolute against the speaker when Sonos gives a path on itself. */
    val art: String? = null,
    val durationMs: Long = 0,
    val positionMs: Long = 0,
    /** The address of the song that plays (a Navidrome stream from another app tells which song of yours it is). */
    val trackUri: String = "",
) {
    enum class State { Playing, Paused, Stopped }

    /** Where the music comes from, by the address Sonos plays. */
    enum class Source(val label: String) {
        Queue("Sonos queue"), Spotify("Spotify"), Radio("Radio"), Tv("TV"), LineIn("Line-in"), Other("Playing"),
    }

    /** Something to show: a song or a source, playing or paused. A stopped speaker with nothing on it is idle. */
    val hasContent: Boolean get() = state != State.Stopped || title.isNotEmpty()

    /** The line under the room in Connect, without dashes: "Title · Artist", "Paused · Title", or the source. */
    val line: String
        get() {
            val song = listOf(title, artist).filter { it.isNotEmpty() }.joinToString(" · ")
            return if (state == State.Paused) "Paused · " + title.ifEmpty { source.label } else song.ifEmpty { source.label }
        }

    /** Who and what, for the choice's heading: "Title · Artist", or the source. */
    val song: String get() = listOf(title, artist).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { source.label }

    companion object {
        /**
         * Reads the three answers (their fields by name, unescaped once). [host] is the lead's "ip:port", for covers given
         * as a path on the speaker. Null when the transport answer is missing (the speaker didn't answer).
         */
        fun parse(transport: Map<String, String>, position: Map<String, String>, media: Map<String, String>, host: String): SpeakerNow? {
            val raw = transport["CurrentTransportState"] ?: return null
            val state = when (raw) {
                "PLAYING", "TRANSITIONING" -> State.Playing
                "PAUSED_PLAYBACK" -> State.Paused
                else -> State.Stopped
            }
            val trackUri = position["TrackURI"].orEmpty()
            val meta = didl(position["TrackMetaData"].orEmpty())
            var title = meta["title"].orEmpty()
            var artist = meta["creator"].orEmpty()
            // The radio puts the song in streamContent as "Artist - Title", and the station in the title.
            val stream = meta["streamContent"].orEmpty()
            if (stream.isNotEmpty() && !stream.startsWith("ZPSTR_")) {
                val parts = stream.split(" - ")
                if (parts.size >= 2) { artist = parts[0]; title = parts.drop(1).joinToString(" - ") } else title = stream
            }
            if (title == "NOT_IMPLEMENTED") title = ""
            return SpeakerNow(
                state, source(media["CurrentURI"].orEmpty(), trackUri), title, artist, meta["album"].orEmpty(), art(meta["albumArtURI"], host),
                ms(position["TrackDuration"]), ms(position["RelTime"]), trackUri,
            )
        }

        fun source(media: String, track: String): Source {
            val a = media.ifEmpty { track }
            return when {
                a.startsWith("x-sonos-htastream:") -> Source.Tv
                a.startsWith("x-rincon-stream:") -> Source.LineIn
                a.startsWith("x-sonos-vli:") || a.startsWith("x-sonos-spotify:") || "spotify" in a -> Source.Spotify
                a.startsWith("x-rincon-queue:") -> Source.Queue
                listOf("x-sonosapi-stream:", "x-sonosapi-radio:", "x-rincon-mp3radio:", "aac:", "hls-radio:").any { a.startsWith(it) } -> Source.Radio
                else -> Source.Other
            }
        }

        fun art(value: String?, host: String): String? {
            if (value.isNullOrEmpty()) return null
            if (value.startsWith("/")) return "http://$host$value"
            return value.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        }

        /** The few fields of a DIDL-Lite item that Connect needs, by their local names (the first of each). */
        fun didl(xml: String): Map<String, String> {
            if (xml.isEmpty() || xml == "NOT_IMPLEMENTED") return emptyMap()
            val out = HashMap<String, String>()
            for (name in listOf("title", "creator", "album", "albumArtURI", "streamContent")) {
                Regex("<(?:[\\w-]+:)?$name(?:\\s[^>]*)?>(.*?)</(?:[\\w-]+:)?$name>", RegexOption.DOT_MATCHES_ALL).find(xml)?.let {
                    out[name] = unescape(it.groupValues[1]).trim()
                }
            }
            return out
        }

        private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")

        /** "0:03:21" (or "0:03:21.000") in milliseconds, 0 when it isn't a time. */
        fun ms(t: String?): Long = t?.split(":")?.mapNotNull { it.substringBefore(".").toLongOrNull() }?.takeIf { it.size == 3 }
            ?.let { (h, m, s) -> (h * 3600 + m * 60 + s) * 1000 } ?: 0
    }
}

/** The key of a song a taken-over speaker plays that isn't in the library. */
const val SPEAKER_SONG = "sonos:"

/** A song a taken-over speaker plays that isn't in the library: nothing to like, save or go to, never sent to Navidrome. */
val Item.fromSpeaker: Boolean get() = key.startsWith(SPEAKER_SONG)
