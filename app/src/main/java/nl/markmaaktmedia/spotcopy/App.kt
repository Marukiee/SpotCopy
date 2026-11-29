package nl.markmaaktmedia.spotcopy

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory

class App : Application(), ImageLoaderFactory {
    private val images by lazy { ImageLoader.Builder(this).crossfade(180).respectCacheHeaders(false).build() }

    override fun onCreate() {
        super.onCreate()
        Store.init(this)
        Navidrome.init(this)
        Prefs.init(this)
        MixSync.init()
        Tints.init(this, images)
        OwnFont.init(this)
        Loudness.init(this)
        Lyrics.init(this)
        Chords.init(this)
        Sonos.init(this)
        Remote.init(this)
        BuildInfo.version = packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    }

    override fun newImageLoader() = images
}
