package nl.markmaaktmedia.spotcopy

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.InputStream

/** "feat." and the like between artists in a tag: what follows is a featured artist. */
private val FEAT = Regex("(?i)\\s+(?:feat\\.?|ft\\.?|featuring)\\s+")

/**
 * A song's artists that have a page here (an artist page shows their albums, so only those), in the order the tags
 * name them, then the album's artist. Parts of a name like "A & B" count only when they have a page of their own.
 */
fun songArtists(item: Item): List<String> {
    val named = item.track.artist.split(";").flatMap { it.split(FEAT) }.map { it.trim() }.filter { it.isNotEmpty() }
    val withParts = named.flatMap { n -> listOf(n) + n.split(", ", " & ", " and ", " x ").map { it.trim() } }
    return (withParts + item.album.artist).filter { it.isNotEmpty() }.distinct().filter { Lib.albumsBy(it).isNotEmpty() }
}

/**
 * "Go to artist" for a song with more than one (Spotify asks which): each with its round picture and name. The title
 * is a guess at Spotify's wording.
 */
@Composable
fun ArtistsSheet(key: String, open: (Ref) -> Unit, done: () -> Unit) {
    val item = Lib.item(key) ?: Now.queue.firstOrNull { it.key == key } ?: return
    Txt("Choose artist", 18f, Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp), weight = Bold)
    songArtists(item).forEach { name ->
        Row(
            Modifier.fillMaxWidth().height(64.dp).press(0.98f) { done(); open(Ref.Artist(name)) }.padding(horizontal = 16.4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(Lib.cover(name), 48.dp, 24.dp)
            Txt(name, 16f, Modifier.padding(start = 14.dp))
        }
    }
    Spacer(Modifier.height(8.dp))
}

/**
 * Who made a song, for Spotify's Credits card: the artists from the tags ("feat." makes a featured artist), and the
 * composer, lyricist, writer and producer where the file on this phone or the Navidrome server names them. Looked up
 * once per song, in the background; until then the artists from the tags show.
 */
object Credits {
    class Person(val name: String, val roles: List<String>)

    private val known = mutableStateMapOf<String, List<Person>>()
    private val asked = mutableSetOf<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    fun of(context: Context, item: Item): List<Person> {
        if (asked.add(item.key)) {
            val app = context.applicationContext
            scope.launch {
                val found = withContext(Dispatchers.IO) { runCatching { look(app, item) }.getOrNull() }
                if (!found.isNullOrEmpty()) known[item.key] = people(item, found)
            }
        }
        return known[item.key] ?: people(item, emptyMap())
    }

    /** Spotify's names for the roles, in the order its credits list them: performers, writers, producers. */
    private val ROLES = linkedMapOf(
        "composer" to "Composer", "lyricist" to "Lyricist", "writer" to "Writer",
        "producer" to "Producer", "arranger" to "Arranger", "conductor" to "Conductor", "remixer" to "Remixer",
    )

    private fun people(item: Item, found: Map<String, List<String>>): List<Person> {
        val roles = LinkedHashMap<String, MutableList<String>>()
        fun add(name: String, role: String) {
            val n = name.trim().takeIf { it.isNotEmpty() } ?: return
            val at = roles.keys.firstOrNull { it.equals(n, ignoreCase = true) } ?: n
            val list = roles.getOrPut(at) { mutableListOf() }
            if (role !in list) list += role
        }
        // From the artist tag: "A; B feat. C" is A and B, with C featured.
        val parts = item.track.artist.split(";").map { it.split(FEAT).map(String::trim).filter(String::isNotEmpty) }
        val featured = parts.flatMap { it.drop(1) }
        val main = found["artist"]?.filter { a -> featured.none { it.equals(a, ignoreCase = true) } }?.ifEmpty { null } ?: parts.mapNotNull { it.firstOrNull() }
        main.forEach { add(it, "Main Artist") }
        featured.forEach { add(it, "Featured Artist") }
        ROLES.forEach { (key, label) -> found[key].orEmpty().forEach { add(it, label) } }
        return roles.map { (name, r) -> Person(name, r) }
    }

    private suspend fun look(context: Context, item: Item): Map<String, List<String>> = when {
        item.key.startsWith("nd:") -> if (Prefs.offline) emptyMap() else Navidrome.song(item)?.let(::fromServer).orEmpty()
        item.key.startsWith("local:") -> fromFile(context, item)
        else -> emptyMap()
    }

