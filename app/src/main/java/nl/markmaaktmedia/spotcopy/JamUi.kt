package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** The app as people see it in a Jam: "SpotCopy" or "PixelPlayer", from what it says it is. */
fun jamApp(app: String) = when {
    app.startsWith("spotcopy-mac") -> "SpotCopy for Mac"
    app.startsWith("spotcopy") -> "SpotCopy"
    app.startsWith("pixelplayer") -> "PixelPlayer"
    else -> app
}

/**
 * The card at the top that asks you something about a Jam, above everything: someone asking to join the Jam you host
 * (name, device and app, as agreed), or an invite to someone's Jam. One at a time; the rest wait their turn.
 */
@Composable
fun JamCards(modifier: Modifier) {
    val ask = JamHost.asking.firstOrNull()
    val invite = Jam.invited.takeIf { ask == null }
    var last by remember { mutableStateOf<Triple<String, String, Pair<() -> Unit, () -> Unit>>?>(null) }
    val now = when {
        ask != null -> Triple("${ask.who} wants to join your Jam", "${ask.name.ifBlank { ask.who }} · ${jamApp(ask.app)}", Pair({ JamHost.let(ask) }, { JamHost.refuse(ask) }))
        invite != null -> Triple("${invite.who} invites you to a Jam", "${invite.name.ifBlank { invite.who }} · ${jamApp(invite.app)}", Pair({ Jam.acceptInvite() }, { Jam.declineInvite() }))
        else -> null
    }
    now?.let { last = it }
    val yes = if (ask != null) "Let in" else "Join"
    val no = if (ask != null) "No" else "Not now"
    var labels by remember { mutableStateOf(yes to no) }
    if (now != null) labels = yes to no
    AnimatedVisibility(
        now != null,
        modifier = modifier.windowInsetsPadding(WindowInsets.statusBars).padding(top = 8.dp, start = 8.dp, end = 8.dp),
        enter = fadeIn(Motion.fadeIn) + slideInVertically(Motion.enter) { -it / 2 },
        exit = fadeOut(Motion.fadeOut) + slideOutVertically(Motion.exit) { -it / 2 },
    ) {
        val (title, sub, actions) = last ?: return@AnimatedVisibility
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF2A2A2A)).padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(40.dp, title.take(1).uppercase(), scale = 0.5f, photo = null)
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Txt(title, 15f, weight = Bold, lines = 2)
                    Txt(sub, 13f, color = C.sub)
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                OutlinePill(labels.second) { actions.second() }
                Box(Modifier.height(32.dp).clip(CircleShape).background(C.green).press(0.95f) { actions.first() }.padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                    Txt(labels.first, 13f, color = Color.Black, weight = Bold)
                }
            }
        }
    }
}

/**
 * The Jam sheet: who is in it, and for the host inviting people nearby, whether guests may control playback, taking
 * someone out and ending it; for a guest leaving it.
 */
