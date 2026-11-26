package nl.markmaaktmedia.spotcopy

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp

/**
 * Connect to a device: what plays now on top with its volume, then this phone and the Sonos rooms on the Wi-Fi.
 * While a speaker plays, the other rooms can be added to its group (or taken out) with the round button.
 */
@Composable
fun DevicesSheet(onDone: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val audio = remember { context.getSystemService(android.media.AudioManager::class.java) }
    var phoneVolume by remember { mutableFloatStateOf(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) / audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).toFloat()) }
    androidx.compose.runtime.LaunchedEffect(Unit) { Sonos.discover() }
    val active = Sonos.active
    val volume = if (active != null) Sonos.volume / 100f else phoneVolume
    fun setVolume(v: Float) {
        if (active != null) Sonos.changeVolume((v * 100).toInt())
        else { phoneVolume = v; audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, (v * audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)).toInt(), 0) }
    }
    Sheet {
        Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(C.green.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                Icon(if (active == null) G.Phone else G.Speaker, 26.dp, C.green)
            }
            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                Txt("Current device", 12.5f, color = C.sub)
                Txt(Now.device, 18f, color = C.green, weight = Bold)
                Txt(if (active == null) Build.MODEL else "Sonos" + active.model.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty(), 13f, color = C.sub)
            }
        }
        Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(G.Speaker, 16.dp, C.sub)
            Spacer(Modifier.width(14.dp))
            Box(
                Modifier.weight(1f).height(24.dp)
                    .pointerInput(active) { detectTapGestures { setVolume((it.x / size.width).coerceIn(0f, 1f)) } }
                    .pointerInput(active) { detectHorizontalDragGestures { c, _ -> setVolume((c.position.x / size.width).coerceIn(0f, 1f)) } },
                contentAlignment = Alignment.CenterStart,
            ) {
                Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)))
                Box(Modifier.fillMaxWidth(volume.coerceAtLeast(0.01f)).height(4.dp).clip(CircleShape).background(Color.White))
                Box(Modifier.fillMaxWidth(volume.coerceAtLeast(0.03f)), contentAlignment = Alignment.CenterEnd) {
                    Box(Modifier.size(12.dp).clip(CircleShape).background(Color.White))
                }
            }
            Spacer(Modifier.width(14.dp))
            Txt("${(volume * 100).toInt()}", 13f, Modifier.width(24.dp), color = C.sub)
        }
        Txt("Select a device", 16f, Modifier.padding(start = 20.dp, top = 26.dp, bottom = 6.dp), weight = Bold)
        if (active != null) DeviceRow(G.Phone, PHONE, Build.MODEL, false) { Now.backToPhone(); onDone() }
        // One row per group (its coordinator), named after all its rooms.
        val groups = Sonos.speakers.groupBy { it.coordinator }.values.map { members -> members.firstOrNull { it.uuid == it.coordinator } ?: members.first() }
        groups.filter { it.coordinator != active?.uuid }.forEach { s ->
            val name = s.group.takeIf { it.size > 1 }?.joinToString(" + ") ?: s.name
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { DeviceRow(G.Speaker, name, "Sonos" + s.model.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty(), false) { Sonos.choose(s); onDone() } }
                if (active != null && s.group.size == 1) Box(Modifier.padding(end = 16.dp).size(40.dp).label("Add ${s.name} to the group").press(0.9f) { Sonos.join(s) }, contentAlignment = Alignment.Center) {
                    Icon(G.AddCircle, 22.5.dp, C.sub)
                }
            }
        }
        // Rooms in the group that plays now: take one out with the tick.
        if (active != null) Sonos.speakers.filter { it.coordinator == active.uuid && it.uuid != active.uuid }.forEach { m ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { DeviceRow(G.Speaker, m.name, "Sonos • in this group", true) {} }
                Box(Modifier.padding(end = 16.dp).size(40.dp).label("Take ${m.name} out of the group").press(0.9f) { Sonos.leave(m) }, contentAlignment = Alignment.Center) {
                    Icon(G.Check, 22.5.dp, C.green)
                }
            }
        }
        if (Sonos.speakers.isEmpty()) Txt(if (Sonos.searching) "Looking for speakers on this Wi-Fi" else "No speakers found on this Wi-Fi", 14f, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = C.sub)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun DeviceRow(icon: G, name: String, sub: String, grouped: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().press(0.98f, onClick).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Icon(icon, 24.dp, if (grouped) C.green else C.text) }
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Txt(name, 16f, color = if (grouped) C.green else C.text, weight = Medium)
            Txt(sub, 13f, color = C.sub)
        }
    }
}

