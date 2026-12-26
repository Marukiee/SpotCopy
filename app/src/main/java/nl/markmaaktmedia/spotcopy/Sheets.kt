package nl.markmaaktmedia.spotcopy

import androidx.compose.ui.graphics.graphicsLayer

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
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.foundation.layout.fillMaxSize

/** Whether Spotify's Connect sheet is open; the speaker menu goes back to it. */
object Connect {
    var open by androidx.compose.runtime.mutableStateOf(false)
    /** Coming back from a room's sheet: Connect opens where it stood (height and scroll), not at its usual place. */
    var keepPlace = false
    /** Opens a settings page from a sheet (set by the app). */
    var settings: (Section) -> Unit = {}
}

private val Card = Color(0xFF2A2A2A)

/**
 * Connect to a device, laid out as Spotify's sheet (measured on the phone): "Connect", a card with the device playing
 * now (green song line and icon, and its volume when it is a speaker), then this phone and the Sonos rooms, each with
 * dots for its menu. As in PixelPlayer: tap a room to play there, tap more rooms to add them to the group (a tick
 * shows where it plays) and tap again to take one out; each room in a group gets its own volume under it. At the
 * bottom Find Bluetooth devices and Add a speaker, where Spotify has Jam.
 */
@Composable
fun ConnectSheet(open: Boolean, onClose: () -> Unit, onQuality: () -> Unit = {}) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val audio = remember { context.getSystemService(android.media.AudioManager::class.java) }
    val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
    var phoneVolume by remember { mutableFloatStateOf(audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) / max.toFloat()) }
    // Phones with PixelPlayer as remote player are found over Bluetooth, which Android lets an app use once allowed.
    val allowBluetooth = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { if (it) Remote.lookAgain() }
    androidx.compose.runtime.LaunchedEffect(open) {
        if (open) { Sonos.readVolumes(); Sonos.discover() }
        Remote.look(open)
        JamNearby.look(open)
        if (open && Remote.needsPermission(context)) allowBluetooth.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
    }
    // While Connect is open, a regrouping made in the Sonos app shows up within a few seconds, and what the other speakers
    // play (another app, the Sonos app, the radio, the TV) is read when it opens and every few seconds after (reads only).
    androidx.compose.runtime.LaunchedEffect(open) {
        if (!open) return@LaunchedEffect
        Sonos.readOthers()
        while (true) { kotlinx.coroutines.delay(3000); Sonos.reread(); Sonos.readOthers() }
    }
    // A speaker that plays something else asks first: keep that playing, or play your own music there. Its choice opens
    // under its row; one at a time, and back closes it.
    var choice by remember(open) { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(open && choice != null) { choice = null }
    // Back from a room's sheet Connect stands where it was; opened anew it starts at its usual place, scrolled to the top.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val keep = remember(open) { Connect.keepPlace }
    androidx.compose.runtime.LaunchedEffect(open) { if (open) { if (!keep) listState.scrollToItem(0); Connect.keepPlace = false } }
    PullSheet(open, onClose, top = 0.30f, keepPlace = keep, bottom = { ConnectTiles(context) }) { pull ->
        val active = Sonos.active
        val members = Sonos.members
        val grouped = members.size > 1
        Store.favTick
        val favs = Store.sonosFavs()
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(64.dp).then(pull.head)) {
                Box(Modifier.align(Alignment.TopCenter).padding(top = 9.9.dp).size(36.2.dp, 4.2.dp).clip(CircleShape).background(Color(0xFF636363)))
                Txt("Connect", 20f, Modifier.padding(start = 20.dp, top = 32.dp), weight = Bold)
            }
            androidx.compose.foundation.lazy.LazyColumn(
                Modifier.weight(1f).nestedScroll(pull.nested), state = listState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 120.dp),
            ) {
                item {
                    // The device playing now: Spotify's card.
                    Column(Modifier.padding(horizontal = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Card).padding(start = 16.dp, top = 16.dp, bottom = 16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Row(
                                    // A group opens its own sheet with its rooms, each with its volume and dots (Mark), a room its menu.
                                    Modifier.then(if (active != null) Modifier.press(0.97f) { Connect.keepPlace = true; onClose(); Ask.open = Ask.Kind.Room(active.uuid, group = grouped) } else Modifier),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Txt(Now.device, 24f, Modifier.weight(1f, fill = false), weight = Bold)
                                    // Spotify's grey tag with the quality you hear, also on a speaker or another phone (Spotify shows it for
                                    // every device). On this phone it and its arrow lead to the quality; on a speaker the row leads to the room.
                                    val onPhone = active == null && Remote.active == null
                                    // A taken-over speaker plays what someone else put on it, in a quality this app doesn't know.
                                    if (!Follow.on) Row(
                                        Modifier.padding(start = 9.1.dp).then(if (onPhone) Modifier.press(0.95f) { onClose(); Ask.open = Ask.Kind.PhoneQuality } else Modifier),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(Modifier.height(18.7.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFF404040)).padding(horizontal = 3.dp), contentAlignment = Alignment.Center) {
                                            Txt(qualityTag(), 11f, color = C.sub, weight = Bold)
                                        }
                                        if (onPhone) { Spacer(Modifier.width(10.dp)); Icon(G.Chevron, 15.dp, C.sub, back = Card) }
                                    }
                                    if (active != null) { Spacer(Modifier.width(10.dp)); Icon(G.Chevron, 15.6.dp) }
                                }
                                Spacer(Modifier.height(8.dp))
                                Now.item?.let { Txt("${it.track.title} \u00b7 ${it.track.artistLine()}", 14f, color = C.green) }
                                if (Remote.reconnecting) Txt("Reconnecting", 13f, Modifier.padding(top = 4.dp), color = C.sub)
                            }
                            Box(Modifier.padding(start = 12.dp, end = 26.dp, bottom = 6.dp)) {
                                Icon(if (Jam.guest) G.Person else if (active == null) G.DevicePhone else if (grouped || active.paired) G.DeviceGroup else G.DeviceSpeaker, 40.4.dp, C.green, back = Card)
                            }
                        }
                        // A speaker's volume (the whole group's, every room in proportion); the phone uses its own buttons.
                        if (active != null) VolumeBar(if (grouped) Sonos.groupVolume / 100f else Sonos.volume / 100f, Modifier.padding(top = 14.dp, end = 16.dp)) { v ->
                            if (grouped) Sonos.setGroupVolume((v * 100).toInt()) else Sonos.changeVolume((v * 100).toInt())
                        }
                        // A phone playing as remote player: its media volume.
                        if (Remote.active != null) VolumeBar(Remote.volume / 100f, Modifier.padding(top = 14.dp, end = 16.dp)) { Remote.changeVolume((it * 100).toInt()) }
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
                // The Jam you host, or the one you're in: its sheet, with who is in it (and leaving or ending it).
                if (Jam.guest || JamHost.on) item(key = "jam") {
                    // The card above already names a Jam you're in: here who is in it, not its name again.
                    val others = if (JamHost.on) JamHost.guests.map { it.who } else Jam.people.filter { it.gid != Jam.you }.map { it.who }
                    DeviceRow(G.Person, if (JamHost.on) "Your Jam" else "In this Jam", on = false,
                        sub = when (others.size) { 0 -> "Only you so far"; 1 -> "You and ${others[0]}"; 2 -> "You, ${others[0]} and ${others[1]}"; else -> "You, ${others[0]} and ${others.size - 1} more" }) {
                        Connect.keepPlace = true; onClose(); Ask.open = Ask.Kind.Jam
                    }
                }
                // Jams on this Wi-Fi: tap one to ask to join (tap again while waiting to stop asking).
                if (!Jam.guest && !JamHost.on) Jam.nearby.filter { it.jam != null }.forEach { n ->
                    item(key = "jam-" + n.key) {
                        val waiting = Jam.waiting?.key == n.key
                        DeviceRow(G.Person, Jam.title(n.who), on = false, sub = if (waiting) "Waiting for ${n.who} to let you in" else "${n.name.ifBlank { n.who }} \u00b7 ${jamApp(n.app)}") {
                            if (waiting) Jam.leave() else Jam.join(n)
                        }
                    }
                }
                if (!Now.onPhone) item(key = "phone") {
                    DeviceRow(G.DevicePhone, PHONE, on = false) { Now.backToPhone(); onClose() }
                }
                // Phones with PixelPlayer as remote player: tap one to play the queue there.
                Remote.devices.forEach { phone ->
                    item(key = phone.key) {
                        // Busy means PixelPlayer there already plays for something else (PixelPlayer on this phone, another
                        // phone or app): "In use", not "Unavailable" (Mark).
                        if (phone.busy) DeviceRow(G.DevicePhone, phone.name, on = false, note = "In use") {
                            Toast.show("PixelPlayer on ${phone.name} is playing for another phone or app")
                            Remote.lookAgain()
                        }
                        else {
                            // A phone playing its own music shows what it plays, and a tap offers the same choice as a room
                            // that plays something else: follow it as it plays, or your own music there (Mark, 2026-12-10).
                            val own = if (Remote.active?.key == phone.key) null else Remote.others[phone.key]
                            Column {
                                DeviceRow(G.DevicePhone, phone.name, on = Remote.active?.key == phone.key, now = own) {
                                    if (own != null) choice = if (choice == phone.key) null else phone.key else Remote.choose(phone)
                                }
                                DeviceChoice(choice == phone.key, phone.name, own, keep = { choice = null; Remote.keepPlaying(phone) }, mine = { choice = null; Remote.choose(phone) })
                            }
                        }
                    }
                }
                // Rooms that Sonos already plays together: one row for the group as Spotify's ("Marks kamer 2 + 1", two
                // speakers), then its rooms under it, each saying what it is grouped with. Tapping the group plays on all of
                // them; tapping one room plays there alone (it comes out of the group first, so the others don't play along).
                val blocks = Sonos.speakers.groupBy { it.coordinator }.values
                    // Rooms in a group in the same order as when they stand alone, so taking a group apart doesn't swap them round.
                    .map { g -> g.sortedBy { it.name } }
                    .sortedWith(compareByDescending<List<Speaker>> { g -> g.any { it.uuid in favs } }.thenBy { g -> (g.firstOrNull { it.uuid == it.coordinator } ?: g.first()).name })
                // One room's row (with its volume bar while it plays in a group of more).
                val roomRow: @Composable (Speaker, androidx.compose.ui.unit.Dp, Color, SpeakerNow?) -> Unit = { room, indent, back, foreign ->
                    val inGroup = members.any { it.uuid == room.uuid }
                    // A room of a Sonos group (a branch of the tree) always plays on its own: out of the group, the others
                    // stop. To play on the whole group you tap the group's row (Mark asked for exactly this).
                    val mine = {
                        val ofAGroup = Sonos.speakers.count { it.coordinator == room.coordinator } > 1
                        when {
                            // While a speaker is taken over another room gets your own music, as on the Mac.
                            active == null || ofAGroup || (Sonos.following && !inGroup) -> { Sonos.expect(room.uuid, true); Sonos.playOnly(room) }
                            !inGroup -> { Sonos.expect(room.uuid, true); Sonos.join(room) }
                            grouped && room.uuid != active.uuid -> { Sonos.expect(room.uuid, false); Sonos.leave(room) }
                            grouped -> Toast.show("Take the other rooms out first, or choose Play here on one of them")
                        }
                    }
                    Column {
                        DeviceRow(
                            if (room.paired) G.DeviceGroup else G.DeviceSpeaker, room.name, on = inGroup,
                            more = { Connect.keepPlace = true; onClose(); Ask.open = Ask.Kind.Room(room.uuid) },
                            busy = room.uuid in Sonos.waiting, trouble = Sonos.trouble[room.uuid], indent = indent, back = back, now = foreign,
                        ) { if (foreign != null) choice = if (choice == room.uuid) null else room.uuid else mine() }
                        DeviceChoice(choice == room.uuid, room.name, foreign, keep = { choice = null; Sonos.keepPlaying(room) }, mine = { choice = null; mine() })
                        if (inGroup && grouped) VolumeBar((Sonos.volumes[room.uuid] ?: Sonos.volume) / 100f, Modifier.padding(start = 56.4.dp + indent, end = 20.dp, bottom = 6.dp)) {
                            Sonos.setRoomVolume(room, (it * 100).toInt())
                        }
                    }
                }
                // Every room is its own row kept by its id, so when Sonos regroups (here or in the Sonos app) the rows slide to
                // their new places, a group's row fades in or out, and the step in and the line follow smoothly instead of jumping.
                val line = Color(0xFF535353)
                val move = androidx.compose.animation.core.spring<androidx.compose.ui.unit.IntOffset>(stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow)
                // Each row on the sheet's colour, so a row that moves slides over the others rather than through them.
                val sheet = Color(0xFF1F1F1F)
                blocks.forEach { block ->
                    val lead = block.firstOrNull { it.uuid == it.coordinator } ?: block.first()
                    if (block.size > 1) item(key = "group:" + lead.uuid) {
                        val playingHere = active?.uuid == lead.uuid
                        val key = "group:" + lead.uuid
                        val title = "${lead.name} + ${block.size - 1}"
                        val foreign = if (playingHere) null else Sonos.others[lead.uuid]
                        // While the group's choice is open its line to the rooms waits (Mark, on the Mac).
                        val lineShown by androidx.compose.animation.core.animateFloatAsState(if (choice == key) 0f else 1f, tween(160), label = "groupLine")
                        val mine = {
                            when {
                                playingHere -> Toast.show("Playing on $title")
                                active == null || Sonos.following -> { Sonos.expect(key, true); Sonos.playGroup(lead) }
                                else -> block.forEach { Sonos.expect(it.uuid, true); Sonos.join(it) }
                            }
                        }
                        Column(Modifier.animateItem(fadeInSpec = tween(220), placementSpec = move, fadeOutSpec = tween(160)).background(sheet).drawBehind {
                            val x = 32.dp.toPx()
                            if (lineShown > 0f) drawLine(line.copy(alpha = lineShown), androidx.compose.ui.geometry.Offset(x, 44.dp.toPx()), androidx.compose.ui.geometry.Offset(x, size.height), 1.5.dp.toPx())
                        }) {
                            DeviceRow(
                                G.DeviceGroup, title, on = playingHere,
                                more = { Connect.keepPlace = true; onClose(); Ask.open = Ask.Kind.Room(lead.uuid, group = true) },
                                busy = key in Sonos.waiting, trouble = Sonos.trouble[key], now = foreign,
                            ) { if (foreign != null) choice = if (choice == key) null else key else mine() }
                            DeviceChoice(choice == key, title, foreign, keep = { choice = null; Sonos.keepPlaying(lead) }, mine = { choice = null; mine() })
                        }
                    }
                    block.forEachIndexed { i, room ->
                        item(key = room.uuid) {
                            // The rooms of a group set in under it, joined by a line as a tree (Mark chose this over a card).
                            val inTree = block.size > 1
                            val last = i == block.lastIndex
                            val indent by androidx.compose.animation.core.animateDpAsState(
                                if (inTree) 28.dp else 0.dp, androidx.compose.animation.core.spring(stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow), label = "indent",
                            )
                            val shown by androidx.compose.animation.core.animateFloatAsState(if (inTree && choice != "group:" + lead.uuid) 1f else 0f, tween(200), label = "line")
                            Box(Modifier.animateItem(fadeInSpec = tween(220), placementSpec = move, fadeOutSpec = tween(160)).background(sheet).drawBehind {
                                if (shown > 0f) {
                                    val c = line.copy(alpha = shown)
                                    val x = 32.dp.toPx()
                                    val mid = 28.dp.toPx()
                                    drawLine(c, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, if (last) mid else size.height), 1.5.dp.toPx())
                                    drawLine(c, androidx.compose.ui.geometry.Offset(x, mid), androidx.compose.ui.geometry.Offset((18.dp + indent).toPx(), mid), 1.5.dp.toPx())
                                }
                            }) { roomRow(room, indent, Color(0xFF1F1F1F), if (inTree || active?.uuid == room.uuid) null else Sonos.others[room.uuid]) }
                        }
                    }
                }
                if (Sonos.speakers.isEmpty()) item {
                    Txt(if (Sonos.searching) "Looking for speakers on this Wi-Fi" else "No speakers found on this Wi-Fi", 14f, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = C.sub)
                }
            }
        }
    }
}