@Composable
fun JamSheet(done: () -> Unit) {
    LaunchedEffect(Unit) { JamNearby.look(true) }
    val hosting = JamHost.on
    Column(Modifier.heightIn(max = 620.dp).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Txt(if (hosting) "Your Jam" else Jam.title(Jam.host.orEmpty()), 20f, Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp), weight = Bold)
        Txt(if (hosting) "Everyone adds to your queue. You decide the rest." else "Add songs to the queue. ${Jam.host} decides the rest.", 14f,
            Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp), color = C.sub, lines = 2)
        Head("In this Jam")
        if (hosting) {
            PersonRow(Jam.me(), "You · host")
            JamHost.guests.forEach { g -> PersonRow(g.who, "${g.name.ifBlank { g.who }} · ${jamApp(g.app)}", remove = { JamHost.kick(g) }) }
            if (JamHost.guests.isEmpty()) Txt("Nobody yet. Invite someone, or they find your Jam in Connect.", 14f, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = C.sub, lines = 2)
        } else {
            Jam.people.forEach { p -> PersonRow(p.who, if (p.gid == "h") "Host" else if (p.gid == Jam.you) "You" else jamApp(p.app)) }
        }
        if (hosting) {
            // Not who is in it already: the same name and device, or the same address.
            val invitable = Jam.nearby.filter { n -> n.jam == null && JamHost.guests.none { g -> (g.who == n.who && g.name == n.name) || g.link.address == n.address.substringBeforeLast(':').trim('[', ']') } }
            Head("Invite people nearby")
            if (invitable.isEmpty()) Txt("Nobody with SpotCopy or PixelPlayer open on this Wi-Fi.", 14f, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), color = C.sub, lines = 2)
            invitable.forEach { n ->
                Row(Modifier.fillMaxWidth().height(60.dp).padding(start = 20.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(36.dp, n.who.take(1).uppercase(), scale = 0.5f, photo = null)
                    Column(Modifier.padding(start = 12.dp).weight(1f)) {
                        Txt(n.who, 16f)
                        Txt("${n.name.ifBlank { n.who }} · ${jamApp(n.app)}", 13f, color = C.sub)
                    }
                    if (n.key in Jam.invitedNow) Txt("Invited", 13f, Modifier.padding(end = 15.dp), color = C.sub, weight = Bold)
                    else OutlinePill("Invite") { Jam.invite(n) }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth().press(0.98f) { JamHost.changeControl(!JamHost.control) }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Txt("Guests can control playback", 16f)
                    Txt("Play, pause, skip and take out any song", 13f, color = C.sub)
                }
                Switch(JamHost.control)
            }
        }
        Box(Modifier.fillMaxWidth().padding(top = 20.dp), contentAlignment = Alignment.Center) {
            OutlinePill(if (hosting) "End Jam" else "Leave Jam", tall = true) { if (hosting) JamHost.end() else Jam.leave(); done() }
        }
    }
}

@Composable
private fun Head(title: String) = Txt(title, 16f, Modifier.padding(start = 20.dp, top = 22.dp, bottom = 4.dp), weight = Bold)

@Composable
private fun PersonRow(who: String, sub: String, remove: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().height(60.dp).padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(36.dp, who.take(1).uppercase(), scale = 0.5f, photo = if (sub.startsWith("You")) Navidrome.photo else null)
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Txt(who, 16f)
            Txt(sub, 13f, color = C.sub)
        }
        if (remove != null) Box(Modifier.size(48.dp).label("Remove $who from the Jam").press(0.9f, remove), contentAlignment = Alignment.Center) { Icon(G.Close, 13.dp, C.sub) }
        else Spacer(Modifier.width(8.dp))
    }
}

/**
 * Jams on this Wi-Fi, to join without music of your own (from the welcome screen): tap one to ask its host, tap again to
 * stop asking. Closes once you're in.
 */
@Composable
fun JamJoinSheet(done: () -> Unit) {
    androidx.compose.runtime.DisposableEffect(Unit) { JamNearby.look(true); onDispose { JamNearby.look(false) } }
    LaunchedEffect(Jam.guest) { if (Jam.guest) done() }
    val jams = Jam.nearby.filter { it.jam != null }
    Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(bottom = 20.dp)) {
        Txt("Jams nearby", 20f, Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp), weight = Bold)
        Txt("Add songs to the queue of whoever plays, on this Wi-Fi.", 14f, Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp), color = C.sub, lines = 2)
        jams.forEach { n ->
            val waiting = Jam.waiting?.key == n.key
            Row(Modifier.fillMaxWidth().height(64.dp).press(0.98f) { if (waiting) Jam.leave() else Jam.join(n) }.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(40.dp, n.who.take(1).uppercase(), scale = 0.5f, photo = null)
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Txt(Jam.title(n.who), 16f)
                    Txt(if (waiting) "Waiting for ${n.who} to let you in" else "${n.name.ifBlank { n.who }} \u00b7 ${jamApp(n.app)}", 13f, color = C.sub)
                }
                if (!waiting) OutlinePill("Join") { Jam.join(n) }
            }
        }
        if (jams.isEmpty()) Txt("No Jams on this Wi-Fi yet. Ask whoever plays to start one in Connect.", 14f, Modifier.padding(horizontal = 20.dp, vertical = 12.dp), color = C.sub, lines = 3)
    }
}
