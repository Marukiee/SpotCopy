package nl.markmaaktmedia.spotcopy

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Spotify's download button for server music: the songs' own files (never transcoded) are copied from Navidrome into
 * Music/SpotCopy on this phone, one at a time, so they play as music on the phone. Only reads from the server. What it
 * saved is remembered, and only those files can be removed again: music you put on the phone yourself is never touched.
 */
object Downloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
    private const val FOLDER = "Music/SpotCopy/"

    /** Lists downloading now, by ref code, with how far they are (0 to 1). */
    private val progress = mutableStateMapOf<String, Float>()
    /** Lists that just finished, until the phone's music has been read again (a moment later). */
    private val finished = mutableStateMapOf<String, Long>()
    private val jobs = HashMap<String, Job>()
    /** What SpotCopy saved itself: the server song's key to the file's id in Android's music index (read once, when first needed). */
    private val saved by lazy {
        mutableStateMapOf<String, Long>().apply {
            runCatching { JSONObject(Store.text("downloads").ifBlank { "{}" }).let { o -> o.keys().forEach { put(it, o.getLong(it)) } } }
        }
    }

    private fun keep() = Store.setText("downloads", JSONObject(saved.toMap() as Map<*, *>).toString())

    fun progress(ref: Ref): Float? = progress[ref.code()]
    fun busy(ref: Ref) = ref.code() in progress
    fun justDone(ref: Ref) = finished[ref.code()]?.let { System.currentTimeMillis() - it < 30_000 } == true

    /** The file id of a song on the phone when SpotCopy saved it, else null. */
    private fun ours(item: Item): Long? {
        val id = item.key.removePrefix("local:").toLongOrNull() ?: return saved[item.key]
        return id.takeIf { it in saved.values }
    }

    /** Whether some of the list's songs are copies SpotCopy saved (so removing them is offered). */
    fun hasOurs(c: Collection) = c.items.any { ours(it) != null || Lib.onServer(it)?.key?.let { k -> saved[k] } != null }

    /** Whether every server song in the list has a copy SpotCopy saved, also when the phone files them as another album. */
    fun allSaved(c: Collection): Boolean {
        return c.items.isNotEmpty() && c.items.all { it.album.local || Lib.onServer(it)?.key?.let { k -> k in saved } == true }
    }

    fun start(context: Context, c: Collection) {
        if (Prefs.offline) { Toast.show("You're offline. Downloads need your Navidrome server."); return }
        if (!Navidrome.connected) { Toast.show("Connect Navidrome to download."); return }
        // Songs without a copy on the phone (a list shows the phone's copy where there is one), and not saved before.
        val todo = c.items.filter { !it.album.local }.mapNotNull { Lib.onServer(it) }.distinctBy { it.key }.filter { it.key !in saved }
        if (todo.isEmpty()) { Toast.show("Everything here is on this phone."); return }
        val code = c.ref.code()
        val app = context.applicationContext
        progress[code] = 0f
        jobs[code] = scope.launch {
            // Every file stays "pending" (unseen by the phone's music) until the whole list is in, so the library never
            // shows half an album; stopped or failed, they are all deleted again.
            val made = mutableListOf<Pair<String, android.net.Uri>>()
            var problem: String? = null
            var whole = false
            try {
                for ((i, item) in todo.withIndex()) {
                    ensureActive()
                    var last = -1f
                    problem = withContext(Dispatchers.IO) {
                        saveOne(app, item, made) { part ->
                            val v = (i + part) / todo.size
                            // Not every few bytes: about a hundred steps in all.
                            if (v - last >= 0.01f) { last = v; scope.launch { if (code in progress) progress[code] = v } }
                        }
                    }
                    if (problem != null) break
                    progress[code] = (i + 1f) / todo.size
                }
                ensureActive()
                if (problem == null) {
                    withContext(Dispatchers.IO) {
                        // Clearing "pending" makes Android read the files' tags, and the library picks them up in one go.
                        made.forEach { (_, uri) -> app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) }
                    }
                    made.forEach { (key, uri) -> saved[key] = ContentUris.parseId(uri) }
                    keep()
                    whole = true
                }
            } finally {
                if (!whole) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { made.forEach { (_, uri) -> runCatching { app.contentResolver.delete(uri, null, null) } } }
                jobs.remove(code)
                if (progress.remove(code) != null) {
                    if (whole) { finished[code] = System.currentTimeMillis(); Toast.show("Downloaded") } else problem?.let(Toast::show)
                }
            }
        }
    }

    /**
     * A copy of a server song's own file in the app's cache, to send to another app from the share panel ("Artist - Title.ext").
     * Reads only. Null when it couldn't be had; the cache folder is emptied each time, so copies don't pile up.
     */
    suspend fun shareCopy(context: Context, item: Item): Pair<android.net.Uri, String>? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val url = Navidrome.downloadUrl(item.key.removePrefix("nd:")) ?: return@withContext null
        runCatching {
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                val type = r.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                if (!r.isSuccessful || type.contains("json") || type.contains("xml")) return@use null
                val disposition = r.header("Content-Disposition").orEmpty()
                val fromName = Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(disposition)?.groupValues?.get(1)?.substringAfterLast('.', "")
                val ext = (fromName?.takeIf { it.length in 2..5 } ?: EXT[type] ?: "flac").lowercase()
                val mime = if (type.startsWith("audio/")) type else MIME[ext] ?: "audio/*"
                val dir = java.io.File(context.cacheDir, "share/files").apply { deleteRecursively(); mkdirs() }
                val file = java.io.File(dir, safe(item.track.artistLine()) + " - " + safe(item.track.title) + "." + ext)
                file.outputStream().use { out -> r.body.byteStream().copyTo(out, 64 * 1024) }
                androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file) to mime
            }
        }.getOrNull()
    }

    /** Copies one song's file into the phone's music, still pending (added to [made]); gives back what went wrong in words, or null. */
    private suspend fun saveOne(context: Context, item: Item, made: MutableList<Pair<String, android.net.Uri>>, step: (Float) -> Unit): String? {
        val url = Navidrome.downloadUrl(item.key.removePrefix("nd:")) ?: return "Not connected to Navidrome."
        val resolver = context.contentResolver
        val running = kotlin.coroutines.coroutineContext
        return runCatching {
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                val type = r.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                // A Subsonic error comes back as a small JSON answer instead of the file (downloads turned off for this user).
                if (!r.isSuccessful || type.contains("json") || type.contains("xml")) {
                    val said = runCatching { JSONObject(r.body.string()).optJSONObject("subsonic-response")?.optJSONObject("error")?.optString("message") }.getOrNull()
                    return@use if (said.isNullOrBlank()) "Navidrome didn't give the file (${r.code})." else "Navidrome: $said"
                }
                val disposition = r.header("Content-Disposition").orEmpty()
                val fromName = Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(disposition)?.groupValues?.get(1)?.substringAfterLast('.', "")
                val ext = (fromName?.takeIf { it.length in 2..5 } ?: EXT[type] ?: "flac").lowercase()
                val mime = if (type.startsWith("audio/")) type else MIME[ext] ?: "audio/*"
                val t = item.track
                val name = (if (t.number > 0) "%02d ".format(t.number) else "") + safe(t.title) + "." + ext
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER + safe(item.album.artist) + "/" + safe(item.album.title) + "/")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                    ?: return@use "This phone wouldn't make the file."
                try {
                    val total = r.body.contentLength()
                    resolver.openOutputStream(uri)!!.use { out ->
                        val input = r.body.byteStream()
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            // Stop at once when the download is stopped, not at the end of this song.
                            running.ensureActive()
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) step(done.toFloat() / total)
                        }
                    }
                    made += item.key to uri
                    null
                } catch (e: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
            }
        }.getOrElse { e -> if (e is kotlinx.coroutines.CancellationException) throw e else "The download stopped: check the connection to your server." }
    }

    /** Stops a download and removes the copies SpotCopy saved for this list; your own music on the phone stays. */
    fun remove(context: Context, ref: Ref) {
        val code = ref.code()
        // A download that is running stops; its files were still pending and go with it.
        val stopped = jobs.remove(code)?.also { it.cancel() } != null
        progress.remove(code)
        finished.remove(code)
        val c = Lib.open(ref)
        val ids = c.items.mapNotNull { ours(it) ?: Lib.onServer(it)?.key?.let { k -> saved[k] } }.distinct()
        if (ids.isEmpty()) { if (stopped) Toast.show("Download stopped"); return }
        val resolver = context.applicationContext.contentResolver
        val me = context.packageName
        scope.launch {
            val failed = withContext(Dispatchers.IO) {
                ids.filterNot { id ->
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
                    runCatching {
                        // Only a file SpotCopy made in its own folder: never anything else, even if the index was rebuilt.
                        val mine = resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)?.use { cur ->
                            cur.moveToFirst() && cur.getString(0).orEmpty().startsWith(FOLDER) && cur.getString(1) == me
                        } ?: false
                        if (mine) resolver.delete(uri, null, null)
                        true
                    }.getOrDefault(false)
                }.toSet()
            }
            // Forget what went (or was not SpotCopy's after all); what couldn't be removed is kept, to try again.
            saved.entries.filter { it.value in ids && it.value !in failed }.map { it.key }.forEach { saved.remove(it) }
            keep()
            Toast.show(if (failed.isEmpty()) "Removed from Downloads" else "Some files couldn't be removed. Delete them in Music/SpotCopy.")
        }
    }

    private fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "Unknown" }.take(80)

    private val EXT = mapOf(
        "audio/flac" to "flac", "audio/x-flac" to "flac", "audio/mpeg" to "mp3", "audio/mp3" to "mp3", "audio/mp4" to "m4a", "audio/x-m4a" to "m4a",
        "audio/aac" to "aac", "audio/ogg" to "ogg", "audio/opus" to "opus", "audio/wav" to "wav", "audio/x-wav" to "wav", "audio/aiff" to "aiff", "audio/x-aiff" to "aiff",
    )
    private val MIME = mapOf(
        "flac" to "audio/flac", "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "aac" to "audio/aac", "ogg" to "audio/ogg", "opus" to "audio/opus",
        "wav" to "audio/x-wav", "aiff" to "audio/x-aiff", "aif" to "audio/x-aiff", "wma" to "audio/x-ms-wma", "alac" to "audio/mp4",
    )
}