/** Where Spotify has Start a Jam and Find Bluetooth devices: Bluetooth, and adding a Sonos speaker by its address. */
@Composable
private fun ConnectTiles(context: android.content.Context) {
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(24.dp).background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0x001F1F1F), Color(0xFF1F1F1F)))))
        Row(Modifier.fillMaxWidth().background(Color(0xFF1F1F1F)).padding(start = 16.dp, end = 16.dp, bottom = 20.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
            // Spotify's Start a Jam: friends on this Wi-Fi add to your queue (Mark, 2026-12-10).
            ConnectTile(G.Person, 18.dp, if (JamHost.on) "Your Jam" else "Start a Jam", Modifier.weight(1f)) {
                if (!JamHost.on) JamHost.start()
                if (JamHost.on) { Connect.open = false; Ask.open = Ask.Kind.Jam }
            }
            ConnectTile(G.Bluetooth, 19.4.dp, "Find Bluetooth devices", Modifier.weight(1f)) {
                runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            ConnectTile(G.Plus, 16.dp, "Add a speaker", Modifier.weight(1f)) { Connect.open = false; Ask.open = Ask.Kind.SonosHost }
        }
    }
}

@Composable
private fun ConnectTile(icon: G, size: androidx.compose.ui.unit.Dp, label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.height(65.dp).clip(RoundedCornerShape(8.dp)).background(Card).label(label).press(0.96f, onClick)) {
        Box(Modifier.align(Alignment.TopCenter).padding(top = 10.7.dp).height(19.4.dp), contentAlignment = Alignment.Center) { Icon(icon, size, back = Card) }
        Txt(label, 11f, Modifier.align(Alignment.TopCenter).padding(top = 39.dp))
    }
}

