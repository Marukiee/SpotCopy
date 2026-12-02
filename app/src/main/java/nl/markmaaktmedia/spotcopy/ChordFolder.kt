package nl.markmaaktmedia.spotcopy

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import java.io.File

/**
 * Where the chord files live: the app's own folder, a folder the user picked with Android's folder picker (a Syncthing
 * folder shared with the Mac, for instance), or a folder on the phone's storage opened directly ([path], with access to all
 * files; for phones whose folder picker shows nothing, as Mark's Oppo). A file is known by its [ref]: a path for the app's
 * folder and [path], or a document uri in the picked one. Only reads and writes .cho files there; never touches music files.
 */
object ChordFolder {
    private const val KEY = "chordsFolder"
    private const val PATH = "chordsPath"

    /** Counts every change of folder, so what shows the folder's name reads it again. */
    var changed by androidx.compose.runtime.mutableIntStateOf(0)

    /** The picked folder, or null for the app's own. */
    val tree: Uri? get() = Store.text(KEY).takeIf { it.isNotEmpty() }?.toUri()

    /** A folder on the phone's storage opened directly, or null. Only one of [tree] and [path] is ever set. */
    val path: File? get() = if (tree != null) null else Store.text(PATH).takeIf { it.isNotEmpty() }?.let(::File)

    /** A folder of the user's (picked or opened directly), not the app's own: shared with other devices. */
    val shared: Boolean get() = tree != null || path != null

    fun own(context: Context) = File(context.filesDir, "chords")

    /** The folder plain files go in: [path] when set, else the app's own. */
    private fun base(context: Context) = path ?: own(context)

    /** Uses a picked folder from now on (keeping the right to read and write it after a restart), or the app's own. */
    fun choose(context: Context, uri: Uri?) {
        if (uri != null) runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        Store.setText(PATH, "")
        Store.setText(KEY, uri?.toString() ?: "")
        changed++
    }

    /** Uses a folder on the phone's storage from now on, opened directly. */
    fun choosePath(dir: File) {
        Store.setText(KEY, "")
        Store.setText(PATH, dir.absolutePath)
        changed++
    }

    /** "Akkoorden" for a picked or opened folder, "In the app" for the app's own. */
    fun label(): String = path?.name
        ?: tree?.let { DocumentsContract.getTreeDocumentId(it).substringAfterLast(':').substringAfterLast('/').ifEmpty { "Picked folder" } }
        ?: "In the app"

    /** Whether the app may open any folder on the phone's storage (Settings › Apps › Special access › All files access). */
    fun canOpenAll(): Boolean = android.os.Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()

