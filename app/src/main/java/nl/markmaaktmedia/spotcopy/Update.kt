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
import nl.markmaaktmedia.markupdate.releaseHighlights
import java.util.Locale

/**
 * A new version, in a sheet as Spotify tells you about something new (Mark chose it on 29 Nov 2026: a small green mark,
 * up to three lines of what is new). What finds, downloads and installs it is the updater all of Mark's apps share
 * (markupdate, from Keeper): after Update it downloads and installs straight away, no second tap.
 */
enum class UpdatePhase { Rest, Busy, Installing }

/** The version Settings asked to see again: the sheet then shows, also after Not now. */
object UpdateAgain {
    var tag by mutableStateOf<String?>(null)
}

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
    /**
     * Up to three lines of what is new: from changelog.json on the release's tag or from the release text, whichever has
     * more (the app speaks English). A debug build's preview shows what the newest version in the app's own changelog says.
     */
    val lines: List<String>
        get() {
            val r = release ?: return emptyList()
            if (r.tag == "preview") Changelog.entries.firstOrNull()?.let { return it.lines.take(3) }
            val notes = r.highlights(dutch = false, max = 3)
            val body = releaseHighlights(r.body, dutch = false, max = 3)
            return if (body.size > notes.size) body else notes
        }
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
    // A check that failed says so in Settings; the sheet only tells of a failure while updating.
    val failed = (state as? UpdateState.Failed)?.takeIf { it.release != null }
    val visible = failed != null || (release != null && (release.tag != dismissed || release.tag == UpdateAgain.tag))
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

private val Fold = spring<androidx.compose.ui.unit.IntSize>(dampingRatio = 0.9f, stiffness = 380f)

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

@Composable
fun UpdateSheetContent(ui: UpdateUi) {
    Sheet {
        Column(Modifier.padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(18.dp))
            // Small, and only the green mark: the app's own round with its three arcs, no tile or ring around it. It
            // becomes a green tick once it installs.
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                AnimatedContent(ui.phase == UpdatePhase.Installing, transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(160)) }, label = "mark") { d ->
                    if (d) Icon(G.Check, 48.dp, C.green, back = C.sheet)
                    // The round is 56 of the icon's 108 units.
                    else Image(painterResource(R.drawable.ic_fg), null, Modifier.requiredSize(48.dp * 108f / 56f))
                }
            }
            Spacer(Modifier.height(14.dp))
            Txt(if (ui.failure != null) ui.title else "${ui.title} is here", 20f, weight = Bold, align = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
            Swap(ui, ui.sub, 14f, C.sub, lines = 2, align = TextAlign.Center)
            val lines = ui.lines
            androidx.compose.animation.AnimatedVisibility(ui.phase == UpdatePhase.Rest && ui.failure == null && lines.isNotEmpty(), enter = fadeIn() + expandVertically(Fold), exit = fadeOut(tween(160)) + shrinkVertically(Fold)) {
                Column(Modifier.padding(top = 18.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    lines.forEach { l ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(G.Check, 18.dp, C.green, back = C.sheet)
                            Txt(l, 15f, Modifier.padding(start = 12.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(22.dp))
            GreenBar(ui, 48.dp, Modifier.fillMaxWidth())
            // Once it downloads, Not now folds away and the bar settles down to the bottom with the sheet (Mark: it shouldn't
            // float over the empty room).
            val busy = ui.phase != UpdatePhase.Rest && ui.failure == null
            androidx.compose.animation.AnimatedVisibility(!busy, enter = fadeIn(tween(220)) + expandVertically(Fold), exit = fadeOut(tween(140)) + shrinkVertically(Fold)) {
                Box(Modifier.padding(top = 2.dp).fillMaxWidth().height(48.dp).press(0.97f) { ui.later() }, contentAlignment = Alignment.Center) {
                    Txt("Not now", 15f, weight = Bold)
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

/** One version as What's new in Settings lists it, written by hand in changelog.json at the repo root. */
class ChangeEntry(val version: String, val date: String, val title: String, val new: List<String>, val better: List<String>, val fixed: List<String>) {
    val lines: List<String> get() = new + better + fixed
}

/** The changelog the build copies into the app, newest first; empty if it is missing. */
object Changelog {
    var entries: List<ChangeEntry> = emptyList()
        private set

    fun init(context: android.content.Context) {
        entries = runCatching {
            val array = org.json.JSONArray(context.assets.open("changelog.json").bufferedReader().use { it.readText() })
            (0 until array.length()).map { array.getJSONObject(it) }.map { e ->
                val en = e.getJSONObject("en")
                fun list(key: String) = en.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                ChangeEntry(e.getString("version"), e.optString("date"), en.optString("title"), list("new"), list("better"), list("fixed"))
            }
        }.getOrDefault(emptyList())
    }
}
