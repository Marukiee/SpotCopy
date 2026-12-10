package nl.markmaaktmedia.spotcopy

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.spotify.android.appremote.api.ConnectionParams
import com.spotify.android.appremote.api.Connector
import com.spotify.android.appremote.api.SpotifyAppRemote
import com.spotify.protocol.types.PlayerState

/** The Spotify app on this phone through Spotify's App Remote SDK, the way Spotify allows another app to play its music. */
object AppRemote {
    fun engine(): SpotifyEngine = Engine()

    private class Engine : SpotifyEngine {
        private val main = Handler(Looper.getMainLooper())
        private var remote: SpotifyAppRemote? = null
        override val connected get() = remote?.isConnected == true
        override var onState: (EngineState) -> Unit = {}
        override var onLost: () -> Unit = {}

        override fun connect(context: Context, interactive: Boolean, done: (SpotifyEngine.Problem?) -> Unit) {
            if (connected) return done(null)
            val params = ConnectionParams.Builder(Spotify.clientId).setRedirectUri(Spotify.REDIRECT).showAuthView(interactive).build()
            var answered = false
            SpotifyAppRemote.connect(context, params, object : Connector.ConnectionListener {
                override fun onConnected(appRemote: SpotifyAppRemote) = main.post {
                    remote = appRemote
                    appRemote.playerApi.subscribeToPlayerState().setEventCallback { s -> main.post { report(s) } }
                    if (!answered) { answered = true; done(null) }
                }.let { }

                override fun onFailure(error: Throwable) = main.post {
                    android.util.Log.w("SpotifyApp", "connection: ${error.javaClass.simpleName}")
                    val was = remote != null
                    remote = null
                    if (!answered) { answered = true; done(problem(error)) } else if (was) onLost()
                }.let { }
            })
        }

        private fun report(s: PlayerState?) {
            val track = s?.track ?: return
            onState(EngineState(track.uri ?: "", s.isPaused, s.playbackPosition, track.duration, s.playbackSpeed))
        }

        override fun play(uri: String) {
            if (!uri.startsWith(Spotify.TRACK)) return
            // A refusal (no Premium, a song not available here) only shows in the log; the bridge notices it doesn't start.
            remote?.playerApi?.play(uri)?.setErrorCallback { e -> android.util.Log.w("SpotifyApp", "play refused: ${e.javaClass.simpleName} ${e.message}") }
        }
        override fun pause() { remote?.playerApi?.pause() }
        override fun resume() { remote?.playerApi?.resume() }
        override fun seek(ms: Long) { remote?.playerApi?.seekTo(ms.coerceAtLeast(0)) }
        override fun ask() { remote?.playerApi?.playerState?.setResultCallback { s -> main.post { report(s) } } }

        override fun disconnect() {
            remote?.let { SpotifyAppRemote.disconnect(it) }
            remote = null
        }

        /** What went wrong, by the name of the SDK's error (no need to know its every class). */
        private fun problem(e: Throwable): SpotifyEngine.Problem = when (e.javaClass.simpleName) {
            "CouldNotFindSpotifyApp" -> SpotifyEngine.Problem.NotInstalled
            "NotLoggedInException", "LoggedOutException" -> SpotifyEngine.Problem.NotLoggedIn
            "UserNotAuthorizedException" -> SpotifyEngine.Problem.NotAllowed
            "AuthenticationFailedException" -> SpotifyEngine.Problem.Dashboard
            "OfflineModeException" -> SpotifyEngine.Problem.Offline
            "UnsupportedFeatureVersionException" -> SpotifyEngine.Problem.TooOld
            else -> SpotifyEngine.Problem.Other
        }
    }
}
