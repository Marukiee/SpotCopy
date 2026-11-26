package nl.markmaaktmedia.spotcopy

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipInputStream

/**
 * A typeface of your own (Spotify Mix, for one), imported in Settings. Nothing ships with the app: without one it uses
 * Figtree. What you pick may be a zip as the browser saved it, a folder, or loose files. .ttf, .otf and .woff are used
 * (a .woff is unpacked into a plain font), and each one's weight and slant come from the font itself (its OS/2 table),
 * never from the file name. A font whose table list doesn't match its tables (the Spotify Mix .ttf files going around
 * point into the middle of their kerning tables, so kerning, ligatures and tabular figures are lost) gives way to an
 * intact copy of the same style, such as the .woff next to it. The fonts are copied into the app's own storage, so they
 * stay after an update and without the Downloads folder.
 */
object OwnFont {
    /** The imported typeface, or null for Figtree. */
    var family by mutableStateOf<FontFamily?>(null)
        private set
    var name by mutableStateOf("")
        private set
    var styles by mutableIntStateOf(0)
        private set
    private var dir: File? = null

    /** Where to get Spotify Mix (Mark's choice; an unofficial copy). */
    const val GET = "https://en.bestfonts.pro/font/spotify-mix"

    fun init(context: Context) {
        dir = File(context.filesDir, "fonts")
        load()
    }

    private fun load() {
        val files = dir?.listFiles { f -> f.extension.lowercase() in setOf("ttf", "otf") }.orEmpty()
        val fonts = files.mapNotNull { f ->
            val (weight, italic) = runCatching { style(f.readBytes()) }.getOrNull() ?: return@mapNotNull null
            Font(f, FontWeight(weight), if (italic) FontStyle.Italic else FontStyle.Normal)
        }
        family = if (fonts.isEmpty()) null else FontFamily(fonts)
        styles = fonts.size
        name = Store.text("font.name")
    }

    /** Reads what you picked and switches to it; gives back in words what happened. */
    suspend fun import(context: Context, picked: List<Uri>, tree: Boolean = false): String {
        val found = LinkedHashMap<Pair<Int, Boolean>, Pair<String, ByteArray>>()
        val whole = HashSet<Pair<Int, Boolean>>()
        var first: String? = null
        withContext(Dispatchers.IO) {
            fun take(path: String, bytes: () -> ByteArray) {
                val base = path.substringAfterLast('/')
                val ext = base.substringAfterLast('.', "").lowercase()
                if (base.startsWith("._") || path.contains("__MACOSX") || ext !in setOf("ttf", "otf", "woff")) return
                val data = runCatching { bytes().let { if (ext == "woff") unwoff(it) else it } }.getOrNull() ?: return
                val key = runCatching { style(data) }.getOrNull() ?: return
                val intact = runCatching { intact(data) }.getOrDefault(false)
                if (first == null) first = base
                // One per weight and slant; an intact copy wins over a broken one.
                if (key !in found || (intact && key !in whole)) {
                    found[key] = (if (u32(data, 0) == 0x4F54544F) "otf" else "ttf") to data
                    if (intact) whole += key
                }
            }
            for (uri in picked) runCatching { if (tree) walk(context, uri, ::take) else read(context, uri, ::take) }
        }
        if (found.isEmpty()) return "No .ttf or .otf fonts in there."
        val upright = found.keys.filter { !it.second }.map { it.first }.toSet()
        val missing = listOf(400 to "regular", 700 to "bold").filter { it.first !in upright }.map { it.second }
        if (missing.isNotEmpty()) return "This font has no ${missing.joinToString(" or ")} style, so nothing changed."
        val label = first.orEmpty().substringBeforeLast('.').substringBefore('-').ifBlank { "Your font" }
        withContext(Dispatchers.IO) {
            val d = dir ?: return@withContext
            d.deleteRecursively(); d.mkdirs()
            found.forEach { (key, file) -> File(d, "w${key.first}${if (key.second) "i" else ""}.${file.first}").writeBytes(file.second) }
        }
        Store.setText("font.name", label)
        load()
        return "$label, ${found.size} styles"
    }

    /** The font for drawing outside Compose (the lyric card): the imported style nearest [weight], else Figtree. */
    fun typeface(context: Context, weight: Int): android.graphics.Typeface {
        val near = dir?.listFiles()?.filter { !it.nameWithoutExtension.endsWith("i") }?.minByOrNull { kotlin.math.abs((it.nameWithoutExtension.drop(1).toIntOrNull() ?: 400) - weight) }
        near?.let { f -> runCatching { return android.graphics.Typeface.createFromFile(f) } }
        val figtree = androidx.core.content.res.ResourcesCompat.getFont(context, R.font.figtree_variable)
        return android.graphics.Typeface.create(figtree ?: android.graphics.Typeface.DEFAULT, weight, false)
    }

    /** Back to Figtree: the copy is wiped. */
    fun reset() {
        dir?.deleteRecursively()
        Store.setText("font.name", "")
        load()
    }

