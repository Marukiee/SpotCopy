package nl.markmaaktmedia.spotcopy

import android.net.Uri
import androidx.core.net.toUri
import coil.ImageLoader
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.key.Keyer
import coil.map.Mapper
import coil.request.Options

/**
 * An album's cover from the file on this phone first, and from Navidrome only when the file has none (Mark, 2026-12-05,
 * as on the Mac). [Lib.phoneFirst] says which albums are in both places; the image loader then tries [phone], and
 * [server] when that gives nothing.
 */
data class PhoneFirst(val phone: Uri, val server: String) {
    /** Turns an album's cover (a server address or a phone cover) into both, when the album is in both places. */
    object Map : Mapper<Any, PhoneFirst> {
        override fun map(data: Any, options: Options): PhoneFirst? = when (data) {
            is String -> if ("getCoverArt" in data) Lib.phoneFirst(data) else null
            is Uri -> if (data.scheme == "content" && data.path.orEmpty().contains("/audio/albumart/")) Lib.phoneFirst(data) else null
            else -> null
        }
    }

    /** One cover in the memory cache for the pair, apart from either alone. */
    object Key : Keyer<PhoneFirst> {
        override fun key(data: PhoneFirst, options: Options) = "phonefirst:${data.phone}|${data.server}"
    }

    /** Loads the phone's cover, and the server's when the phone has none (or can't be read). */
    class Fetch(private val data: PhoneFirst, private val options: Options, private val loader: ImageLoader) : Fetcher {
        override suspend fun fetch(): FetchResult? {
            var last: Throwable? = null
            // Straight to the fetchers, past the mappers, so the pair isn't made again.
            for (source in listOf(data.phone, data.server.toUri())) {
                val fetcher = loader.components.newFetcher(source, options, loader)?.first ?: continue
                try { fetcher.fetch()?.let { return it } } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { last = e }
            }
            throw last ?: IllegalStateException("No cover")
        }

        class Factory : Fetcher.Factory<PhoneFirst> {
            override fun create(data: PhoneFirst, options: Options, imageLoader: ImageLoader) = Fetch(data, options, imageLoader)
        }
    }
}
