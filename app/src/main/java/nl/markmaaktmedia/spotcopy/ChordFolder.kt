package nl.markmaaktmedia.spotcopy

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.net.toUri
import java.io.File

/**
 * Where the chord files live: the app's own folder, or a folder the user picked with Android's folder picker (a Syncthing
 * folder shared with the Mac, for instance). A file is known by its [ref]: a path in the app's folder, or a document uri
 * in the picked one. Only reads and writes .cho files there; never touches music files.
 */
object ChordFolder {
    private const val KEY = "chordsFolder"

    /** The picked folder, or null for the app's own. */
    val tree: Uri? get() = Store.text(KEY).takeIf { it.isNotEmpty() }?.toUri()

    fun own(context: Context) = File(context.filesDir, "chords")

    /** Uses a picked folder from now on (keeping the right to read and write it after a restart), or the app's own. */
    fun choose(context: Context, uri: Uri?) {
        if (uri != null) runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        Store.setText(KEY, uri?.toString() ?: "")
    }

    /** "Akkoorden" for a picked folder, "In the app" for the app's own. */
    fun label(): String = tree?.let { DocumentsContract.getTreeDocumentId(it).substringAfterLast(':').substringAfterLast('/').ifEmpty { "Picked folder" } } ?: "In the app"

    /** A file in the folder: its name, ref and when it last changed. */
    data class Item(val name: String, val ref: String, val changed: Long)

    /** The files in the folder (not in subfolders): name and ref. */
    fun list(context: Context, folder: Uri? = tree): List<Pair<String, String>> = files(context, folder).map { it.name to it.ref }

    fun files(context: Context, folder: Uri? = tree): List<Item> {
        if (folder == null) return own(context).listFiles().orEmpty().filter { it.isFile }.map { Item(it.name, it.absolutePath, it.lastModified()) }
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        val out = mutableListOf<Item>()
        runCatching {
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            context.contentResolver.query(children, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) continue
                    out += Item(c.getString(1), DocumentsContract.buildDocumentUriUsingTree(folder, c.getString(0)).toString(), if (c.isNull(3)) 0L else c.getLong(3))
                }
            }
        }
        return out
    }

    fun read(context: Context, ref: String): String? = runCatching {
        if (ref.startsWith("content:")) context.contentResolver.openInputStream(ref.toUri())?.use { String(it.readBytes(), Charsets.UTF_8) }
        else File(ref).readText()
    }.getOrNull()

    /** The display name of a file picked on its own. */
    fun name(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment.orEmpty().substringAfterLast('/')

    /** Writes a file: over [ref] when given, else a new one under [name] (a number added when the name is taken). */
    fun write(context: Context, ref: String?, name: String, text: String): String? = runCatching {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (ref != null) {
            if (ref.startsWith("content:")) context.contentResolver.openOutputStream(ref.toUri(), "wt")?.use { it.write(bytes) } else File(ref).writeBytes(bytes)
            return@runCatching ref
        }
        val taken = list(context).map { it.first }.toSet()
        val free = uniqueName(name, taken)
        val folder = tree
        if (folder == null) {
            val file = File(own(context).apply { mkdirs() }, free)
            file.writeBytes(bytes)
            file.absolutePath
        } else {
            val parent = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
            val made = DocumentsContract.createDocument(context.contentResolver, parent, "application/octet-stream", free) ?: return@runCatching null
            context.contentResolver.openOutputStream(made, "wt")?.use { it.write(bytes) }
            made.toString()
        }
    }.getOrNull()

    private fun uniqueName(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        val stem = name.removeSuffix(".cho")
        var n = 2
        while ("$stem $n.cho" in taken) n++
        return "$stem $n.cho"
    }

    fun delete(context: Context, ref: String) {
        runCatching { if (ref.startsWith("content:")) DocumentsContract.deleteDocument(context.contentResolver, ref.toUri()) else File(ref).delete() }
    }
}
