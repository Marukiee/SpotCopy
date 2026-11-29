package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import nl.markmaaktmedia.markupdate.MarkUpdate
import nl.markmaaktmedia.markupdate.MarkUpdater
import nl.markmaaktmedia.markupdate.ReleaseInfo
import nl.markmaaktmedia.markupdate.UpdateState
import nl.markmaaktmedia.markupdate.highlights
import java.util.Locale

/**
 * SpotCopy's own look for a new version (Mark, 29 Nov 2026: "een eigen soort design wat past bij spotify"); what finds,
 * downloads and installs it is the updater all of Mark's apps share (markupdate, from Keeper). After Update it downloads
 * and installs straight away, no second tap, as in the other apps.
 *
 * Three looks while Mark picks one: a card on Home (a), a sheet from the bottom (b) and a strip above the mini player (c).
 */
object UpdateLook {
    var v by mutableStateOf("a")
}

enum class UpdatePhase { Rest, Busy, Installing }

/** What the update looks like right now; it keeps what it showed last while it folds away. */
class UpdateUi(
    val visible: Boolean,
    val release: ReleaseInfo?,
    val failure: String?,
    val phase: UpdatePhase,
    val progress: Float,
    val permission: Boolean,
    val awaiting: Boolean,
    val current: String,
    private val state: UpdateState,
    private val updater: MarkUpdater,
) {
    /** The first lines of what is new, from changelog.json on the release's tag (the app speaks English). */
    val lines: List<String> get() = release?.highlights(dutch = false).orEmpty()
    val title: String get() = if (failure != null) "Couldn't update SpotCopy" else "SpotCopy ${release?.versionName.orEmpty()}"

    val sub: String
        get() = when {
            failure != null -> failure
            phase == UpdatePhase.Busy -> downloaded()
            phase == UpdatePhase.Installing -> if (awaiting) "Tap Install to finish" else "SpotCopy closes for a moment to update"
            permission -> "Allow SpotCopy to install updates, then come back"
            else -> "You have $current"
        }

    val button: String
        get() = when {
            failure != null -> "Try again"
            phase == UpdatePhase.Busy -> "${(progress * 100).toInt()}%"
            phase == UpdatePhase.Installing -> if (awaiting) "Install" else "Installing…"
            permission -> "Allow"
            else -> "Update"
        }

    /** The green button: start, go on after the permission, or open the question Android couldn't show by itself. */
    fun press() {
        when (state) {
            is UpdateState.Available -> updater.startUpdate(state.release)
            is UpdateState.NeedsPermission -> updater.openInstallPermissionSettings()
            is UpdateState.AwaitingConfirmation -> updater.launchConfirmation()
            is UpdateState.Failed -> updater.startRetry()
            else -> Unit
        }
    }

    /** Not now: this version stays away until there is a newer one; a failure just goes. */
    fun later() {
        if (failure != null) updater.reset() else release?.let { updater.dismiss(it.tag) }
    }

    /** "6.3 of 22.0 MB", or the share alone when the release doesn't say how big the file is. */
    private fun downloaded(): String {
        val total = release?.apkSizeBytes ?: 0L
        if (total <= 0) return "Downloading"
        return String.format(Locale.US, "%.1f of %.1f MB", total * progress / 1e6, total / 1e6)
    }
}

private class Last {
    var release: ReleaseInfo? = null
    var failure: String? = null
    var phase = UpdatePhase.Rest
    var progress = 0f
}

