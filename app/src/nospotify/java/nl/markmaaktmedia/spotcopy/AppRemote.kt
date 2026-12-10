package nl.markmaaktmedia.spotcopy

/** A build without Spotify's SDK (tools/fetch_spotify_sdk.sh wasn't run): Spotify songs can't play on the phone. */
object AppRemote {
    fun engine(): SpotifyEngine? = null
}
