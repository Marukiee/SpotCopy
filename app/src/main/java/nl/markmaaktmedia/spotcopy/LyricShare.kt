package nl.markmaaktmedia.spotcopy

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Spotify's lyric sharing, after "Select Lyrics" on the lyrics page (looked at on the Oppo): a sheet with a card in
 * the song's colour (small cover, title, "Song · artist", the lines you picked big and bold), a switch between that and
 * a song card, "Edit lyrics" to pick again, and the ways to share it: as a picture to WhatsApp, Instagram or Messages,
 * the lyrics copied as text, or any other app. The card carries SpotCopy's name, not Spotify's logo.
 */
@Composable
fun LyricShareSheet(item: Item, lines: List<String>, color: Color, onEdit: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var lyricsCard by remember { mutableStateOf(true) }
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    androidx.activity.compose.BackHandler { onClose() }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)).tap { onClose() })
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(C.sheet).tap()
                .padding(bottom = nav + 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.padding(top = 10.dp).size(36.dp, 4.dp).clip(CircleShape).background(Color(0xFF636363)))
            Spacer(Modifier.height(20.dp))
            // The card as it will look.
            // Measured on Spotify's: 347 dp wide, 25 dp inside, a 48.6 dp cover with title and "Song · artist" at 19 sp,
            // the lines at 31.5 sp bold.
            Column(Modifier.padding(horizontal = 32.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(color).padding(24.8.dp)) {
                if (lyricsCard) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Cover(item.album.cover, 48.6.dp, 4.dp)
                        Column(Modifier.padding(start = 20.dp)) {
                            Txt(item.track.title, 19f, weight = Bold)
                            Txt("Song · " + item.track.artistLine(), 19f)
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                        Txt(lines.joinToString("\n"), if (lines.sumOf { it.length } > 90) 25f else 31.5f, weight = Bold, lines = 8)
                    }
                } else {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Cover(item.album.cover, 170.dp, 6.dp) }
                    Txt(item.track.title, 20f, weight = Bold)
                    Txt(item.track.artistLine(), 14f, color = Color.White.copy(alpha = 0.85f))
                    Spacer(Modifier.height(12.dp))
                }
                Txt("SpotCopy", 13f, weight = Bold)
            }
            Spacer(Modifier.height(14.dp))
            // Song or Lyrics, as Spotify's switch.
            Row(Modifier.height(34.dp).clip(CircleShape).background(Color(0xFF2A2A2A)).padding(2.dp)) {
                listOf("Song" to false, "Lyrics" to true).forEach { (label, lyr) ->
                    val on = lyricsCard == lyr
                    Box(
                        Modifier.width(157.dp).fillMaxSize().clip(CircleShape).background(if (on) Color.White else Color.Transparent).press(0.97f) { lyricsCard = lyr },
                        contentAlignment = Alignment.Center,
                    ) { Txt(label, 13f, color = if (on) Color.Black else Color.White, weight = if (on) Bold else androidx.compose.ui.text.font.FontWeight.Normal) }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier.height(32.dp).clip(CircleShape).background(Color(0xFF333333)).press(0.96f, onEdit).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(G.Pencil, 14.dp, Color.White, back = Color(0xFF333333))
                Txt("Edit lyrics", 13f, Modifier.padding(start = 8.dp), weight = Bold)
            }
            Spacer(Modifier.height(20.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFF2A2A2A)))
            Spacer(Modifier.height(16.dp))
            // Where to: apps that are on this phone show with their own icon.
            val pm = context.packageManager
            fun installed(pkg: String) = runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess
            val sms = remember { android.provider.Telephony.Sms.getDefaultSmsPackage(context) }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                Target(label = "Copy lyrics", icon = { Icon(G.Link, 21.dp, Color.White, back = Color(0xFF2A2A2A)) }) {
                    val clip = context.getSystemService(ClipboardManager::class.java)
                    clip?.setPrimaryClip(ClipData.newPlainText("Lyrics", lines.joinToString("\n") + "\n\n" + item.track.title + " by " + item.track.artistLine()))
                    Toast.show("Lyrics copied"); onClose()
                }
                listOfNotNull(
                    "com.whatsapp".takeIf(::installed)?.let { it to "WhatsApp" },
                    "com.instagram.android".takeIf(::installed)?.let { it to "Instagram" },
                    sms?.takeIf(::installed)?.let { it to "Messages" },
                ).forEach { (pkg, label) ->
                    Target(label = label, icon = { AppIcon(pkg) }) {
                        scope.launch { send(context, item, lines, color, lyricsCard, pkg); onClose() }
                    }
                }
                Target(label = "More", icon = { Icon(G.Dots, 3.4.dp, Color.White, back = Color(0xFF2A2A2A)) }) {
                    scope.launch { send(context, item, lines, color, lyricsCard, null); onClose() }
                }
            }
        }
    }
}

