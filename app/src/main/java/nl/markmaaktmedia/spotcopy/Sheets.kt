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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
 * Connect to a device. What plays now on top with its volume (the group's when rooms play together), then this phone
 * and the Sonos rooms. As in PixelPlayer: tap a room to play there, tap more rooms to add them to the group (a tick
 * shows where it plays) and tap again to take one out; each room in a group gets its own volume under it. The dots
 * next to a room: Play here, Group rooms, Add to favourites.
 */
@Composable
fun DevicesSheet(onDone: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val audio = remember { context.getSystemService(android.media.AudioManager::class.java) }
    val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
    var phoneVolume by remember { mutableFloatStateOf(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) / max.toFloat()) }
    androidx.compose.runtime.LaunchedEffect(Unit) { Sonos.readVolumes(); Sonos.discover() }
    val active = Sonos.active
    val members = Sonos.members
    val grouped = members.size > 1
    Store.favTick
    val favs = Store.sonosFavs()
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
        // One volume on top: the phone's, the room's, or the whole group's (every room in proportion).
        VolumeBar(
            when { active == null -> phoneVolume; grouped -> Sonos.groupVolume / 100f; else -> Sonos.volume / 100f },
            Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp),
        ) { v ->
            when {
                active == null -> { phoneVolume = v; audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, (v * max).toInt(), 0) }
                grouped -> Sonos.setGroupVolume((v * 100).toInt())
                else -> Sonos.changeVolume((v * 100).toInt())
            }
        }
        Txt("Select a device", 16f, Modifier.padding(start = 20.dp, top = 26.dp, bottom = 6.dp), weight = Bold)
        // The list scrolls inside the sheet, so the sheet never grows past most of the screen.
        Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
        DeviceRow(G.Phone, PHONE, null, on = active == null) { if (active != null) { Now.backToPhone(); onDone() } }
        val rooms = Sonos.speakers.sortedWith(compareByDescending<Speaker> { it.uuid in favs }.thenBy { it.name })
        rooms.forEach { room ->
            val inGroup = members.any { it.uuid == room.uuid }
            DeviceRow(
                G.Speaker, room.name, null,
                on = inGroup, more = { Ask.open = Ask.Kind.Room(room.uuid) },
            ) {
                when {
                    active == null -> Sonos.choose(room)
                    !inGroup -> Sonos.join(room)
                    grouped && room.uuid != active.uuid -> Sonos.leave(room)
                    grouped -> Toast.show("Take the other rooms out first, or choose Play here on one of them")
                }
            }
            if (inGroup && grouped) VolumeBar((Sonos.volumes[room.uuid] ?: Sonos.volume) / 100f, Modifier.padding(start = 74.dp, end = 20.dp, bottom = 6.dp)) {
                Sonos.setRoomVolume(room, (it * 100).toInt())
            }
        }
        if (Sonos.speakers.isEmpty()) Txt(if (Sonos.searching) "Looking for speakers on this Wi-Fi" else "No speakers found on this Wi-Fi", 14f, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = C.sub)
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** A volume line with a knob, as the one in the player: tap or drag. */
@Composable
private fun VolumeBar(value: Float, modifier: Modifier = Modifier, onChange: (Float) -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(G.Speaker, 16.dp, C.sub)
        Spacer(Modifier.width(14.dp))
        Box(
            Modifier.weight(1f).height(24.dp)
                .pointerInput(Unit) { detectTapGestures { onChange((it.x / size.width).coerceIn(0f, 1f)) } }
                .pointerInput(Unit) { detectHorizontalDragGestures { c, _ -> onChange((c.position.x / size.width).coerceIn(0f, 1f)) } },
            contentAlignment = Alignment.CenterStart,
        ) {
            Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)))
            Box(Modifier.fillMaxWidth(value.coerceIn(0.01f, 1f)).height(4.dp).clip(CircleShape).background(Color.White))
            Box(Modifier.fillMaxWidth(value.coerceIn(0.03f, 1f)), contentAlignment = Alignment.CenterEnd) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(Color.White))
            }
        }
        Spacer(Modifier.width(14.dp))
        Txt("${(value * 100).toInt()}", 13f, Modifier.width(26.dp), color = C.sub)
    }
}

