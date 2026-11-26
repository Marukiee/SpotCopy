package nl.markmaaktmedia.spotcopy

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The first start: a welcome in Spotify's manner (big bold words in the middle, a green pill and an outlined one), then
 * only the steps still needed: the music on this phone, logging in to Navidrome, and, with a server, whether your mixes
 * should be saved to it as playlists. Someone who used SpotCopy before this existed only gets that last question, once.
 * Developer options can show it all again.
 */
object Onboarding {
    enum class Page { Welcome, Music, Server, Login, Mixes, Name }

    var page by mutableStateOf<Page?>(null)
        private set

    /** At start, once the saved login is back: everything the very first time, else only the mixes question if never asked. */
    fun init(usedBefore: Boolean) {
        if (!Store.flag("onboarded", false)) {
            if (!usedBefore) { page = Page.Welcome; return }
            Store.setFlag("onboarded", true)
        }
        if (Navidrome.connected && !Prefs.mixAsked) page = Page.Mixes
    }

    fun again() { page = Page.Welcome }

    fun show(p: Page?) {
        page = p
        if (p == null) Store.setFlag("onboarded", true)
    }
}

@Composable
fun OnboardingScreen(starts: Starts) {
    var loginFrom by remember { mutableStateOf(Onboarding.Page.Server) }
    val order = listOf(Onboarding.Page.Welcome, Onboarding.Page.Music, Onboarding.Page.Server, Onboarding.Page.Mixes, Onboarding.Page.Name)
    fun needed(p: Onboarding.Page) = when (p) {
        Onboarding.Page.Music -> starts.needsAccess
        Onboarding.Page.Server -> !Navidrome.connected
        Onboarding.Page.Mixes -> Navidrome.connected
        Onboarding.Page.Name -> true
        else -> false
    }
    fun next(after: Onboarding.Page) = Onboarding.show(order.drop(order.indexOf(after) + 1).firstOrNull(::needed))
    fun login(from: Onboarding.Page) { loginFrom = from; Onboarding.show(Onboarding.Page.Login) }
    val loginDone = { if (Navidrome.connected) next(loginFrom) else Onboarding.show(loginFrom) }
    BackHandler(Onboarding.page == Onboarding.Page.Login) { Onboarding.show(loginFrom) }

    AnimatedContent(Onboarding.page, transitionSpec = { fadeIn(Motion.fadeIn) togetherWith fadeOut(Motion.fadeOut) }, label = "onboarding") { page ->
        when (page) {
            Onboarding.Page.Welcome -> Step(
                art = { Welcome() }, title = "All your music.\nIn one place.", text = null,
                yes = "Get started", onYes = { next(Onboarding.Page.Welcome) },
                no = "Log in to Navidrome", outlined = true, onNo = { login(Onboarding.Page.Welcome) },
            )
            Onboarding.Page.Music -> Step(
                art = { PhoneArt() }, title = "Music on this phone",
                text = "Let SpotCopy see the songs on this phone, so you can play them here.",
                yes = "Allow access", onYes = { starts.allow(); next(Onboarding.Page.Music) },
                no = "Not now", onNo = { next(Onboarding.Page.Music) },
            )
            Onboarding.Page.Server -> Step(
                art = { ServerArt() }, title = "Got a Navidrome server?",
                text = "Log in to play your whole library here, with your likes, playlists and play counts.",
                yes = "Log in", onYes = { login(Onboarding.Page.Server) },
                no = "Skip", onNo = { next(Onboarding.Page.Server) },
            )
            Onboarding.Page.Login -> LoginScreen(onBack = loginDone)
            Onboarding.Page.Mixes -> Step(
                art = { Mixes() }, title = "Save your mixes to Navidrome?",
                text = "Your Daily Mixes become playlists on your server, so every app you use shows the same ones. You can change this in Settings.",
                yes = "Save my mixes", onYes = { Prefs.changeMixSync(true); next(Onboarding.Page.Mixes) },
                no = "Not now", onNo = { Prefs.changeMixSync(false); next(Onboarding.Page.Mixes) },
            )
            Onboarding.Page.Name -> {
                var name by remember { mutableStateOf(Store.name.ifBlank { Navidrome.user.substringBefore('@').replaceFirstChar { it.uppercase() } }) }
                Step(
                    art = null, title = "What should we call you?",
                    text = "Used in Made for you and on your playlists.",
                    extra = { NameInput(name) { name = it } },
                    yes = "Done", onYes = { if (name.isNotBlank()) Store.rename(name.trim()); Store.setFlag("askedName", true); next(Onboarding.Page.Name) },
                    no = "Skip", onNo = { Store.setFlag("askedName", true); next(Onboarding.Page.Name) },
                )
            }
            null -> Box(Modifier)
        }
    }
}

