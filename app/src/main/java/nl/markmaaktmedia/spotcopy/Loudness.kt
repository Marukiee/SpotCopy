package nl.markmaaktmedia.spotcopy

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.tan

/**
 * Volume normalisation as Spotify does it: every song is brought to the same loudness. Each song's loudness (LUFS,
 * ITU-R BS.1770, the measure Spotify uses) and peak are found once and kept: from ReplayGain in the file or on the
 * Navidrome server when it's there, else measured by decoding the song in the background before it plays (the song
 * playing and the next two). Navidrome songs without ReplayGain are only measured on Wi-Fi, as that costs as much data
 * as playing them. The player then sets the level (see [gain]).
 */
object Loudness {
    /** Song key to loudness (LUFS) and sample peak (1.0 is full scale). */
    private val known = HashMap<String, Pair<Float, Float>>()
    private val waiting = LinkedHashSet<String>()
    private val work = Channel<Item>(Channel.UNLIMITED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var file: File? = null
    private var context: Context? = null
    /** Told when a song's loudness is known (the player sets its level then, if it's the one playing). */
    @Volatile var ready: (String) -> Unit = {}

    /** Spotify's levels: Quiet -23, Normal -14, Loud -11 LUFS. */
    fun target(level: Int) = when (level) { 0 -> -23f; 2 -> -11f; else -> -14f }

    fun init(context: Context) {
        this.context = context.applicationContext
        file = File(context.filesDir, "loudness.json")
        runCatching {
            val o = JSONObject(file!!.readText())
            o.keys().forEach { k -> o.getJSONArray(k).let { known[k] = it.getDouble(0).toFloat() to it.getDouble(1).toFloat() } }
        }
        scope.launch {
            for (item in work) {
                val found = runCatching { find(item) }.getOrNull()
                synchronized(this@Loudness) { waiting.remove(item.key); if (found != null) known[item.key] = found }
                if (found != null) { save(); ready(item.key) }
            }
        }
    }

    fun of(key: String): Pair<Float, Float>? = synchronized(this) { known[key] }

    /**
     * The change in dB for a song at the chosen level, or null when its loudness isn't known yet (it then plays as it
     * is). Quiet and Normal never push a song past full scale (its peak sets the limit, as Spotify's Normal); Loud may,
     * as the player's limiter catches the peaks, up to 12 dB.
     */
    fun gain(key: String, level: Int): Float? {
        val (lufs, peak) = of(key) ?: return null
        val g = target(level) - lufs
        if (g <= 0f) return g
        val room = if (peak > 0f) -20f * log10(peak) else 12f
        return if (level == 2) g.coerceAtMost(12f) else g.coerceAtMost(max(0f, room))
    }

    /** Find the loudness of these songs (the one playing first) unless it's known or being found. */
    fun ahead(items: List<Item>) {
        for (i in items) {
            if (i.album.id == "?" || Spotify.isSpotify(i.key)) continue
            val add = synchronized(this) { i.key !in known && waiting.add(i.key) }
            if (add) work.trySend(i)
        }
    }

    private fun save() {
        val f = file ?: return
        val copy = synchronized(this) { HashMap(known) }
        runCatching { f.writeText(JSONObject(copy.mapValues { JSONArray(listOf(it.value.first.toDouble(), it.value.second.toDouble())) }).toString()) }
    }

    private suspend fun find(item: Item): Pair<Float, Float>? {
        val ctx = context ?: return null
        if (item.album.local) {
            tags(ctx, item.track.uri)?.let { return it }
            return measure(ctx, item.track.uri)
        }
        Navidrome.replayGain(item)?.let { return it }
        // A server song without ReplayGain: measuring it streams it once more, so only on Wi-Fi.
        if (Prefs.metered || Prefs.offline) { synchronized(this) { waiting.remove(item.key) }; return null }
        return measure(ctx, item.track.uri)
    }

    /** ReplayGain written in the file (FLAC, MP3 and M4A tags), turned into LUFS (ReplayGain 2 aims at -18). */
    private fun tags(context: Context, uri: String): Pair<Float, Float>? = runCatching {
        val head = context.contentResolver.openInputStream(Uri.parse(uri))?.use { s ->
            val b = ByteArray(1 shl 20); var n = 0
            while (n < b.size) { val r = s.read(b, n, b.size - n); if (r <= 0) break; n += r }
            b.copyOf(n)
        } ?: return null
        val text = String(head, Charsets.ISO_8859_1)
        val gain = Regex("replaygain_track_gain[=\\u0000\\s]*([-+]?\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toFloatOrNull() ?: return null
        val peak = Regex("replaygain_track_peak[=\\u0000\\s]*(\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)?.toFloatOrNull() ?: 1f
        (-18f - gain) to peak
    }.getOrNull()

    /** Decodes the whole song and measures it: K-weighted, 400 ms blocks every 100 ms, gated at -70 LUFS and 10 LU below. */
    private fun measure(context: Context, uri: String): Pair<Float, Float>? {
        val ex = MediaExtractor()
        try {
            if (uri.startsWith("http")) ex.setDataSource(Navidrome.reach(uri), emptyMap()) else ex.setDataSource(context, Uri.parse(uri), null)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: return null
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            var meter = Meter(format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
            var encoding = AudioFormat.ENCODING_PCM_16BIT
            val info = MediaCodec.BufferInfo()
            var inDone = false
            try {
                while (true) {
                    if (!inDone) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                            if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                            else { codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = codec.outputFormat
                        encoding = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                        if (meter.empty) meter = Meter(f.getInteger(MediaFormat.KEY_SAMPLE_RATE), f.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                    } else if (o >= 0) {
                        val out = codec.getOutputBuffer(o)!!
                        out.position(info.offset); out.limit(info.offset + info.size)
                        meter.feed(out.order(ByteOrder.nativeOrder()), encoding)
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            } finally { runCatching { codec.stop() }; codec.release() }
            return meter.result()
        } finally { ex.release() }
    }

    /** The BS.1770 meter: two filters per channel (a high shelf, then a high pass), squares summed per 100 ms. */
    private class Meter(fs: Int, private val channels: Int) {
        private val b: DoubleArray; private val a: DoubleArray; private val b2: DoubleArray; private val a2: DoubleArray
        private val z = Array(channels) { DoubleArray(4) }
        private val step = fs / 10
        private var inStep = 0
        private val sums = DoubleArray(channels)
        private val steps = ArrayList<Double>()
        private var peak = 0.0
        var empty = true; private set

        init {
            var k = tan(PI * 1681.974450955533 / fs)
            val vh = 10.0.pow(3.999843853973347 / 20); val vb = vh.pow(0.4996667741545416); var q = 0.7071752369554196
            var a0 = 1 + k / q + k * k
            b = doubleArrayOf((vh + vb * k / q + k * k) / a0, 2 * (k * k - vh) / a0, (vh - vb * k / q + k * k) / a0)
            a = doubleArrayOf(2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
            k = tan(PI * 38.13547087602444 / fs); q = 0.5003270373238773
            a0 = 1 + k / q + k * k
            b2 = doubleArrayOf(1.0, -2.0, 1.0)
            a2 = doubleArrayOf(2 * (k * k - 1) / a0, (1 - k / q + k * k) / a0)
        }

        fun feed(buf: ByteBuffer, encoding: Int) {
            empty = false
            val bytes = when (encoding) { AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4; AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3; else -> 2 }
            while (buf.remaining() >= bytes * channels) {
                for (c in 0 until channels) {
                    val x = when (encoding) {
                        AudioFormat.ENCODING_PCM_FLOAT -> buf.float.toDouble()
                        AudioFormat.ENCODING_PCM_32BIT -> buf.int / 2147483648.0
                        AudioFormat.ENCODING_PCM_24BIT_PACKED -> ((buf.get().toInt() and 0xFF) or ((buf.get().toInt() and 0xFF) shl 8) or (buf.get().toInt() shl 16)) / 8388608.0
                        else -> buf.short / 32768.0
                    }
                    peak = max(peak, abs(x))
                    val s = z[c]
                    val y1 = b[0] * x + s[0]
                    s[0] = b[1] * x - a[0] * y1 + s[1]
                    s[1] = b[2] * x - a[1] * y1
                    val y2 = b2[0] * y1 + s[2]
                    s[2] = b2[1] * y1 - a2[0] * y2 + s[3]
                    s[3] = b2[2] * y1 - a2[1] * y2
                    // Only left and right count (weight 1); surround channels would need theirs.
                    if (c < 2) sums[c] += y2 * y2
                }
                if (++inStep == step) {
                    steps += sums.take(minOf(channels, 2)).sum() / step
                    sums.fill(0.0); inStep = 0
                }
            }
        }

        fun result(): Pair<Float, Float>? {
            if (steps.size < 4) return null
            val blocks = (0..steps.size - 4).map { (steps[it] + steps[it + 1] + steps[it + 2] + steps[it + 3]) / 4 }
            fun lufs(ms: Double) = -0.691 + 10 * log10(ms)
            val loud = blocks.filter { it > 0 && lufs(it) > -70 }
            if (loud.isEmpty()) return null
            val relative = lufs(loud.average()) - 10
            val gated = loud.filter { lufs(it) > relative }
            return lufs(gated.average()).toFloat() to peak.toFloat()
        }
    }
}