/** A volume line with a knob, as the one in the player: tap or drag. */
@Composable
private fun VolumeBar(value: Float, modifier: Modifier = Modifier, onChange: (Float) -> Unit) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        VolumeIcon(18.dp, C.sub)
        Spacer(Modifier.width(12.dp))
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

/**
 * The dots next to a room, as Spotify's small speaker sheet: back, the room's name, and what you can do. A group's sheet
 * ([group]) lists its rooms first, each with its own volume and its dots, so one can be set apart or taken out (Mark);
 * a room's sheet opened from there ([from]) goes back to the group with its arrow.
 */
@Composable
fun RoomSheet(uuid: String, group: Boolean = false, from: String? = null, done: () -> Unit) {
    val room = Sonos.speakers.firstOrNull { it.uuid == uuid } ?: return
    val fav = uuid in Store.sonosFavs()
    val rooms = Sonos.speakers.filter { it.coordinator == room.uuid }.sortedBy { it.name }
    // What changes the groups goes back to Connect, where you see it happen (the spinner, then the tick or the rows moving).
    val toConnect = { Connect.keepPlace = true; done(); Connect.open = true }
    val back: () -> Unit = if (from != null && Sonos.speakers.count { it.coordinator == from } > 1) { { Ask.open = Ask.Kind.Room(from, group = true) } } else toConnect
    androidx.activity.compose.BackHandler { back() }
    val asGroup = group && rooms.size > 1
    Box(Modifier.fillMaxWidth().height(56.dp)) {
        Box(Modifier.align(Alignment.CenterStart).size(48.dp).label("Back").press(0.9f) { back() }, contentAlignment = Alignment.Center) { Icon(G.Back, 19.4.dp) }
        Txt(if (asGroup) "${room.name} + ${rooms.size - 1}" else room.name, 18f, Modifier.align(Alignment.Center), weight = Bold)
    }
    Spacer(Modifier.height(8.dp))
    if (asGroup) {
        androidx.compose.runtime.LaunchedEffect(uuid) { Sonos.readVolumes(rooms) }
        rooms.forEach { r ->
            val open = { Ask.open = Ask.Kind.Room(r.uuid, from = room.uuid) }
            DeviceRow(if (r.paired) G.DeviceGroup else G.DeviceSpeaker, r.name, on = false, more = open, back = Color(0xFF1F1F1F), onClick = open)
            VolumeBar((Sonos.volumes[r.uuid] ?: Sonos.volume) / 100f, Modifier.padding(start = 56.4.dp, end = 20.dp, bottom = 8.dp)) { Sonos.setRoomVolume(r, (it * 100).toInt()) }
        }
        Box(Modifier.padding(vertical = 8.dp).fillMaxWidth().height(1.dp).background(Color(0xFF2A2A2A)))
        // The group as a whole: play on all its rooms, or take them apart.
        // In line with the rooms' icons above them.
        if (Sonos.active?.uuid != room.uuid) RoomRow("Play here", start = 20.dp) { toConnect(); Sonos.expect("group:" + room.uuid, true); Sonos.playGroup(room) }
        RoomRow("Ungroup", start = 20.dp) { toConnect(); rooms.filter { it.uuid != room.uuid }.forEach { Sonos.expect(it.uuid, false) }; Sonos.ungroup(room) }
        Spacer(Modifier.height(8.dp))
        return
    }
    // On this room alone: out of its group first, so the rooms it was grouped with don't play along.
    RoomRow("Play here") { toConnect(); Sonos.expect(room.uuid, true); Sonos.playOnly(room) }
    if (Sonos.active != null && Sonos.members.none { it.uuid == uuid }) RoomRow("Group rooms") { toConnect(); Sonos.expect(room.uuid, true); Sonos.join(room) }
    // Out of its Sonos group whenever it is in one, also when nothing plays here (Mark asked for this on every room in a group).
    if (Sonos.speakers.count { it.coordinator == room.coordinator } > 1) RoomRow("Take out of the group") { toConnect(); Sonos.expect(room.uuid, false); Sonos.leave(room) }
    RoomRow(if (fav) "Remove from favourites" else "Add to favourites") { Store.toggleSonosFav(uuid); back() }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun RoomRow(text: String, start: androidx.compose.ui.unit.Dp = 12.2.dp, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(56.dp).press(0.98f, onClick).padding(start = start, end = 12.2.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(text, 16f)
    }
}

/** A song's file: format, bit rate (kbps), sample rate (Hz), bit depth and size (bytes); 0 where it isn't known. */
data class FileInfo(val format: String, val kbps: Int, val hz: Int, val bits: Int, val bytes: Long) {
    /** "FLAC • 1,411 kbps • 44.1 kHz • 16-bit", leaving out what isn't known. */
    fun line() = listOfNotNull(
        format.ifBlank { null },
        kbps.takeIf { it > 0 }?.let { "%,d kbps".format(java.util.Locale.US, it) },
        hz.takeIf { it > 0 }?.let { (if (it % 1000 == 0) "${it / 1000}" else "%.1f".format(java.util.Locale.US, it / 1000.0)) + " kHz" },
        bits.takeIf { it > 0 }?.let { "$it-bit" },
    ).joinToString(" \u2022 ")
}

/**
 * Spotify's quality tag for what plays now: "Original" when the file plays as it is (a song on this phone, the other
 * phone's own copy of it, or streaming set to Original), else the streaming quality from Navidrome (also on a speaker,
 * which gets the same stream).
 */
fun qualityTag(): String {
    val item = Now.item
    val streamed = Remote.active == null && Navidrome.quality > 0 && (item == null || !item.album.local)
    return if (streamed) QUALITY_TAGS[Navidrome.quality] ?: "Original" else "Original"
}

/** The icon of the device that plays when it isn't this phone, as Spotify shows it in Connect and under the player. */
fun deviceGlyph(): G = when {
    Remote.active != null -> G.DevicePhone
    Sonos.members.size > 1 || Sonos.active?.paired == true -> G.DeviceGroup
    else -> G.DeviceSpeaker
}

/**
 * A room shown as a set of speakers, with Spotify's two-speaker icon (as "Marks kamer 2 + 1" and "Bar" in Spotify's
 * Connect): it plays in a group with other rooms (counted by coordinator, which grouping here keeps up to date), or it
 * is a stereo pair or home theatre itself.
 */

fun size(bytes: Long) = if (bytes >= 1_000_000_000) "%.2f GB".format(java.util.Locale.US, bytes / 1e9) else "%.1f MB".format(java.util.Locale.US, bytes / 1e6)

/** The file of a song on this phone, read from the file itself. */
private fun localInfo(context: android.content.Context, item: Item): FileInfo? = runCatching {
    val uri = android.net.Uri.parse(item.track.uri)
    val bytes = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c -> if (c.moveToFirst()) c.getLong(0) else 0L } ?: 0L
    val r = android.media.MediaMetadataRetriever()
    try {
        r.setDataSource(context, uri)
        fun key(k: Int) = r.extractMetadata(k)?.toIntOrNull() ?: 0
        val hz = if (android.os.Build.VERSION.SDK_INT >= 31) key(android.media.MediaMetadataRetriever.METADATA_KEY_SAMPLERATE) else 0
        val bits = if (android.os.Build.VERSION.SDK_INT >= 31) key(android.media.MediaMetadataRetriever.METADATA_KEY_BITS_PER_SAMPLE) else 0
        val ext = item.track.path.substringAfterLast('.', "").uppercase().takeIf { it.length in 2..4 }
            ?: r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE)?.substringAfter('/')?.uppercase().orEmpty()
        FileInfo(ext, key(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE) / 1000, hz, bits, bytes)
    } finally { r.release() }
}.getOrNull()