    /** OpenSubsonic, as Navidrome sends it: the song's artists and its contributors with their roles. */
    private fun fromServer(s: org.json.JSONObject): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        fun add(role: String, name: String?) { val n = name?.trim()?.takeIf { it.isNotEmpty() } ?: return; val l = out.getOrPut(role) { mutableListOf() }; if (n !in l) l += n }
        s.optJSONArray("artists")?.let { a -> for (i in 0 until a.length()) add("artist", a.optJSONObject(i)?.optString("name")) }
        s.optJSONArray("contributors")?.let { a ->
            for (i in 0 until a.length()) {
                val c = a.optJSONObject(i) ?: continue
                val role = c.optString("role").lowercase()
                if (role in ROLES) add(role, c.optJSONObject("artist")?.optString("name"))
            }
        }
        if ("composer" !in out) s.optString("displayComposer").split(";", " • ", " / ").forEach { add("composer", it) }
        return out
    }

    /** The file's own tags: FLAC's Vorbis comments or an MP3's ID3v2 frames; for other files what Android reads of them. */
    private fun fromFile(context: Context, item: Item): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        fun add(role: String, value: String) {
            value.split('\u0000', ';').map { it.trim() }.filter { it.isNotEmpty() }.forEach { v -> val l = out.getOrPut(role) { mutableListOf() }; if (v !in l) l += v }
        }
        val uri = Uri.parse(item.track.uri)
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { raw ->
                val input = DataInputStream(raw.buffered())
                val head = ByteArray(4)
                input.readFully(head)
                when {
                    head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte() -> id3(input, head[3].toInt(), ::add)
                    String(head, Charsets.US_ASCII) == "fLaC" -> flac(input, ::add)
                }
            }
        }
        if (out.keys.none { it in ROLES }) runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(context, uri)
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER)?.let { add("composer", it) }
                r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_WRITER)?.let { add("writer", it) }
            } finally { r.release() }
        }
        return out
    }

    private val VORBIS = mapOf(
        "ARTISTS" to "artist", "COMPOSER" to "composer", "LYRICIST" to "lyricist", "WRITER" to "writer", "SONGWRITER" to "writer",
        "PRODUCER" to "producer", "ARRANGER" to "arranger", "CONDUCTOR" to "conductor", "REMIXER" to "remixer",
    )
    private val ID3 = mapOf("TCOM" to "composer", "TEXT" to "lyricist", "TPE3" to "conductor", "TPE4" to "remixer")
    private val TXXX = mapOf(
        "ARTISTS" to "artist", "PRODUCER" to "producer", "WRITER" to "writer", "SONGWRITER" to "writer",
        "ARRANGER" to "arranger", "LYRICIST" to "lyricist", "COMPOSER" to "composer",
    )
    /** Roles in ID3's list of people involved (TIPL, IPLS). */
    private val PEOPLE = mapOf("producer" to "producer", "co-producer" to "producer", "arranger" to "arranger")

    /** The Vorbis comments of a FLAC file. More than one ARTIST comment (and no ARTISTS) also names the artists. */
    private fun flac(input: DataInputStream, add: (String, String) -> Unit) {
        while (true) {
            val header = input.readUnsignedByte()
            val length = (input.readUnsignedByte() shl 16) or (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
            if (header and 0x7F == 4) {
                val block = ByteArray(length)
                input.readFully(block)
                val artist = mutableListOf<String>()
                var artists = false
                var p = 0
                val vendor = le(block, p); p += 4 + vendor
                val count = if (p + 4 <= block.size) le(block, p) else 0
                p += 4
                for (k in 0 until count) {
                    if (p + 4 > block.size) break
                    val n = le(block, p); p += 4
                    if (n < 0 || p + n > block.size) break
                    val comment = String(block, p, n, Charsets.UTF_8); p += n
                    val key = comment.substringBefore("=").uppercase()
                    val value = comment.substringAfter("=", "")
                    if (key == "ARTIST") artist += value
                    if (key == "ARTISTS") artists = true
                    VORBIS[key]?.let { add(it, value) }
                }
                if (!artists && artist.size > 1) artist.forEach { add("artist", it) }
                return
            }
            skip(input, length.toLong())
            if (header and 0x80 != 0) return
        }
    }

    /** The credit frames of an ID3v2.3 or 2.4 tag, skipping the rest (pictures included) without reading it. */
    private fun id3(input: DataInputStream, version: Int, add: (String, String) -> Unit) {
        if (version != 3 && version != 4) return
        input.readUnsignedByte() // revision
        val flags = input.readUnsignedByte()
        var left = syncsafe(input.readInt())
        if (flags and 0x40 != 0) {
            val ext = input.readInt()
            val rest = if (version == 4) syncsafe(ext) - 4 else ext
            skip(input, rest.toLong()); left -= 4 + rest
        }
        val artist = mutableListOf<String>()
        var artists = false
        while (left >= 10) {
            val name = ByteArray(4)
            input.readFully(name)
            if (name[0].toInt() == 0) break
            val id = String(name, Charsets.ISO_8859_1)
            val raw = input.readInt()
            val length = if (version == 4) syncsafe(raw) else raw
            input.readUnsignedShort() // frame flags
            left -= 10
            if (length <= 0 || length > left) break
            left -= length
            val wanted = id in ID3 || id == "TXXX" || id == "TIPL" || id == "IPLS" || id == "TPE1"
            if (!wanted || length > 1 shl 16) { skip(input, length.toLong()); continue }
            val data = ByteArray(length)
            input.readFully(data)
            val texts = decode(data)
            when (id) {
                "TXXX" -> TXXX[texts.firstOrNull()?.uppercase().orEmpty()]?.let { role -> if (role == "artist") artists = true; texts.drop(1).forEach { add(role, it) } }
                "TIPL", "IPLS" -> texts.chunked(2).forEach { pair -> if (pair.size == 2) PEOPLE[pair[0].lowercase()]?.let { add(it, pair[1]) } }
                "TPE1" -> artist += texts.filter { it.isNotEmpty() }
                else -> ID3[id]?.let { role -> texts.forEach { add(role, it) } }
            }
        }
        if (!artists && artist.size > 1) artist.forEach { add("artist", it) }
    }

    /** An ID3 text frame: its encoding byte, then one or more texts split by nulls. */
    private fun decode(data: ByteArray): List<String> {
        if (data.size < 2) return emptyList()
        val charset = when (data[0].toInt()) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
        return String(data, 1, data.size - 1, charset).split('\u0000').map { it.trim().trimStart('﻿') }.dropLastWhile { it.isEmpty() }
    }

    private fun skip(input: InputStream, n: Long) { var left = n; while (left > 0) { val s = input.skip(left); if (s <= 0) { if (input.read() < 0) return; left-- } else left -= s } }
    private fun le(b: ByteArray, p: Int) = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or ((b[p + 2].toInt() and 0xFF) shl 16) or ((b[p + 3].toInt() and 0xFF) shl 24)
    private fun syncsafe(v: Int) = ((v shr 24) and 0x7F shl 21) or ((v shr 16) and 0x7F shl 14) or ((v shr 8) and 0x7F shl 7) or (v and 0x7F)
}