/**
 * The download button on a list page: grey to download, a green ring that fills while it downloads, filled green when
 * everything is on the phone. Tapping it again offers to remove what SpotCopy downloaded.
 */
@Composable
fun DownloadButton(c: Collection, box: Dp = 48.4.dp, icon: Dp = 22.5.dp, back: Color = C.bg) {
    val context = LocalContext.current
    val p = Downloads.progress(c.ref)
    val done = c.local || Downloads.justDone(c.ref) || Downloads.allSaved(c)
    Box(
        Modifier.size(box).label(if (p != null) "Downloading" else if (done) "Downloaded" else "Download").press(0.9f) {
            when {
                p != null -> Layer.sheet = Layer.Sheet.RemoveDownload(c.ref)
                done && Downloads.hasOurs(c) -> Layer.sheet = Layer.Sheet.RemoveDownload(c.ref)
                done -> Toast.show("These songs are on this phone")
                else -> Downloads.start(context, c)
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        when {
            p != null -> Progress(p, icon)
            done -> Icon(G.Downloaded, icon, C.green, back = back)
            else -> Icon(G.Download, icon, C.sub)
        }
    }
}

/** While downloading: a grey ring that fills green, with the arrow in green. */
@Composable
private fun Progress(p: Float, size: Dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val line = w * 0.085f
        val r = w / 2 - line / 2
        val box = Size(r * 2, r * 2)
        val at = Offset(w / 2 - r, w / 2 - r)
        drawCircle(Color(0xFF535353), r, style = Stroke(line))
        drawArc(C.green, -90f, 360f * p.coerceIn(0.02f, 1f), false, at, box, style = Stroke(line, cap = StrokeCap.Round))
        drawLine(C.green, Offset(w * 0.5f, w * 0.27f), Offset(w * 0.5f, w * 0.7f), line, StrokeCap.Round)
        drawLine(C.green, Offset(w * 0.33f, w * 0.54f), Offset(w * 0.5f, w * 0.71f), line, StrokeCap.Round)
        drawLine(C.green, Offset(w * 0.67f, w * 0.54f), Offset(w * 0.5f, w * 0.71f), line, StrokeCap.Round)
    }
}