/** This phone's name, as Spotify titles its quality sheet (the name in Android's settings). */
private fun phoneName(context: android.content.Context) =
    android.provider.Settings.Global.getString(context.contentResolver, android.provider.Settings.Global.DEVICE_NAME)?.ifBlank { null } ?: android.os.Build.MODEL

/**
 * Spotify's sheet behind the quality tag in Connect (measured on the Oppo): the phone's name with a back arrow, then a
 * card with the quality you hear, big and green, its bit rate and data per hour, what this song is, and a way to the
 * quality setting. Spotify's lossless advert is left out.
 */
@Composable
fun PhoneQualitySheet(done: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val back = { done(); Connect.open = true }
    androidx.activity.compose.BackHandler { back() }
    val kbps = Navidrome.quality
    val item = Now.item
    // The file's details: from the file on this phone, or asked of the server (a read).
    val info by androidx.compose.runtime.produceState<FileInfo?>(null, item?.key) {
        value = item?.let { if (it.album.local) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { localInfo(context, it) } else Navidrome.fileInfo(it) }
    }
    val streamed = item != null && !item.album.local && kbps > 0
    Box(Modifier.fillMaxWidth().height(56.dp)) {
        Box(Modifier.align(Alignment.CenterStart).size(48.dp).label("Back").press(0.9f) { back() }, contentAlignment = Alignment.Center) { Icon(G.Back, 19.4.dp) }
        Txt(remember { phoneName(context) }, 18f, Modifier.align(Alignment.Center).padding(horizontal = 56.dp), weight = Bold)
    }
    Spacer(Modifier.height(16.dp))
    Column(Modifier.padding(horizontal = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card)) {
        Column(Modifier.padding(start = 17.dp, end = 17.dp, top = 14.dp, bottom = 18.dp)) {
            Txt("Playing quality", 13f, color = C.sub)
            // A song on this phone always plays as its file; from Navidrome it plays at the chosen streaming quality.
            Txt(if (streamed) QUALITY_TAGS[kbps] ?: "Original" else "Original", 32f, Modifier.padding(top = 2.dp), color = C.green, weight = Bold)
            val heard = when {
                streamed -> "$kbps kbps MP3 \u2022 ${"%.2f".format(java.util.Locale.US, kbps * 3600 / 8 / 1e6)} GB/hr"
                info != null -> info!!.line() + (info!!.kbps.takeIf { it > 0 }?.let { " \u2022 ${"%.2f".format(java.util.Locale.US, it * 3600 / 8 / 1e6)} GB/hr" } ?: "")
                else -> "The file as it is"
            }
            Txt(heard, 13f, color = C.green, lines = 2)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF404040)))
        Column(Modifier.padding(start = 17.dp, end = 17.dp, top = 18.dp, bottom = 18.dp)) {
            Txt("This song", 13f)
            val file = info
            val seconds = item?.track?.seconds ?: 0
            val lines = when {
                item == null -> listOf("Nothing is playing")
                else -> listOfNotNull(
                    if (item.album.local) "The file on this phone" else "On your Navidrome server",
                    file?.line()?.ifBlank { null },
                    file?.bytes?.takeIf { it > 0 }?.let { size(it) + if (seconds > 0) ", ${duration(seconds)}" else "" },
                    if (streamed && seconds > 0) "Plays as MP3 at $kbps kbps, about ${size(kbps * 1000L / 8 * seconds)}" else null,
                )
            }
            lines.forEach { Txt(it, 13f, Modifier.padding(top = 4.dp), color = C.sub) }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF404040)))
        Row(Modifier.fillMaxWidth().height(56.dp).press(0.98f) { done(); Connect.settings(Section.Quality) }.padding(start = 17.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(G.Gear, 18.dp, C.text, back = Card)
            Txt("Change quality settings", 14f, Modifier.padding(start = 12.dp))
        }
    }
    Spacer(Modifier.height(16.dp))
}