/**
 * Spotify's Credits card under the other cards in the player: "Credits", then the first three people with their roles
 * under their names (tap one with a page here to go there), and "Show all" for the rest. Spotify's Follow buttons are
 * left out, as Mark has no following.
 */
@Composable
fun CreditsCard(item: Item, open: (Ref) -> Unit) {
    val people = Credits.of(LocalContext.current, item)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.08f)).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("Credits", 16f, Modifier.weight(1f), weight = Bold)
            if (people.size > 3) Txt("Show all", 13f, Modifier.label("Show all credits").press(0.95f) { Ask.open = Ask.Kind.Credits(item.key) }, weight = Bold)
        }
        people.take(3).forEach { p ->
            Spacer(Modifier.height(14.dp))
            CreditRow(p, p.roles, open, Color.White.copy(alpha = 0.7f))
        }
    }
}

@Composable
private fun CreditRow(p: Credits.Person, roles: List<String>, open: (Ref) -> Unit, sub: Color, before: () -> Unit = {}) {
    val page = Lib.albumsBy(p.name).isNotEmpty()
    Column(Modifier.fillMaxWidth().then(if (page) Modifier.press(0.98f) { before(); open(Ref.Artist(p.name)) } else Modifier)) {
        Txt(p.name, 16f)
        Txt(roles.joinToString(", "), 13.5f, color = sub)
    }
}

/** All of a song's credits, grouped as Spotify's: performed by, written by, produced by. */
@Composable
fun CreditsSheet(key: String, open: (Ref) -> Unit, done: () -> Unit) {
    val item = Lib.item(key) ?: Now.queue.firstOrNull { it.key == key } ?: return
    val people = Credits.of(LocalContext.current, item)
    Txt("Credits", 18f, Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp), weight = Bold)
    Txt(item.track.title, 14f, Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp), color = C.sub)
    Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
        listOf(
            "Performed by" to setOf("Main Artist", "Featured Artist"),
            "Written by" to setOf("Composer", "Lyricist", "Writer"),
            "Produced by" to setOf("Producer", "Arranger", "Conductor", "Remixer"),
        ).forEach { (head, kinds) ->
            val inIt = people.filter { p -> p.roles.any { it in kinds } }
            if (inIt.isEmpty()) return@forEach
            Txt(head, 16f, Modifier.padding(start = 20.dp, top = 20.dp, bottom = 4.dp), weight = Bold)
            inIt.forEach { p ->
                Box(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) { CreditRow(p, p.roles.filter { it in kinds }, open, C.sub, before = done) }
            }
        }
    }
}