    /** Android's page where the user lets the app open all files (the user switches it on there, the app can't). */
    fun allFilesSettings(context: Context): Intent =
        Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))

    /** The phone's storage, as the user sees it ("Music/Akkoorden" lies in it). */
    val storage: File get() = Environment.getExternalStorageDirectory()

    /** Where a folder lies, under the phone's storage: "Music" for Music/Akkoorden, "Phone" for one at the top. */
    fun place(dir: File): String = dir.parentFile?.absolutePath?.removePrefix(storage.absolutePath)?.trim('/')?.ifEmpty { "Phone" } ?: "Phone"

    /**
     * Folders on the phone's storage with chord files in them, most files first: the top folders and two levels below
     * (Music/Akkoorden, Syncthing/Mark/Akkoorden). Android's own folder and folders starting with a dot are skipped. It
     * stops after [limit] folders or [maxMs], so a phone full of folders never keeps it waiting.
     */
    fun found(limit: Int = 4000, maxMs: Long = 2500): List<Pair<File, Int>> {
        val until = System.currentTimeMillis() + maxMs
        var seen = 0
        val out = mutableListOf<Pair<File, Int>>()
        fun walk(dir: File, depth: Int) {
            if (seen++ > limit || System.currentTimeMillis() > until) return
            val inside = dir.listFiles() ?: return
            val sheets = inside.count { it.isFile && !it.name.startsWith(".") && it.name.substringAfterLast('.', "").lowercase() in ChordMatch.extensions }
            if (sheets > 0) out += dir to sheets
            if (depth > 0) for (d in inside) if (d.isDirectory && !d.name.startsWith(".")) walk(d, depth - 1)
        }
        runCatching { storage.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") && it.name != "Android" }.forEach { walk(it, 2) } }
        return out.sortedByDescending { it.second }
    }

    /** A file in the folder: its name, ref and when it last changed. */
    data class Item(val name: String, val ref: String, val changed: Long)

    /** The files in the folder (not in subfolders): name and ref. */
    fun list(context: Context, folder: Uri? = tree): List<Pair<String, String>> = files(context, folder).map { it.name to it.ref }

    fun files(context: Context, folder: Uri? = tree): List<Item> {
        if (folder == null) return base(context).listFiles().orEmpty().filter { it.isFile }.map { Item(it.name, it.absolutePath, it.lastModified()) }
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

    /**
     * Writes a file: over [ref] when given (keeping what was there as a version first; the same text again writes nothing),
     * else a new one under [name] (a number added when the name is taken).
     */
    fun write(context: Context, ref: String?, name: String, text: String): String? = runCatching {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (ref != null) {
            val old = read(context, ref)
            if (old == text) return@runCatching ref
            if (old != null) keepVersion(context, ChordVersions.stem(nameOf(context, ref)), old)
            if (ref.startsWith("content:")) context.contentResolver.openOutputStream(ref.toUri(), "wt")?.use { it.write(bytes) } else File(ref).writeBytes(bytes)
            return@runCatching ref
        }
        val taken = list(context).map { it.first }.toSet()
        val free = uniqueName(name, taken)
        val folder = tree
        if (folder == null) {
            val file = File(base(context).apply { mkdirs() }, free)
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

    /** Takes a chord file away, keeping its last text as a version first, so History can bring it back. */
    fun delete(context: Context, ref: String) {
        runCatching {
            read(context, ref)?.let { keepVersion(context, ChordVersions.stem(nameOf(context, ref)), it) }
            if (ref.startsWith("content:")) DocumentsContract.deleteDocument(context.contentResolver, ref.toUri()) else File(ref).delete()
        }
    }

    private fun nameOf(context: Context, ref: String) = if (ref.startsWith("content:")) name(context, ref.toUri()) else File(ref).name

    /** A folder: in the app's own storage, or a document in the picked folder. */
    private sealed interface Dir {
        data class Plain(val file: File) : Dir
        data class Doc(val uri: Uri) : Dir
    }

    /** The versions folder of a chord file ([stem] is its name without .cho); made when [create]. */
    private fun versionsDir(context: Context, stem: String, create: Boolean): Dir? {
        val folder = tree
        if (folder == null) {
            val dir = File(File(base(context), ChordVersions.FOLDER), stem)
            if (create) dir.mkdirs()
            return if (dir.isDirectory) Dir.Plain(dir) else null
        }
        val root = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        val versions = child(context, folder, root, ChordVersions.FOLDER, create) ?: return null
        return child(context, folder, versions, stem, create)?.let { Dir.Doc(it) }
    }

    /** The folder called [name] in a folder of the picked tree; made when [create]. */
    private fun child(context: Context, tree: Uri, parent: Uri, name: String, create: Boolean): Uri? {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent))
        context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == name && c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        return if (create) DocumentsContract.createDocument(context.contentResolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, name) else null
    }

    private fun filesIn(context: Context, dir: Dir): List<Item> = when (dir) {
        is Dir.Plain -> dir.file.listFiles().orEmpty().filter { it.isFile }.map { Item(it.name, it.absolutePath, it.lastModified()) }
        is Dir.Doc -> {
            val folder = tree ?: return emptyList()
            val out = mutableListOf<Item>()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getDocumentId(dir.uri))
            context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
                while (c.moveToNext()) if (c.getString(2) != DocumentsContract.Document.MIME_TYPE_DIR) out += Item(c.getString(1), DocumentsContract.buildDocumentUriUsingTree(folder, c.getString(0)).toString(), 0L)
            }
            out
        }
    }

    /** The names of all versions folders (one per chord file that ever had a version). */
    fun versionStems(context: Context): List<String> = runCatching {
        val folder = tree
        if (folder == null) return File(base(context), ChordVersions.FOLDER).listFiles().orEmpty().filter { it.isDirectory }.map { it.name }
        val root = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        val versions = child(context, folder, root, ChordVersions.FOLDER, false) ?: return emptyList()
        val out = mutableListOf<String>()
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getDocumentId(versions))
        context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == DocumentsContract.Document.MIME_TYPE_DIR) out += c.getString(0)
        }
        out
    }.getOrDefault(emptyList())

    /** The versions of a chord file, newest first: name ("2026-11-30 14.05.12.cho") and ref. */
    fun versions(context: Context, stem: String): List<Item> = runCatching {
        val dir = versionsDir(context, stem, false) ?: return emptyList()
        val files = filesIn(context, dir).associateBy { it.name }
        ChordVersions.newestFirst(files.keys.toList()).mapNotNull { files[it] }
    }.getOrDefault(emptyList())

    /** Keeps a text as the newest version of a chord file, unless the newest version says the same. Past the limit the oldest go. */
    fun keepVersion(context: Context, stem: String, text: String, now: Long = System.currentTimeMillis()) {
        val dir = versionsDir(context, stem, true) ?: return
        val existing = filesIn(context, dir)
        val sorted = ChordVersions.newestFirst(existing.map { it.name }).mapNotNull { n -> existing.firstOrNull { it.name == n } }
        if (sorted.firstOrNull()?.let { read(context, it.ref) } == text) return
        val name = ChordVersions.newName(now, existing.map { it.name }.toSet())
        val bytes = text.toByteArray(Charsets.UTF_8)
        when (dir) {
            is Dir.Plain -> File(dir.file, name).writeBytes(bytes)
            is Dir.Doc -> DocumentsContract.createDocument(context.contentResolver, dir.uri, "application/octet-stream", name)?.let { made ->
                context.contentResolver.openOutputStream(made, "wt")?.use { it.write(bytes) }
            }
        }
        for (old in sorted.drop(ChordVersions.LIMIT - 1)) {
            runCatching { if (old.ref.startsWith("content:")) DocumentsContract.deleteDocument(context.contentResolver, old.ref.toUri()) else File(old.ref).delete() }
        }
    }

    /** Capo and transposition of every device, from the speelstand files in a picked folder (none in the app's own). */
    fun readPlays(context: Context): Map<String, PlayStates.State> = runCatching {
        path?.let { dir ->
            val files = File(dir, PlayStates.FOLDER).listFiles().orEmpty().filter { it.isFile && it.name.startsWith(PlayStates.PREFIX) && it.name.endsWith(".json") }.sortedBy { it.name }
            return PlayStates.merge(files.mapNotNull { runCatching { it.readText() }.getOrNull() }.map(PlayStates::decode))
        }
        val folder = tree ?: return emptyMap()
        val root = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
        val dir = child(context, folder, root, PlayStates.FOLDER, false) ?: return emptyMap()
        val files = filesIn(context, Dir.Doc(dir)).filter { it.name.startsWith(PlayStates.PREFIX) && it.name.endsWith(".json") }.sortedBy { it.name }
        PlayStates.merge(files.mapNotNull { read(context, it.ref) }.map(PlayStates::decode))
    }.getOrDefault(emptyMap())

    /** Writes this device's own speelstand file in a picked folder, only when it says something new. */
    fun writePlays(context: Context, states: Map<String, PlayStates.State>, device: String, id: String) {
        runCatching {
            val name = PlayStates.fileName(device, id)
            path?.let { dir ->
                val file = File(File(dir, PlayStates.FOLDER), name)
                if (file.isFile && PlayStates.decode(file.readText()) == states) return
                if (!file.isFile && states.isEmpty()) return
                file.parentFile?.mkdirs()
                file.writeBytes(PlayStates.encode(states, device).toByteArray(Charsets.UTF_8))
                return
            }
            val folder = tree ?: return
            val root = DocumentsContract.buildDocumentUriUsingTree(folder, DocumentsContract.getTreeDocumentId(folder))
            val existingDir = child(context, folder, root, PlayStates.FOLDER, false)
            val existing = existingDir?.let { d -> filesIn(context, Dir.Doc(d)).firstOrNull { it.name == name } }
            if (existing != null && PlayStates.decode(read(context, existing.ref).orEmpty()) == states) return
            if (existing == null && states.isEmpty()) return
            val bytes = PlayStates.encode(states, device).toByteArray(Charsets.UTF_8)
            val ref = existing?.ref?.toUri() ?: run {
                val dir = existingDir ?: child(context, folder, root, PlayStates.FOLDER, true) ?: return
                DocumentsContract.createDocument(context.contentResolver, dir, "application/octet-stream", name) ?: return
            }
            context.contentResolver.openOutputStream(ref, "wt")?.use { it.write(bytes) }
        }
    }
}