/**
 * The choice under a speaker or phone that plays something else (Mark, 2026-12-02, as on the Mac): a card as wide as the
 * row with Keep playing this (SpotCopy follows it as it plays) and Play my music here.
 */
@Composable
private fun DeviceChoice(open: Boolean, title: String, now: SpeakerNow?, keep: () -> Unit, mine: () -> Unit) {
    // What it played when the choice opened, so the card doesn't change while it closes.
    var shown by remember { mutableStateOf(now) }
    if (open && now != null) shown = now
    androidx.compose.animation.AnimatedVisibility(
        open && shown != null,
        enter = androidx.compose.animation.expandVertically(tween(220), expandFrom = Alignment.Top) + androidx.compose.animation.fadeIn(tween(180, 40)),
        exit = androidx.compose.animation.shrinkVertically(tween(180), shrinkTowards = Alignment.Top) + androidx.compose.animation.fadeOut(tween(120)),
    ) {
        // Only the two choices: the row above already says which device it is and what it plays (Mark, 2026-12-10).
        Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 10.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card)) {
            Spacer(Modifier.height(4.dp))
            ChoiceRow(G.Connect, 19.dp, "Keep playing this", keep)
            ChoiceRow(G.Play, 15.dp, "Play my music here", mine)
            Spacer(Modifier.height(4.dp))
        }
    }
}

