package nl.markmaaktmedia.spotcopy

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import nl.markmaaktmedia.markupdate.MarkUpdate
import nl.markmaaktmedia.markupdate.MarkUpdateConfig

class App : Application(), ImageLoaderFactory {
    private val images by lazy {
        ImageLoader.Builder(this).crossfade(180).respectCacheHeaders(false)
            // Navidrome's placeholder record counts as no cover: the plain grey square shows instead.
            // Covers keep their login address (and their place in the cache) and go where the server is reached now.
            .okHttpClient { okhttp3.OkHttpClient.Builder().addInterceptor(Navidrome.routeCalls).addInterceptor(CoverPlaceholder).build() }
            // The cover inside the file on this phone first, Navidrome's only when it has none.
            .components {
                add(PhoneFirst.Map)
                add(PhoneFirst.Key)
                add(PhoneFirst.Fetch.Factory())
            }
            .build()
    }

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Navidrome.init(this)
        Prefs.init(this)
        Jam.init(this)
        JamHost.init(this)
        JamNearby.init(this)
        MixSync.init()
        Similar.init()
        TopSongs.init()
        Tints.init(this, images)
        OwnFont.init(this)
        Loudness.init(this)
        Lyrics.init(this)
        Chords.init(this)
        Sonos.init(this)
        Remote.init(this)
        Spotify.init(this)
        BuildInfo.version = packageManager.getPackageInfo(packageName, 0).versionName ?: ""
        Changelog.init(this)
        // New versions come from the GitHub releases (tag v*, asset SpotCopy.apk); the Mac's own are tagged mac-v and never "latest".
        MarkUpdate.init(
            this,
            MarkUpdateConfig(
                owner = "Marukiee", repo = "SpotCopy", apkAsset = "SpotCopy.apk",
                currentVersion = BuildInfo.version, appName = "SpotCopy", notificationIcon = R.drawable.ic_stat,
            ),
        )
    }

    override fun newImageLoader() = images
}