@Composable
private fun Target(label: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    Column(Modifier.width(68.dp).press(0.94f, onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0xFF2A2A2A)), contentAlignment = Alignment.Center) { icon() }
        Txt(label, 12f, Modifier.padding(top = 8.dp), lines = 2, align = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** An app's own icon, as Android's share sheets show it. */
@Composable
private fun AppIcon(pkg: String) {
    val context = LocalContext.current
    val bitmap = remember(pkg) {
        runCatching {
            val d = context.packageManager.getApplicationIcon(pkg)
            Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888).also { b -> Canvas(b).let { c -> d.setBounds(0, 0, 144, 144); d.draw(c) } }.asImageBitmap()
        }.getOrNull()
    }
    if (bitmap != null) Image(bitmap, null, Modifier.size(52.dp).clip(CircleShape), contentScale = ContentScale.Crop)
}

/** Draws the card as a picture and hands it to [pkg] (or Android's share sheet). */
private suspend fun send(context: Context, item: Item, lines: List<String>, color: Color, lyricsCard: Boolean, pkg: String?) {
    val uri = withContext(Dispatchers.IO) { runCatching { card(context, item, lines, color, lyricsCard) }.getOrNull() }
    val text = item.track.title + " by " + item.track.artistLine()
    val send = Intent(Intent.ACTION_SEND).apply {
        if (uri != null) { type = "image/png"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        else { type = "text/plain"; putExtra(Intent.EXTRA_TEXT, lines.joinToString("\n") + "\n\n" + text) }
        putExtra(Intent.EXTRA_TEXT, if (uri != null) text else lines.joinToString("\n") + "\n\n" + text)
        if (pkg != null) setPackage(pkg)
    }
    runCatching { context.startActivity(if (pkg == null) Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) else send.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { Toast.show("Couldn't open that app") }
}

/** The card as a 1080 by 1080 picture in the app's cache, ready to share. */
private suspend fun card(context: Context, item: Item, lines: List<String>, color: Color, lyricsCard: Boolean): android.net.Uri {
    val size = 1080
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val c = Canvas(bitmap)
    c.drawColor(color.toArgb())
    val pad = 77f
    val bold = OwnFont.typeface(context, 700)
    val regular = OwnFont.typeface(context, 400)
    val cover = runCatching {
        val r = coil.Coil.imageLoader(context).execute(coil.request.ImageRequest.Builder(context).data(item.album.cover).size(if (lyricsCard) 160 else 560).allowHardware(false).build())
        ((r as? coil.request.SuccessResult)?.drawable as? BitmapDrawable)?.bitmap
    }.getOrNull()
    fun text(s: String, px: Float, face: android.graphics.Typeface, alpha: Int = 255) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = px; typeface = face; this.color = android.graphics.Color.WHITE; this.alpha = alpha }
    fun layout(s: String, p: TextPaint, w: Int) = StaticLayout.Builder.obtain(s, 0, s.length, p, w).setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.05f).build()
    if (lyricsCard) {
        val coverPx = 152f
        cover?.let { c.drawBitmap(it, null, RectF(pad, pad, pad + coverPx, pad + coverPx), Paint(Paint.FILTER_BITMAP_FLAG)) }
        c.drawText(item.track.title, pad + coverPx + 62f, pad + 66f, text(item.track.title, 59f, bold))
        c.drawText("Song · " + item.track.artistLine(), pad + coverPx + 62f, pad + 136f, text("", 59f, regular))
        val body = lines.joinToString("\n")
        val big = layout(body, text(body, if (body.length > 90) 78f else 98f, bold), (size - 2 * pad).toInt())
        c.save(); c.translate(pad, (size - big.height) / 2f + 20f); big.draw(c); c.restore()
    } else {
        val coverPx = 560f
        cover?.let { c.drawBitmap(it, null, RectF((size - coverPx) / 2, pad + 40f, (size + coverPx) / 2, pad + 40f + coverPx), Paint(Paint.FILTER_BITMAP_FLAG)) }
        c.drawText(item.track.title, pad, pad + 40f + coverPx + 110f, text(item.track.title, 60f, bold))
        c.drawText(item.track.artistLine(), pad, pad + 40f + coverPx + 170f, text("", 42f, regular, 220))
    }
    c.drawText("SpotCopy", pad, size - pad, text("SpotCopy", 46f, bold))
    val dir = File(context.cacheDir, "share").apply { mkdirs() }
    val file = File(dir, "lyrics.png")
    file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    return FileProvider.getUriForFile(context, context.packageName + ".files", file)
}
