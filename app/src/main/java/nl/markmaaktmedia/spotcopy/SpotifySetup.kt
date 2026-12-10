package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Opens Set up Spotify (set by the app), from Account. */
object SpotifySetup {
    var open: () -> Unit = {}
}

/**
 * Setting up Spotify, as numbered steps in the order you do them (Mark, 2026-12-02: "ik zie niet wat ik waar moet
 * invullen"). Each step says where on developer.spotify.com, shows what to fill in with a copy button per line, and gets
 * a green tick once it is done; a step that needs the one before waits for it.
 */
@Composable
fun SpotifySetupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var opened by remember { mutableStateOf(Store.flag("spotifyDashboard", false)) }
    val dashboardDone = opened || Spotify.clientId.isNotBlank()
    val idDone = Spotify.clientId.isNotBlank()
    val loggedIn = Spotify.loggedIn
    val problem = SpotifyPhone.problem
    val appDone = SpotifyPhone.allowed
    // Filled in right on the dashboard: the login comes back here (redirect URI) and the Spotify app knows this app (package, SHA1).
    val settingsDone = loggedIn && problem != SpotifyEngine.Problem.Dashboard
    Column(Modifier.fillMaxSize().background(C.bg)) {
        SettingsTop("Set up Spotify", onBack)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(top = 16.dp, bottom = 200.dp)) {
            Txt(
                "Spotify songs play in SpotCopy through the Spotify app on this phone. Set it up once, in this order.",
                14f, Modifier.padding(horizontal = 16.8.dp), color = C.sub, lines = 3,
            )
            Spacer(Modifier.height(12.dp))

            Step(1, "Open your app on the Spotify dashboard", dashboardDone) {
                Note("The app you made for PixelPlayer or the Mac works too. No app yet? Create one there.")
                Path("developer.spotify.com › Dashboard")
                Spacer(Modifier.height(10.dp))
                OutlinePill("Open dashboard") { opened = true; Store.setFlag("spotifyDashboard", true); SpotifyPhone.openDashboard(context) }
            }

            Step(2, "Fill this in and save", settingsDone) {
                Path("Your app › Settings › Edit")
                Spacer(Modifier.height(6.dp))
                Copyable("Redirect URIs", Spotify.REDIRECT, context)
                Copyable("Android packages › Package name", context.packageName, context)
                Copyable("Android packages › SHA1 fingerprint", remember { SpotifyPhone.sha1(context) }, context)
                Field("APIs used", "Tick Web API and Android")
                Note("Then tap Save at the bottom.")
                if (problem == SpotifyEngine.Problem.Dashboard) Warn("Spotify doesn't know this app yet. Check the package name and SHA1, then Save.")
            }

            Step(3, "Paste the Client ID", idDone) {
                if (Spotify.builtIn.isNotEmpty() && Spotify.clientId == Spotify.builtIn) {
                    Note("This copy of SpotCopy has it built in.")
                } else {
                    Path("Your app › Settings › Basic Information › Client ID")
                    Spacer(Modifier.height(10.dp))
                    ClientIdField(context)
                }
            }

            Step(4, "Log in with Spotify", loggedIn, waiting = !idDone) {
                if (loggedIn) {
                    Note(Spotify.name?.let { "Logged in as $it." } ?: "Logged in.")
                    Spacer(Modifier.height(10.dp))
                    OutlinePill("Log out") { Ask.open = Ask.Kind.SpotifyLogOut }
                } else {
                    Note(Spotify.problem ?: if (Spotify.loggingIn) "Logging in…" else "Opens Spotify's login page. Tap Agree there.")
                    Spacer(Modifier.height(10.dp))
                    // The Client ID field lets go first, so its keyboard doesn't come back with Spotify's answer.
                    GreenPill("Log in", enabled = idDone) { focus.clearFocus(); if (idDone) Spotify.logIn(context) else Toast.show("Paste the Client ID first") }
                }
            }

            val installed = remember(problem, SpotifyPhone.checking) { SpotifyPhone.installed(context) }
            Step(5, "Connect the Spotify app", appDone, waiting = !loggedIn, last = true) {
                when {
                    !installed -> {
                        Note("Install the Spotify app on this phone and log in to it (Premium).")
                        Spacer(Modifier.height(10.dp))
                        GreenPill("Get Spotify") { SpotifyPhone.getApp(context) }
                    }
                    appDone -> Note("Connected. Spotify songs play here through the Spotify app.")
                    else -> {
                        Note(if (SpotifyPhone.checking) "Connecting…" else "Needs the Spotify app logged in, with Premium. The first time it asks to allow SpotCopy: tap Agree.")
                        if (problem != null && problem != SpotifyEngine.Problem.Dashboard) Warn(SpotifyPhone.text(problem) + ".")
                        Spacer(Modifier.height(10.dp))
                        GreenPill("Connect", enabled = loggedIn) {
                            if (!loggedIn) Toast.show("Log in with Spotify first") else (context as? android.app.Activity)?.let(SpotifyPhone::tryConnect)
                        }
                    }
                }
            }
        }
    }
}