/**
 * One step: the picture, the words under it, the green pill and the second choice at the bottom. Without a picture
 * (your name) the words and the field stand in the middle of the screen.
 */
@Composable
private fun Step(art: (@Composable () -> Unit)?, title: String, text: String?, extra: (@Composable () -> Unit)? = null, yes: String, onYes: () -> Unit, no: String, outlined: Boolean = false, onNo: () -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(
        Modifier.fillMaxSize().background(C.bg).tap {}.imePadding().padding(top = top, bottom = bottom + 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (art != null) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { art() }
        else Spacer(Modifier.weight(1f))
        Txt(title, 28f, Modifier.padding(horizontal = 32.dp), weight = Bold, align = TextAlign.Center, lines = 3)
        if (text != null) Txt(text, 15f, Modifier.padding(start = 40.dp, end = 40.dp, top = 12.dp), color = C.sub, align = TextAlign.Center, lines = 4)
        extra?.invoke()
        if (art == null) Spacer(Modifier.weight(1f)) else Spacer(Modifier.height(40.dp))
        Box(
            Modifier.padding(horizontal = 32.dp).fillMaxWidth().height(48.dp).clip(CircleShape).background(C.green).press(0.97f, onYes),
            contentAlignment = Alignment.Center,
        ) { Txt(yes, 16f, color = Color.Black, weight = Bold) }
        Spacer(Modifier.height(8.dp))
        Box(
            Modifier.padding(horizontal = 32.dp).fillMaxWidth().height(48.dp).clip(CircleShape)
                .then(if (outlined) Modifier.border(1.dp, Color(0xFF7C7C7C), CircleShape) else Modifier).press(0.97f, onNo),
            contentAlignment = Alignment.Center,
        ) { Txt(no, 16f, weight = Bold) }
    }
}

/** The welcome picture: tiles in the Daily Mix colours, tilted, fading into the black, with the app's icon over them. */
@Composable
private fun Welcome() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.rotate(-12f).offset(x = 36.dp, y = (-24).dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in 0..2) Row(Modifier.offset(x = 36.dp * (row - 1)), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (col in 0..2) {
                    val (deep, light) = mixPair(row * 3 + col)
                    Box(Modifier.size(104.dp).clip(RoundedCornerShape(8.dp)).background(Brush.linearGradient(listOf(light, deep))))
                }
            }
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to C.bg.copy(alpha = 0.15f), 0.55f to C.bg.copy(alpha = 0.55f), 1f to C.bg)))
        Logo(76.dp, Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp))
    }
}

/** For choosing the app icon: "a", "b" or "c" from the test intent shows that one (until Mark has picked). */
var iconTry: String? = null

/** SpotCopy's logo: the green round of the app icon, as large as [size]. */
@Composable
private fun Logo(size: Dp, modifier: Modifier = Modifier) {
    val icon = when (iconTry) { "a" -> R.drawable.ic_fg_a; "b" -> R.drawable.ic_fg_b; "c" -> R.drawable.ic_fg_c; "d" -> R.drawable.ic_fg_d; "e" -> R.drawable.ic_fg_e; else -> R.drawable.ic_fg }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        // The icon is drawn for a 108 dp adaptive icon; its green round is 66 of that.
        Image(painterResource(icon), null, Modifier.requiredSize(size * (108f / 66f)))
    }
}

