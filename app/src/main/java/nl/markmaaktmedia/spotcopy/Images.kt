package nl.markmaaktmedia.spotcopy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import androidx.compose.runtime.mutableStateMapOf
import coil.ImageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Each cover's colour, as Spotify tints a page and the player with it. Worked out once per album, off the main thread. */
object Tints {
    private const val GREY = 0xFF535353
    private val known = mutableStateMapOf<String, Long>()
    private val asked = HashSet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loader: ImageLoader? = null
    private var context: Context? = null

    private var file: java.io.File? = null
    private var saving: kotlinx.coroutines.Job? = null

    fun init(context: Context, loader: ImageLoader) {
        this.context = context.applicationContext
        this.loader = loader
        // The colours worked out before, so covers, mixes and the player have theirs at once instead of grey first.
        file = java.io.File(context.filesDir, "tints.json")
        runCatching { org.json.JSONObject(file!!.readText()).let { o -> o.keys().forEach { known[it] = o.getLong(it) } } }
    }

    /** Write the colours down a moment after the last new one, all at once. */
    private fun save() {
        saving?.cancel()
        saving = scope.launch {
            kotlinx.coroutines.delay(2000)
            val all = HashMap(known)
            withContext(Dispatchers.IO) { runCatching { file?.writeText(org.json.JSONObject(all as Map<*, *>).toString()) } }
        }
    }

    /** Load a cover at player size ahead of time, so the player opens with it instead of a grey square. */
    fun warm(model: Any?) {
        val ctx = context ?: return
        if (model != null) loader?.enqueue(ImageRequest.Builder(ctx).data(model).size(1080).build())
    }

    fun of(album: Album): Long {
        known[album.id]?.let { return it }
        val ctx = context ?: return GREY
        val loader = loader ?: return GREY
        if (album.cover != null && asked.add(album.id)) scope.launch {
            val result = loader.execute(ImageRequest.Builder(ctx).data(album.cover).size(48).allowHardware(false).build())
            val bitmap = ((result as? SuccessResult)?.drawable as? BitmapDrawable)?.bitmap ?: return@launch
            known[album.id] = withContext(Dispatchers.Default) { pick(bitmap) }
            save()
        }
        return GREY
    }

    /** The most colourful of the cover's main colours, the same rule as tools/sample_covers.py. */
    private fun pick(bitmap: Bitmap): Long {
        val small = Bitmap.createScaledBitmap(bitmap, 24, 24, true)
        val buckets = HashMap<Int, IntArray>()
        val hsv = FloatArray(3)
        for (y in 0 until small.height) for (x in 0 until small.width) {
            val c = small.getPixel(x, y)
            android.graphics.Color.colorToHSV(c, hsv)
            val key = (hsv[0] / 30).toInt() * 100 + (hsv[1] * 4).toInt() * 10 + (hsv[2] * 4).toInt()
            val b = buckets.getOrPut(key) { IntArray(4) }
            b[0]++; b[1] += android.graphics.Color.red(c); b[2] += android.graphics.Color.green(c); b[3] += android.graphics.Color.blue(c)
        }
        var best = GREY
        var score = -1f
        for (b in buckets.values) {
            val r = b[1] / b[0]; val g = b[2] / b[0]; val bl = b[3] / b[0]
            val mx = maxOf(r, g, bl); val mn = minOf(r, g, bl)
            val sat = if (mx > 0) (mx - mn) / mx.toFloat() else 0f
            val s = sat * 2 + b[0] / 576f + if (mx in 61..239) 0.4f else 0f
            if (s > score) { score = s; best = (0xFF000000 or (r.toLong() shl 16) or (g.toLong() shl 8) or bl.toLong()) }
        }
        return best
    }
}