    /** One picked file: a zip is opened and searched (subfolders too), anything else is taken as a single font. */
    private fun read(context: Context, uri: Uri, take: (String, () -> ByteArray) -> Unit) {
        val resolver = context.contentResolver
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: uri.lastPathSegment.orEmpty()
        val zip = name.lowercase().endsWith(".zip") || resolver.getType(uri)?.contains("zip") == true
        resolver.openInputStream(uri)?.use { input ->
            if (!zip) take(name) { input.readBytes() }
            else ZipInputStream(input).use { z ->
                while (true) {
                    val entry = z.nextEntry ?: break
                    if (!entry.isDirectory) take(entry.name) { z.readBytes() }
                }
            }
        }
    }

    /** A picked folder, with its subfolders. */
    private fun walk(context: Context, tree: Uri, take: (String, () -> ByteArray) -> Unit) {
        val resolver = context.contentResolver
        fun go(doc: String, depth: Int) {
            if (depth > 4) return
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, doc)
            resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0); val name = c.getString(1); val mime = c.getString(2)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) go(id, depth + 1)
                    else {
                        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                        if (name.lowercase().endsWith(".zip")) read(context, uri, take)
                        else take(name) { resolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0) }
                    }
                }
            }
        }
        go(DocumentsContract.getTreeDocumentId(tree), 0)
    }

    private fun u16(b: ByteArray, p: Int) = ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)
    private fun u32(b: ByteArray, p: Int) = (u16(b, p) shl 16) or u16(b, p + 2)

    /** A .woff (1.0) unpacked into the plain font it was made from: its tables inflated and laid out again. */
    private fun unwoff(w: ByteArray): ByteArray? {
        if (w.size < 44 || u32(w, 0) != 0x774F4646) return null
        val n = u16(w, 12)
        class T(val tag: Int, val checksum: Int, val data: ByteArray)
        val tables = (0 until n).map { i ->
            val e = 44 + i * 20
            val offset = u32(w, e + 4); val comp = u32(w, e + 8); val orig = u32(w, e + 12)
            val data = if (comp < orig) {
                val out = ByteArray(orig)
                java.util.zip.Inflater().run { setInput(w, offset, comp); val got = inflate(out); end(); if (got != orig) return null }
                out
            } else w.copyOfRange(offset, offset + orig)
            T(u32(w, e), u32(w, e + 16), data)
        }.sortedBy { it.tag.toLong() and 0xFFFFFFFFL }
        var pow = 1; var log = 0
        while (pow * 2 <= n) { pow *= 2; log++ }
        val head = 12 + 16 * n
        val out = java.io.ByteArrayOutputStream()
        val dir = java.nio.ByteBuffer.allocate(head)
        dir.putInt(u32(w, 4)).putShort(n.toShort()).putShort((pow * 16).toShort()).putShort(log.toShort()).putShort((n * 16 - pow * 16).toShort())
        var at = head
        for (t in tables) {
            dir.putInt(t.tag).putInt(t.checksum).putInt(at).putInt(t.data.size)
            at += (t.data.size + 3) / 4 * 4
        }
        out.write(dir.array())
        for (t in tables) { out.write(t.data); repeat((4 - t.data.size % 4) % 4) { out.write(0) } }
        return out.toByteArray()
    }

    /** Whether every table sits where the font's table list says: each table's checksum must match. */
    private fun intact(b: ByteArray): Boolean {
        val n = u16(b, 4)
        for (i in 0 until n) {
            val r = 12 + i * 16
            val tag = u32(b, r); val want = u32(b, r + 4); val at = u32(b, r + 8); val len = u32(b, r + 12)
            if (at < 0 || len < 0 || at.toLong() + len > b.size) return false
            var sum = 0L
            var p = 0
            while (p < len) {
                var word = 0L
                for (k in 0 until 4) {
                    val q = p + k
                    // head's checkSumAdjustment (bytes 8 to 11) is left out of its own checksum.
                    val v = if (q >= len || (tag == 0x68656164 && q in 8..11)) 0 else b[at + q].toInt() and 0xFF
                    word = (word shl 8) or v.toLong()
                }
                sum = (sum + word) and 0xFFFFFFFFL
                p += 4
            }
            if (sum != (want.toLong() and 0xFFFFFFFFL)) return false
        }
        return true
    }

    /** Weight (usWeightClass) and slant (fsSelection bit 0 or 9) from the font's OS/2 table; null when it isn't a font. */
    private fun style(b: ByteArray): Pair<Int, Boolean>? {
        fun u16(p: Int) = ((b[p].toInt() and 0xFF) shl 8) or (b[p + 1].toInt() and 0xFF)
        fun u32(p: Int) = (u16(p) shl 16) or u16(p + 2)
        if (b.size < 12) return null
        for (i in 0 until u16(4)) {
            val r = 12 + i * 16
            if (r + 16 > b.size) return null
            if (b[r] == 'O'.code.toByte() && b[r + 1] == 'S'.code.toByte() && b[r + 2] == '/'.code.toByte() && b[r + 3] == '2'.code.toByte()) {
                val at = u32(r + 8)
                if (at < 0 || at + 64 > b.size) return null
                val selection = u16(at + 62)
                return u16(at + 4).coerceIn(1, 1000) to (selection and 1 != 0 || selection and 0x200 != 0)
            }
        }
        return null
    }
}