/** The music page's picture: a phone with your albums on it, tilted, fading into the black. */
@Composable
private fun PhoneArt() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(30.dp)
        Column(
            Modifier.offset(y = 20.dp).rotate(-8f).size(184.dp, 360.dp).clip(shape).background(Color(0xFF181818)).border(3.dp, Color(0xFF3A3A3A), shape).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Like Home: your round letter and the chips, then albums two by two.
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(Color(0xFFF59B4C)))
                repeat(3) { Box(Modifier.size(width = if (it == 0) 18.dp else 34.dp, height = 12.dp).clip(CircleShape).background(Color(0xFF2E2E2E))) }
            }
            for (row in 0..3) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (col in 0..1) {
                    val (deep, light) = mixPair(row * 2 + col + 1)
                    Box(Modifier.size(74.dp).clip(RoundedCornerShape(4.dp)).background(Brush.linearGradient(listOf(light, deep))))
                }
            }
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.6f to C.bg.copy(alpha = 0.35f), 1f to C.bg)))
    }
}

/** The server page's picture: your server on its own, three slabs with a green light each, in a soft green glow. */
@Composable
private fun ServerArt() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.size(360.dp).background(Brush.radialGradient(listOf(C.green.copy(alpha = 0.16f), Color.Transparent))))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            repeat(3) { i ->
                val shape = RoundedCornerShape(14.dp)
                Row(
                    Modifier.size(260.dp, 64.dp).clip(shape)
                        .background(Brush.verticalGradient(listOf(Color(0xFF2A2A2A), Color(0xFF1C1C1C))))
                        .border(1.dp, Color(0xFF3A3A3A), shape).padding(horizontal = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // The light, with a little glow of its own; the middle one blinks green-white as if busy.
                    Box(Modifier.size(22.dp), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(22.dp).background(Brush.radialGradient(listOf(C.green.copy(alpha = 0.5f), Color.Transparent))))
                        Box(Modifier.size(9.dp).clip(CircleShape).background(if (i == 1) Color(0xFFB8F5CF) else C.green))
                    }
                    Spacer(Modifier.size(14.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Box(Modifier.size(76.dp, 6.dp).clip(CircleShape).background(Color(0xFF444444)))
                        Box(Modifier.size(48.dp, 6.dp).clip(CircleShape).background(Color(0xFF363636)))
                    }
                    Spacer(Modifier.weight(1f))
                    // Drive bays.
                    repeat(5) { Box(Modifier.padding(start = 6.dp).size(5.dp, 26.dp).clip(CircleShape).background(Color(0xFF151515)).border(1.dp, Color(0xFF333333), CircleShape)) }
                }
            }
        }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.75f to Color.Transparent, 1f to C.bg)))
    }
}

/** Two of your Daily Mixes fanned out (their real covers when the library is there already). */
@Composable
private fun Mixes() {
    val mixes = Lib.mixes
    Box(contentAlignment = Alignment.Center) {
        for (i in 1 downTo 0) {
            val art = mixes.getOrNull(i)?.let(Lib::mixArt) ?: Art.Mix(null, i + 1, 0)
            // The one behind leans left and higher, so its name in the corner stays in sight.
            ArtView(art, 150.dp, 6.dp, Modifier.offset(x = if (i == 0) 40.dp else (-48).dp, y = if (i == 0) 10.dp else (-20).dp).rotate(if (i == 0) 6f else -8f))
        }
    }
}

/** The name field: big and in the middle, a line under it, as the name sheet. */
@Composable
private fun NameInput(value: String, onChange: (String) -> Unit) {
    androidx.compose.foundation.text.BasicTextField(
        value, onChange,
        Modifier.padding(start = 40.dp, end = 40.dp, top = 28.dp).fillMaxWidth(),
        singleLine = true,
        textStyle = androidx.compose.ui.text.TextStyle(color = C.text, fontSize = androidx.compose.ui.unit.TextUnit(24f, androidx.compose.ui.unit.TextUnitType.Sp), fontFamily = Sans, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, textAlign = TextAlign.Center, textGeometricTransform = narrow),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(C.green),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Words, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
        decorationBox = { field ->
            Column {
                Box(Modifier.fillMaxWidth().padding(bottom = 8.dp), contentAlignment = Alignment.Center) {
                    if (value.isEmpty()) Txt("Your name", 24f, color = C.dim, weight = Bold)
                    field()
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(C.sub))
            }
        },
    )
}