/** Create: what you can start from scratch. */
@Composable
fun CreateSheet(onDone: () -> Unit) {
    Sheet {
        Spacer(Modifier.height(14.dp))
        CreateRow(G.Note, "Playlist", "Build a playlist with songs from this phone and Navidrome") { onDone(); Ask.open = Ask.Kind.NewPlaylist(emptyList()) }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun CreateRow(icon: G, title: String, sub: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().press(0.98f, onClick).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp).clip(CircleShape).background(Color(0xFF3E3E3E)), contentAlignment = Alignment.Center) { Icon(icon, 24.dp) }
        Column(Modifier.padding(start = 16.dp).weight(1f)) {
            Txt(title, 16f, weight = Bold)
            Spacer(Modifier.height(2.dp))
            Txt(sub, 13.5f, color = C.sub, lines = 2)
        }
    }
}

/** What the three dots open: one song, or a whole list. */
data class Menu(val item: Item? = null, val list: Collection? = null, val from: Ref? = null)

object Menus {
    var open by androidx.compose.runtime.mutableStateOf<Menu?>(null)
}

fun share(context: android.content.Context, text: String) {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
    context.startActivity(android.content.Intent.createChooser(send, null))
}

@Composable
fun MenuSheet(menu: Menu, open: (Ref) -> Unit, done: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val item = menu.item
    val list = menu.list
    Sheet {
        Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (item != null) Cover(item.album.cover, 48.dp, 3.dp) else if (list != null) ArtView(list.art, 48.dp, if (list.kind == Kind.Artist) 24.dp else 3.dp)
            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                Txt(item?.track?.title ?: list?.title.orEmpty(), 16f, weight = Bold)
                Txt(item?.track?.artistLine() ?: list?.subtitle.orEmpty(), 13.5f, color = C.sub)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.08f)))
        Spacer(Modifier.height(6.dp))
        if (item != null) {
            val liked = Now.liked(item)
            MenuRow(if (liked) G.Check else G.AddCircle, if (liked) "Remove from Liked Songs" else "Add to Liked Songs", if (liked) C.green else C.text) {
                Now.toggleLike(item); done()
            }
            MenuRow(G.Plus, "Add to playlist") { done(); Ask.open = Ask.Kind.AddTo(listOf(item.key)) }
            val mine = menu.from as? Ref.Playlist
            if (mine != null && Store.playlists.any { it.id == mine.id }) MenuRow(G.Close, "Remove from this playlist") { Store.removeFromPlaylist(mine.id, item.key); done() }
            MenuRow(G.Queue, "Add to queue") { Now.addToQueue(listOf(item)); done(); Toast.show("Added to queue") }
            MenuRow(G.Next, "Play next") { Now.playNext(listOf(item)); done(); Toast.show("Plays next") }
            MenuRow(G.Radio, "Go to song radio") { done(); open(Ref.Radio(item.key, song = true)) }
            MenuRow(G.Disc, "Go to album") { done(); open(Ref.AlbumOf(item.album.id)) }
            MenuRow(G.Person, "Go to artist") { done(); open(Ref.Artist(item.album.artist)) }
            MenuRow(G.Share, "Share") { done(); share(context, "${item.track.title} by ${item.track.artistLine()}") }
        } else if (list != null) {
            if (list.kind == Kind.Album) MenuRow(G.Person, "Go to artist") { done(); open(Ref.Artist(list.owner)) }
            if (list.kind == Kind.Artist) MenuRow(G.Radio, "Go to artist radio") { done(); open(Ref.Radio(list.title, song = false)) }
            if (list.items.isNotEmpty() && list.kind != Kind.Artist) {
                MenuRow(G.Plus, "Add to playlist") { done(); Ask.open = Ask.Kind.AddTo(list.items.map { it.key }) }
                MenuRow(G.Queue, "Add to queue") { Now.addToQueue(list.items); done(); Toast.show("Added to queue") }
            }
            (list.ref as? Ref.Playlist)?.let { r ->
                MenuRow(G.Note, "Rename") { done(); Ask.open = Ask.Kind.Rename(r.id) }
                MenuRow(G.Close, "Delete playlist") { done(); Ask.open = Ask.Kind.Delete(r.id) }
            }
            MenuRow(G.Share, "Share") { done(); share(context, if (list.kind == Kind.Album) "${list.title} by ${list.owner}" else list.title) }
        }
    }
}

@Composable
private fun MenuRow(icon: G, label: String, tint: Color = C.text, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(52.dp).press(0.98f, onClick).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) { Icon(icon, 22.dp, tint, back = C.sheet) }
        Txt(label, 16f, Modifier.padding(start = 16.dp), weight = Medium)
    }
}