@Composable
fun rememberUpdate(): UpdateUi {
    val updater = remember { MarkUpdate.get() }
    val state by updater.state.collectAsState()
    val dismissed by updater.dismissed.collectAsState()
    val release = when (val s = state) {
        is UpdateState.Available -> s.release
        is UpdateState.Downloading -> s.release
        is UpdateState.ReadyToInstall -> s.release
        is UpdateState.NeedsPermission -> s.release
        is UpdateState.Installing -> s.release
        is UpdateState.AwaitingConfirmation -> s.release
        else -> null
    }
    val failed = state as? UpdateState.Failed
    val visible = failed != null || (release != null && release.tag != dismissed)
    val last = remember { Last() }
    if (visible) {
        last.release = release ?: failed?.release ?: last.release
        last.failure = failed?.reason
        last.phase = when (state) {
            is UpdateState.Downloading -> UpdatePhase.Busy
            is UpdateState.ReadyToInstall, is UpdateState.Installing, is UpdateState.AwaitingConfirmation -> UpdatePhase.Installing
            else -> UpdatePhase.Rest
        }
        last.progress = when (val s = state) {
            is UpdateState.Downloading -> s.progress
            is UpdateState.ReadyToInstall, is UpdateState.Installing, is UpdateState.AwaitingConfirmation -> 1f
            else -> 0f
        }
    }
    return UpdateUi(
        visible, last.release, last.failure, last.phase, last.progress,
        permission = state is UpdateState.NeedsPermission, awaiting = state is UpdateState.AwaitingConfirmation,
        current = updater.currentVersion, state = state, updater = updater,
    )
}

// The pieces the three looks share.

private val Grow = spring<Float>(dampingRatio = 0.9f, stiffness = 380f)
private val Fold = spring<androidx.compose.ui.unit.IntSize>(dampingRatio = 0.9f, stiffness = 380f)
private val DeepGreen = Color(0xFF1A6B3C)

/** The app's own icon on a tile: the green circle with its three arcs on Spotify black; a green tick once it installs. */
@Composable
private fun AppTile(size: Dp, radius: Dp, done: Boolean) {
    Box(Modifier.size(size).clip(RoundedCornerShape(radius)).background(C.bg), contentAlignment = Alignment.Center) {
        AnimatedContent(done, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) }, label = "tile") { d ->
            if (d) Icon(G.Check, size * 0.56f, C.green)
            // The icon's circle is 56 of its 108 units; drawn half as large again it fills the tile as Spotify's own does.
            else Image(painterResource(R.drawable.ic_fg), null, Modifier.requiredSize(size * 1.45f))
        }
    }
}

/**
 * A line that slides the old text up and the new one in from below when what it says changes kind (a new step); within
 * a step, like the megabytes of a download, the text just updates in place.
 */
@Composable
private fun Swap(ui: UpdateUi, text: String, size: Float, color: Color, lines: Int = 1, align: TextAlign? = null, modifier: Modifier = Modifier) {
    val now by androidx.compose.runtime.rememberUpdatedState(text)
    val kind = Triple(ui.phase, ui.failure != null, ui.permission || ui.awaiting)
    AnimatedContent(
        kind,
        modifier,
        transitionSpec = {
            (slideInVertically(tween(260)) { it / 2 } + fadeIn(tween(260))) togetherWith (slideOutVertically(tween(200)) { -it / 2 } + fadeOut(tween(160)))
        },
        label = "swap",
    ) { _ -> Txt(now, size, Modifier.fillMaxWidth(), color = color, lines = lines, align = align) }
}

/**
 * Spotify's green pill that becomes the download bar: the green fills from the left over a dim track and the label
 * reads black over the green and white over the track. While it installs a soft light runs over it.
 */
@Composable
private fun GreenBar(ui: UpdateUi, height: Dp, modifier: Modifier = Modifier) {
    val busy = ui.phase != UpdatePhase.Rest && ui.failure == null
    // Full green at rest; when the download starts it drops to the share done at once and then runs with it.
    val target = if (busy) ui.progress else 1f
    val fillAnim = remember { androidx.compose.animation.core.Animatable(target) }
    androidx.compose.runtime.LaunchedEffect(target) { if (target < fillAnim.value) fillAnim.snapTo(target) else fillAnim.animateTo(target, tween(220)) }
    val fill = fillAnim.value
    val sheen = rememberInfiniteTransition(label = "sheen").animateFloat(-0.4f, 1.4f, infiniteRepeatable(tween(1300, easing = LinearEasing), RepeatMode.Restart), label = "x")
    val installing = ui.phase == UpdatePhase.Installing && !ui.awaiting
    val tappable = !busy || ui.awaiting
    Box(
        modifier.height(height).clip(CircleShape).background(Color.White.copy(alpha = 0.16f))
            .then(if (tappable) Modifier.press(0.96f) { ui.press() } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize().drawWithContent {
                clipRect(right = size.width * fill) { this@drawWithContent.drawContent() }
                if (installing) {
                    val x = size.width * sheen.value
                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.35f), Color.Transparent), x - size.width * 0.25f, x + size.width * 0.25f))
                }
            }.background(C.green),
        )
        // The same label twice: white over the track, black over the green, cut where the green ends.
        Txt(ui.button, 15f, color = Color.White, weight = Bold)
        Box(Modifier.matchParentSize().drawWithContent { clipRect(right = size.width * fill) { this@drawWithContent.drawContent() } }, contentAlignment = Alignment.Center) {
            Txt(ui.button, 15f, color = Color.Black, weight = Bold)
        }
    }
}