@Composable
private fun ChoiceRow(icon: G, size: androidx.compose.ui.unit.Dp, text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(52.dp).label(text).press(0.98f, onClick).padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { Icon(icon, size, C.text, back = Card) }
        Txt(text, 15f, Modifier.padding(start = 14.dp))
    }
}

/** A device in Connect: Spotify's grey icon, the name, a green tick where it plays, and the dots for its menu. */
@Composable
private fun DeviceRow(
    icon: G, name: String, on: Boolean, more: (() -> Unit)? = null, note: String? = null, sub: String? = null,
    busy: Boolean = false, trouble: String? = null, indent: androidx.compose.ui.unit.Dp = 0.dp, back: Color = Color(0xFF1F1F1F),
    now: SpeakerNow? = null, onClick: () -> Unit,
) {
    // A device that can't be reached now ([note]): the whole row dimmed with the reason under the name, as Spotify's.
    Row(
        Modifier.fillMaxWidth().height(56.dp).press(0.98f, onClick).then(if (note != null) Modifier.graphicsLayer { alpha = 0.35f } else Modifier).padding(start = 20.dp + indent, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) { Icon(icon, 20.2.dp, C.sub, back = back) }
        Column(Modifier.padding(start = 12.4.dp).weight(1f)) {
            Txt(name, 16f)
            if (note != null) Txt(note, 13f, color = C.sub)
            if (sub != null) Txt(sub, 13f, color = C.sub)
            // What it plays when that isn't ours: Spotify's green bars while it plays, then the song (or the source).
            if (now != null) Row(Modifier.padding(top = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                if (now.state == SpeakerNow.State.Playing) { PlayingBars(10.dp, playing = true); Spacer(Modifier.width(6.dp)) }
                Txt(now.line, 13f, color = C.sub)
            }
            if (trouble != null) Txt(trouble, 13f, color = Color(0xFFF15E6C), lines = 2)
        }
        // After a tap: a spinner until the speaker has really taken it, then the tick springs in (as on the Mac).
        Box(Modifier.padding(end = 6.dp).size(20.dp), contentAlignment = Alignment.Center) {
            if (busy) Spinner(16.dp)
            else androidx.compose.animation.AnimatedVisibility(
                on,
                enter = androidx.compose.animation.scaleIn(androidx.compose.animation.core.spring(dampingRatio = 0.5f, stiffness = 500f), initialScale = 0.4f) +
                    androidx.compose.animation.fadeIn(tween(90)),
                exit = androidx.compose.animation.fadeOut(tween(120)),
            ) { Icon(G.Tick, 14.dp, C.green) }
        }
        if (more != null) Box(Modifier.size(48.dp).label("More for $name").press(0.9f, more), contentAlignment = Alignment.Center) { Icon(G.Dots, 3.4.dp, back = back) }
        else Spacer(Modifier.width(48.dp))
    }
}

/** The volume mark beside a volume bar, as Spotify's volume button: a loudspeaker with two sound waves. */
@Composable
private fun VolumeIcon(size: androidx.compose.ui.unit.Dp, color: Color) {
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val s = this.size.width
        val body = androidx.compose.ui.graphics.Path().apply {
            moveTo(0.10f * s, 0.37f * s); lineTo(0.27f * s, 0.37f * s); lineTo(0.50f * s, 0.17f * s)
            lineTo(0.50f * s, 0.83f * s); lineTo(0.27f * s, 0.63f * s); lineTo(0.10f * s, 0.63f * s); close()
        }
        drawPath(body, color)
        val w = 0.075f * s
        fun wave(r: Float) = drawArc(
            color, -42f, 84f, false, androidx.compose.ui.geometry.Offset(0.50f * s - r, 0.5f * s - r), androidx.compose.ui.geometry.Size(2 * r, 2 * r),
            style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
        wave(0.17f * s)
        wave(0.33f * s)
    }
}

/** Connect's spinner: a grey ring with a green arc going round, once every 0.9 s. */
@Composable
private fun Spinner(size: androidx.compose.ui.unit.Dp) {
    val turn by androidx.compose.animation.core.rememberInfiniteTransition(label = "spin").animateFloat(
        0f, 360f, androidx.compose.animation.core.infiniteRepeatable(tween(900, easing = androidx.compose.animation.core.LinearEasing)), label = "turn",
    )
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val w = 2.dp.toPx()
        val inset = w / 2
        val box = androidx.compose.ui.geometry.Size(this.size.width - w, this.size.height - w)
        val at = androidx.compose.ui.geometry.Offset(inset, inset)
        drawArc(Color.White.copy(alpha = 0.18f), 0f, 360f, false, at, box, style = androidx.compose.ui.graphics.drawscope.Stroke(w))
        drawArc(C.green, turn - 90f, 90f, false, at, box, style = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round))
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

/** What the three dots open: one song, or a whole list. From the player (and its lyrics) it also has Spotify's lyrics switch. */
/** [lyrics]: opened from the lyrics page, the only menu with the chords in it (Mark, 2026-11-30). */
data class Menu(val item: Item? = null, val list: Collection? = null, val from: Ref? = null, val player: Boolean = false, val lyrics: Boolean = false)

object Menus {
    var open by androidx.compose.runtime.mutableStateOf<Menu?>(null)
}

fun share(context: android.content.Context, text: String) {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
    context.startActivity(android.content.Intent.createChooser(send, null))
}

@Composable
fun MenuSheet(menu: Menu, open: (Ref) -> Unit, done: () -> Unit) {
    val item = menu.item
    val list = menu.list
    Sheet {
        // As measured on Spotify's song menu (ref/menu1): the 48 dp cover 16.4 dp from the left, the title regular, not bold.
        Row(Modifier.padding(start = 16.4.dp, end = 20.dp, top = 18.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (item != null) Cover(item.album.cover, 48.dp, 3.dp) else if (list != null) ArtView(list.art, 48.dp, if (list.kind == Kind.Artist) 24.dp else 3.dp)
            Column(Modifier.padding(start = 14.dp).weight(1f)) {
                Txt(item?.track?.title ?: list?.title.orEmpty(), 16f)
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
            // A Spotify song has no file and no album page here: it can be liked, queued and shared, not more (yet).
            val spotify = Spotify.isSpotify(item.key)
            if (!spotify) MenuRow(G.AddCircle, "Add to playlist") { done(); Ask.open = Ask.Kind.AddTo(listOf(item.key)) }
            // Only inside one of your own playlists: take the song out of it again.
            val mine = menu.from as? Ref.Playlist
            if (mine != null && Lists.canChange(mine.id)) MenuRow(G.Close, "Remove from this playlist") { Lists.remove(mine.id, item); done() }
            MenuRow(G.AddQueue, "Add to queue") { Now.addToQueue(listOf(item)); done(); Toast.show("Added to queue") }
            if (!spotify) MenuRow(G.Disc, "Go to album") { done(); open(Ref.AlbumOf(item.album.id)) }
            // A song with more artists (with a page here) asks which, as Spotify's.
            if (!spotify || songArtists(item).any { Lib.albumsBy(it).isNotEmpty() }) MenuRow(G.Person, "Go to artist") {
                done()
                val who = songArtists(item)
                if (who.size > 1) Ask.open = Ask.Kind.Artists(item.key) else open(Ref.Artist(who.firstOrNull() ?: item.album.artist))
            }
            MenuRow(G.Share, "Share") { done(); Ask.open = Ask.Kind.Share(key = item.key) }
            // Chords only in the menu of the lyrics page, and one of two: a song without chords has Add chords (which opens
            // pasting them); a song with chords has Edit chords, its history and Remove chords.
            if (menu.lyrics) {
                // Ultimate Guitar's Simplify: the plain chords instead of sevenths, sus and slash chords, on or off, whenever the
                // song shows chords (in this menu rather than the row of chips: Mark, 2026-12-01), for this song only (Mark,
                // 2026-12-26).
                if (Chords.sheet(item) != null) {
                    val simple = Chords.simple(item)
                    Row(Modifier.fillMaxWidth().height(56.dp).press(0.98f) { Chords.setSimple(item, !simple); done() }.padding(start = 16.4.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { Icon(G.Check, 20.dp, if (simple) C.green else C.sub, back = C.sheet) }
                        Txt(if (simple) "Simplify chords \u2022 On" else "Simplify chords \u2022 Off", 16f, Modifier.padding(start = 12.6.dp))
                    }
                }
                if (Chords.entry(item) != null) {
                    // Made by the chord tool: out of Songs with chords until approved here (Mark, 2026-12-02: "ik moet ze
                    // handmatig selecteren dat ze goed zijn"). Saving an edit approves it too.
                    if (Chords.entry(item)?.auto == true) MenuRow(G.Checkbox, "Approve chords") { done(); Chords.approve(item) }
                    MenuRow(G.Pencil, "Edit chords") { done(); Chords.edit(item) }
                    val history by androidx.compose.runtime.produceState(false, item.key) {
                        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Chords.versions(item).isNotEmpty() }
                    }
                    if (history) MenuRow(G.Clock, "Chord history") { done(); Chords.history = item }
                    MenuRow(G.Trash, "Remove chords") { done(); Chords.remove(item); Toast.show("Chords removed") }
                } else {
                    MenuRow(G.Plus, "Add chords") { done(); Chords.edit(item) }
                }
            }
            // As in Spotify's player menu: the line of lyrics under the cover, on or off.
            if (menu.player && (Lyrics.of(item) as? Lyrics.State.Found)?.words?.synced == true) {
                val on = LyricLine.on
                Row(Modifier.fillMaxWidth().height(56.dp).press(0.98f) { LyricLine.on = !on; done() }.padding(start = 16.4.dp, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { Icon(G.LyricsTile, 20.2.dp, if (on) C.green else C.sub, back = C.sheet) }
                    Txt(if (on) "Lyrics \u2022 On" else "Lyrics \u2022 Off", 16f, Modifier.padding(start = 12.6.dp))
                }
            }
            SleepRow { done(); Ask.open = Ask.Kind.Sleep }
            // What the file is and where it sits, as the Mac's Song Info (not in Spotify's menu, so after its rows).
            if (item.album.id != "?") MenuRow(G.SetAbout, "Song info") { done(); Ask.open = Ask.Kind.SongInfo(item.key) }
            // Spotify's last row: a radio made from this song (only for a song the library knows, else its page is empty).
            if (Lib.item(item.key) != null && !spotify) MenuRow(G.Radio, "Go to song radio") { done(); open(Ref.Radio(item.key, song = true)) }
        } else if (list != null) {
            // Pin or unpin in Your Library, as Spotify's menu (pinned items stay on top with a green pin).
            if (canPin(list)) MenuRow(G.Pin, pinLabel(list), tint = if (Store.pinned(list.ref)) C.green else C.sub) { togglePin(list); done() }
            if (list.kind == Kind.Album) MenuRow(G.Person, "Go to artist") { done(); open(Ref.Artist(list.owner)) }
            if (list.kind == Kind.Artist) MenuRow(G.Radio, "Go to artist radio") { done(); open(Ref.Radio(list.title, song = false)) }
            if (list.items.isNotEmpty() && list.kind != Kind.Artist) {
                MenuRow(G.AddCircle, "Add to playlist") { done(); Ask.open = Ask.Kind.AddTo(list.items.map { it.key }) }
                MenuRow(G.AddQueue, "Add to queue") { Now.addToQueue(list.items); done(); Toast.show("Added to queue") }
            }
            (list.ref as? Ref.Playlist)?.takeIf { Lists.canChange(it.id) }?.let { r ->
                // Spotify's "Edit playlist": the name and the songs, on its own page.
                MenuRow(G.Pencil, "Edit playlist") { done(); Layer.page = Layer.Page.Edit(r.id) }
                MenuRow(G.Close, "Delete playlist") { done(); Ask.open = Ask.Kind.Delete(r.id) }
            }
            MenuRow(G.Share, "Share") { done(); Ask.open = Ask.Kind.Share(ref = list.ref) }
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
        Txt("Turn off timer", 16f, color = C.green)
        Spacer(Modifier.weight(1f))
        Txt(Sleep.label().orEmpty(), 14f, color = C.sub)
    }
    listOf(5, 10, 15, 30, 45, 60).forEach { m ->
        Row(Modifier.fillMaxWidth().height(52.dp).press(0.98f) { Sleep.start(m); done(); Toast.show("Your sleep timer is set") }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(if (m == 60) "1 hour" else "$m minutes", 16f)
        }
    }
    Row(Modifier.fillMaxWidth().height(52.dp).press(0.98f) { Sleep.endOfTrack(); done(); Toast.show("Stops at the end of this song") }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt("End of track", 16f)
    }
    Spacer(Modifier.height(8.dp))
}