/** The dots next to a room. */
@Composable
fun RoomSheet(uuid: String, done: () -> Unit) {
    val room = Sonos.speakers.firstOrNull { it.uuid == uuid } ?: return
    val fav = uuid in Store.sonosFavs()
    Row(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF333333)), contentAlignment = Alignment.Center) { Icon(G.Speaker, 24.dp) }
        Column(Modifier.padding(start = 14.dp)) {
            Txt(room.name, 16f, weight = Bold)
            Txt("Sonos" + room.model.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty(), 13.5f, color = C.sub)
        }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF3F3F3F)))
    Spacer(Modifier.height(6.dp))
    MenuRow(G.Speaker, "Play here") { done(); Sonos.choose(room); if (Sonos.members.size > 1) Sonos.members.filter { it.uuid != room.uuid }.forEach(Sonos::leave) }
    if (Sonos.active != null && Sonos.members.none { it.uuid == uuid }) MenuRow(G.AddCircle, "Group rooms") { done(); Sonos.join(room) }
    MenuRow(if (fav) G.Check else G.Heart, if (fav) "Remove from favourites" else "Add to favourites") { done(); Store.toggleSonosFav(uuid) }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun DeviceRow(icon: G, name: String, sub: String?, on: Boolean, more: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp).press(0.98f, onClick).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Icon(icon, 24.dp, if (on) C.green else C.sub) }
        Column(Modifier.padding(start = 14.dp).weight(1f)) {
            Txt(name, 16f, color = if (on) C.green else C.text, weight = Medium)
            if (sub != null) Txt(sub, 13f, color = C.sub)
        }
        if (on) Icon(G.Tick, 14.dp, C.green, Modifier.padding(end = 6.dp))
        if (more != null) Box(Modifier.size(44.dp).label("More for $name").press(0.9f, more), contentAlignment = Alignment.Center) { Icon(G.MoreVert, 17.5.dp, C.sub) }
        else Spacer(Modifier.width(44.dp))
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
        Box(Modifier.size(56.dp).clip(CircleShape).background(Color(0xFF3E3E3E)), contentAlignment = Alignment.Center) { Icon(icon, 24.dp, C.sub) }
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
        // The line under the header as on Spotify's sheet: #3F3F3F on #1F1F1F.
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF3F3F3F)))
        Spacer(Modifier.height(6.dp))
        if (item != null) {
            val liked = Now.liked(item)
            Row(Modifier.fillMaxWidth().height(56.dp).press(0.98f) { Now.toggleLike(item); done() }.padding(start = 16.4.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { LikedCover(24.dp, 2.3.dp) }
                Txt(if (liked) "Remove from Liked Songs" else "Add to Liked Songs", 16f, Modifier.padding(start = 12.6.dp))
            }
            MenuRow(G.AddCircle, "Add to playlist") { done(); Ask.open = Ask.Kind.AddTo(listOf(item.key)) }
            // Only inside one of your own playlists: take the song out of it again.
            val mine = menu.from as? Ref.Playlist
            if (mine != null && Lists.canChange(mine.id)) MenuRow(G.Close, "Remove from this playlist") { Lists.remove(mine.id, item); done() }
            MenuRow(G.AddQueue, "Add to queue") { Now.addToQueue(listOf(item)); done(); Toast.show("Added to queue") }
            MenuRow(G.Disc, "Go to album") { done(); open(Ref.AlbumOf(item.album.id)) }
            MenuRow(G.Person, "Go to artist") { done(); open(Ref.Artist(item.album.artist)) }
            MenuRow(G.Share, "Share") { done(); share(context, "${item.track.title} by ${item.track.artistLine()}") }
            SleepRow { done(); Ask.open = Ask.Kind.Sleep }
        } else if (list != null) {
            if (list.kind == Kind.Album) MenuRow(G.Person, "Go to artist") { done(); open(Ref.Artist(list.owner)) }
            if (list.kind == Kind.Artist) MenuRow(G.Radio, "Go to artist radio") { done(); open(Ref.Radio(list.title, song = false)) }
            if (list.items.isNotEmpty() && list.kind != Kind.Artist) {
                MenuRow(G.AddCircle, "Add to playlist") { done(); Ask.open = Ask.Kind.AddTo(list.items.map { it.key }) }
                MenuRow(G.AddQueue, "Add to queue") { Now.addToQueue(list.items); done(); Toast.show("Added to queue") }
            }
            (list.ref as? Ref.Playlist)?.takeIf { Lists.canChange(it.id) }?.let { r ->
                MenuRow(G.Note, "Rename") { done(); Ask.open = Ask.Kind.Rename(r.id) }
                MenuRow(G.Close, "Delete playlist") { done(); Ask.open = Ask.Kind.Delete(r.id) }
            }
            MenuRow(G.Share, "Share") { done(); share(context, if (list.kind == Kind.Album) "${list.title} by ${list.owner}" else list.title) }
        }
    }
}

@Composable
private fun MenuRow(icon: G, label: String, tint: Color = C.sub, onClick: () -> Unit) {
    // As measured on Spotify's sheet: rows of 56 dp, the icon centred 28.4 dp in, the label from 53 dp, 16 sp;
    // the icon #B3B3B3, a step greyer than the white label.
    Row(Modifier.fillMaxWidth().height(56.dp).press(0.98f, onClick).padding(start = 16.4.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { Icon(icon, 22.dp, tint, back = C.sheet) }
        Txt(label, 16f, Modifier.padding(start = 12.6.dp))
    }
}

/** The sleep timer row: shows the time left in green while it runs. */
@Composable
private fun SleepRow(onClick: () -> Unit) {
    val left = Sleep.label()
    Row(Modifier.fillMaxWidth().height(56.dp).press(0.98f, onClick).padding(start = 16.4.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { Icon(G.Moon, 24.dp, if (left != null) C.green else C.sub, back = C.sheet) }
        Txt(if (left != null) "Sleep timer: $left" else "Sleep timer", 16f, Modifier.padding(start = 12.6.dp), color = if (left != null) C.green else C.text)
    }
}

/** Spotify's sleep timer choices, and a way to turn it off while it runs. */
@Composable
fun SleepSheet(done: () -> Unit) {
    Txt("Sleep timer", 18f, Modifier.padding(start = 20.dp, top = 18.dp, bottom = 8.dp), weight = Bold)
    if (Sleep.on) Row(Modifier.fillMaxWidth().height(52.dp).press(0.98f) { Sleep.off(); done(); Toast.show("Sleep timer is off") }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt("Turn off timer", 16f, color = C.green, weight = Medium)
        Spacer(Modifier.weight(1f))
        Txt(Sleep.label().orEmpty(), 14f, color = C.sub)
    }
    listOf(5, 10, 15, 30, 45, 60).forEach { m ->
        Row(Modifier.fillMaxWidth().height(52.dp).press(0.98f) { Sleep.start(m); done(); Toast.show("Your sleep timer is set") }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(if (m == 60) "1 hour" else "$m minutes", 16f, weight = Medium)
        }
    }
    Row(Modifier.fillMaxWidth().height(52.dp).press(0.98f) { Sleep.endOfTrack(); done(); Toast.show("Stops at the end of this song") }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt("End of track", 16f, weight = Medium)
    }
    Spacer(Modifier.height(8.dp))
}