/**
 * The green button with "Not now" next to it; after Update the green grows over the whole width into the download bar
 * and "Not now" folds away (a spring for the size, a tween for the fading).
 */
@Composable
private fun Buttons(ui: UpdateUi, restWidth: Dp, height: Dp, modifier: Modifier = Modifier) {
    val busy = ui.phase != UpdatePhase.Rest && ui.failure == null
    val grow by animateFloatAsState(if (busy) 1f else 0f, Grow, label = "grow")
    val later by animateFloatAsState(if (busy) 0f else 1f, tween(180), label = "later")
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val maxWidth = this.maxWidth
        Row(verticalAlignment = Alignment.CenterVertically) {
            GreenBar(ui, height, Modifier.width(lerp(restWidth, maxWidth, grow)))
            if (later > 0f) Box(
                Modifier.padding(start = 12.dp).height(height).graphicsLayer { alpha = later }.press(0.95f) { if (!busy) ui.later() }.padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { Txt("Not now", 15f, weight = Bold) }
        }
    }
}

// (a) A card at the top of Home, as Spotify's own messages there: a deep green fading into the dark.

@Composable
fun UpdateHomeCard(ui: UpdateUi) {
    AnimatedVisibility(ui.visible, enter = fadeIn(Motion.fadeIn) + expandVertically(Fold), exit = fadeOut(Motion.fadeOut) + shrinkVertically(Fold)) {
        Column(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp))
                .background(Brush.linearGradient(listOf(DeepGreen, Color(0xFF242424)), start = Offset.Zero, end = Offset(900f, 700f)))
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppTile(56.dp, 6.dp, done = ui.phase == UpdatePhase.Installing)
                Column(Modifier.padding(start = 14.dp).weight(1f)) {
                    Txt(if (ui.failure != null) "Update" else "New version", 12f, color = Color.White.copy(alpha = 0.7f), weight = Bold)
                    Txt(ui.title, 18f, weight = Bold)
                    Swap(ui, ui.sub, 13f, C.sub, lines = 2)
                }
            }
            val lines = ui.lines
            androidx.compose.animation.AnimatedVisibility(ui.phase == UpdatePhase.Rest && ui.failure == null && lines.isNotEmpty(), enter = fadeIn() + expandVertically(Fold), exit = fadeOut(tween(160)) + shrinkVertically(Fold)) {
                Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    lines.forEach { l ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(5.dp).clip(CircleShape).background(C.green))
                            Txt(l, 14f, Modifier.padding(start = 10.dp), color = Color.White.copy(alpha = 0.9f))
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Buttons(ui, restWidth = 116.dp, height = 40.dp)
        }
    }
}

// (b) A sheet from the bottom, as Spotify tells you about something new: big art, the news, one green button.