/**
 * One step: its number in a ring (a green tick once done) with a line down to the next step, the title, and what to do.
 * A step that waits for the one before is dimmed.
 */
@Composable
private fun Step(n: Int, title: String, done: Boolean, waiting: Boolean = false, last: Boolean = false, body: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 16.8.dp, end = 16.8.dp).then(if (waiting) Modifier.graphicsLayer { alpha = 0.4f } else Modifier)) {
        Column(Modifier.width(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(12.dp))
            if (done) {
                Icon(G.Check, 28.dp, C.green, back = C.bg)
            } else {
                Box(Modifier.size(28.dp).border(1.5.dp, C.sub, CircleShape), contentAlignment = Alignment.Center) { Txt("$n", 14f, weight = Bold) }
            }
        }
        Column(Modifier.weight(1f).padding(start = 14.dp, top = 15.dp, bottom = if (last) 0.dp else 22.dp)) {
            Txt(title, 16f, weight = Bold, lines = 2)
            Spacer(Modifier.height(6.dp))
            body()
        }
    }
}

@Composable
private fun Note(text: String) = Txt(text, 13f, color = C.sub, lines = 4)

@Composable
private fun Warn(text: String) = Txt(text, 13f, Modifier.padding(top = 6.dp), color = Color(0xFFF15E6C), lines = 3)

/** Where something is on the dashboard, in bold, as MarkMySteps writes it. */
@Composable
private fun Path(text: String) = Txt(text, 13f, Modifier.padding(top = 2.dp), weight = Bold, lines = 2)

/** A field on the dashboard and what goes in it, without a copy button. */
@Composable
private fun Field(label: String, value: String) {
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Txt(label, 12f, color = C.sub)
        Txt(value, 15f, Modifier.padding(top = 2.dp), lines = 2)
    }
}

/** A field on the dashboard with its exact value shown, and a button that copies the value. */
@Composable
private fun Copyable(label: String, value: String, context: android.content.Context) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Txt(label, 12f, color = C.sub)
            // A long value (the SHA1) breaks only after a colon, never inside a pair; the copy is the value itself.
            Txt(value.replace(":", ":\u200B"), 15f, Modifier.padding(top = 2.dp), lines = 2)
        }
        Spacer(Modifier.width(12.dp))
        OutlinePill("Copy") {
            context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText(label, value))
            Toast.show("Copied")
        }
    }
}

/** The Client ID: typed or pasted, saved as it changes; Paste takes it from the clipboard. */
@Composable
private fun ClientIdField(context: android.content.Context) {
    val focus = LocalFocusManager.current
    var text by remember { mutableStateOf(Spotify.clientId.takeIf { Spotify.builtIn.isEmpty() || it != Spotify.builtIn }.orEmpty()) }
    fun save(v: String) { text = v.filter { it.isLetterOrDigit() }; Spotify.setClient(text) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF2A2A2A)).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) Txt("Client ID", 15f, color = C.sub)
            BasicTextField(
                text, ::save, Modifier.fillMaxWidth(), singleLine = true,
                textStyle = TextStyle(color = C.text, fontSize = 15.sp, fontFamily = Sans, textGeometricTransform = narrow),
                cursorBrush = SolidColor(C.green),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            )
        }
        OutlinePill("Paste") {
            val clip = context.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip
            val pasted = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
            if (pasted.isEmpty()) Toast.show("Nothing to paste") else save(pasted)
        }
    }
}

/** Spotify's green pill for the one thing to do in a step; grey while it has to wait. */
@Composable
private fun GreenPill(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier.height(36.dp).clip(CircleShape).background(if (enabled) C.green else Color(0xFF3E3E3E)).press(0.95f, onClick).padding(horizontal = 20.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(label, 14f, color = if (enabled) Color.Black else C.sub, weight = Bold) }
}