@Composable
fun UpdateSheetContent(ui: UpdateUi) {
    Sheet {
        Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(24.dp))
            Box(
                Modifier.size(132.dp).clip(RoundedCornerShape(8.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF1ED760), DeepGreen, Color(0xFF0F3D22)), start = Offset.Zero, end = Offset(420f, 420f))),
                contentAlignment = Alignment.Center,
            ) {
                AnimatedContent(ui.phase == UpdatePhase.Installing, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) }, label = "art") { d ->
                    if (d) Icon(G.Check, 64.dp, Color.White, back = DeepGreen)
                    else Box(Modifier.size(78.dp).clip(CircleShape).background(C.bg), contentAlignment = Alignment.Center) {
                        Image(painterResource(R.drawable.ic_fg), null, Modifier.requiredSize(78.dp * 1.45f))
                    }
                }
            }
            Spacer(Modifier.height(22.dp))
            Txt(if (ui.failure != null) ui.title else "${ui.title} is here", 22f, weight = Bold, align = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Swap(ui, ui.sub, 14f, C.sub, lines = 2, align = TextAlign.Center)
            val lines = ui.lines
            androidx.compose.animation.AnimatedVisibility(ui.phase == UpdatePhase.Rest && ui.failure == null && lines.isNotEmpty(), enter = fadeIn() + expandVertically(Fold), exit = fadeOut(tween(160)) + shrinkVertically(Fold)) {
                Column(Modifier.padding(top = 20.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    lines.forEach { l ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(G.Check, 20.dp, C.green, back = C.sheet)
                            Txt(l, 15f, Modifier.padding(start = 12.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
            GreenBar(ui, 48.dp, Modifier.fillMaxWidth())
            val busy = ui.phase != UpdatePhase.Rest && ui.failure == null
            val later by animateFloatAsState(if (busy) 0f else 1f, tween(180), label = "later")
            Box(
                Modifier.padding(top = 4.dp).fillMaxWidth().height(48.dp).graphicsLayer { alpha = later }.press(0.97f) { if (!busy) ui.later() },
                contentAlignment = Alignment.Center,
            ) { Txt("Not now", 15f, weight = Bold) }
            Spacer(Modifier.height(4.dp))
        }
    }
}

// (c) A strip above the mini player, built like it: the icon where the cover is, two lines, the action at the right
// and the download as the thin line along the bottom.

@Composable
fun UpdateStrip(ui: UpdateUi) {
    AnimatedVisibility(ui.visible, enter = fadeIn(Motion.fadeIn) + expandVertically(Fold), exit = fadeOut(Motion.fadeOut) + shrinkVertically(Fold)) {
        Box(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp).fillMaxWidth().height(56.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF1C4A2F))) {
            Row(Modifier.fillMaxSize().padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                AppTile(40.dp, 4.dp, done = ui.phase == UpdatePhase.Installing)
                Column(Modifier.padding(start = 10.dp).weight(1f)) {
                    Txt(if (ui.failure != null) ui.title else "New version ${ui.release?.versionName.orEmpty()}", 13.5f, weight = Bold)
                    val second = if (ui.phase == UpdatePhase.Rest && ui.failure == null && !ui.permission) ui.lines.firstOrNull() ?: ui.sub else ui.sub
                    Swap(ui, second, 13f, C.sub)
                }
                val busy = ui.phase != UpdatePhase.Rest && ui.failure == null
                AnimatedContent(busy && !ui.awaiting, transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(150)) }, label = "end") { b ->
                    if (b) Box(Modifier.size(width = 56.dp, height = 40.dp), contentAlignment = Alignment.Center) {
                        Txt(if (ui.phase == UpdatePhase.Installing) "" else "${(ui.progress * 100).toInt()}%", 13f, color = C.text, weight = Bold)
                    }
                    else Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.height(32.dp).clip(CircleShape).background(C.green).press(0.95f) { ui.press() }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                            Txt(ui.button, 13f, color = Color.Black, weight = Bold)
                        }
                        if (!ui.awaiting) Box(Modifier.size(40.dp).label("Not now").press(0.9f) { ui.later() }, contentAlignment = Alignment.Center) {
                            Icon(G.CloseSmall, 16.dp, C.sub, back = Color(0xFF1C4A2F))
                        }
                    }
                }
            }
            // The download, as the mini player's playing line: thin, along the bottom, inside the rounded corners.
            val busy = ui.phase != UpdatePhase.Rest && ui.failure == null
            val line by animateFloatAsState(if (busy) ui.progress else 0f, tween(220), label = "line")
            if (busy) Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 8.dp).fillMaxWidth().height(2.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(line).background(C.green))
            }
        }
    }
}
