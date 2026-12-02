package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.Dp

/**
 * The app's own icons. Shuffle, repeat, skip, queue and connect follow the shapes measured on Mark's Spotify screenshots
 * for PixelPlayer Mac (UI/Glyphs.swift there); the rest are drawn in the same weight, about a tenth of the width.
 */
enum class G(val aspect: Float = 1f) {
    Home, HomeOn, Search, SearchOn, Library, LibraryOn, Create,
    Shuffle(160f / 146f), Loop(160f / 148f), Prev, Next, Queue, Connect(160f / 150f),
    AddCircle, Check, Play, Pause, More, MoreVert, Back, Down, Share, Download, Sort, Grid, Pin,
    Speaker, Phone, Heart, Bars, Clock, Settings, Plus, Close, Note, Person, Disc, SearchField, Radio, Expand, AddQueue(160f / 150f), Moon, Tick(1.3f), Downloaded, Handle, Timer, Checkbox, CheckSmall, CloseSmall, Trash, SwipeQueue, DevicePhone(74f / 106f), DeviceSpeaker, DeviceGroup, Bluetooth, Dots, Chevron, LyricsTile(59f / 53f), Stats, Recents, Gear(63f / 62f),
    SetAccount, SetContent(19f / 42f), SetPlayback(61f / 59f), SetDevices(63f / 53f), SetOffline, SetQuality(53f / 58f), SetAbout, SetUpdates,
    SetPrivacy(47f / 56f), DataSaver(53f / 48f), OfflineTile(59f / 57f), PrivateTile(63f / 55f), Pencil, Link(56f / 57f), Queued, Code, ListView,
}

/**
 * Icons traced from Spotify Android on a phone at the same density (420 dpi): cut out at the exact button bounds,
 * traced to a vector, and laid over the original to check. Their size in dp is what they measure there.
 */
private val traced = mapOf(
    G.Prev to R.drawable.ic_sp_previous, G.Next to R.drawable.ic_sp_next, G.Shuffle to R.drawable.ic_sp_shuffle,
    G.Loop to R.drawable.ic_sp_repeat, G.Play to R.drawable.ic_sp_play, G.Pause to R.drawable.ic_sp_pause,
    G.MoreVert to R.drawable.ic_sp_more_vert, G.Check to R.drawable.ic_sp_like_on, G.AddCircle to R.drawable.ic_sp_add,
    G.Connect to R.drawable.ic_sp_connect, G.Share to R.drawable.ic_sp_share, G.Queue to R.drawable.ic_sp_queue,
    G.Down to R.drawable.ic_sp_down, G.Back to R.drawable.ic_sp_back, G.Download to R.drawable.ic_sp_download,
    G.Sort to R.drawable.ic_sp_sort, G.Grid to R.drawable.ic_sp_grid, G.Pin to R.drawable.ic_sp_pin,
    G.Plus to R.drawable.ic_sp_plus, G.Create to R.drawable.ic_sp_plus, G.Home to R.drawable.ic_sp_home,
    G.HomeOn to R.drawable.ic_sp_home_on, G.Search to R.drawable.ic_sp_search, G.SearchOn to R.drawable.ic_sp_search_on,
    G.Library to R.drawable.ic_sp_library, G.LibraryOn to R.drawable.ic_sp_library_on, G.SearchField to R.drawable.ic_sp_search_field, G.Expand to R.drawable.ic_sp_expand,
    G.Radio to R.drawable.ic_sp_radio, G.Close to R.drawable.ic_sp_close, G.AddQueue to R.drawable.ic_sp_add_queue,
    G.Disc to R.drawable.ic_sp_album, G.Person to R.drawable.ic_sp_artist, G.Moon to R.drawable.ic_sp_sleep,
    G.Handle to R.drawable.ic_sp_queue_handle, G.Timer to R.drawable.ic_sp_timer, G.Checkbox to R.drawable.ic_sp_checkbox,
    G.CheckSmall to R.drawable.ic_sp_check_small, G.CloseSmall to R.drawable.ic_sp_close_small,
    G.Trash to R.drawable.ic_sp_trash, G.SwipeQueue to R.drawable.ic_sp_swipe_queue,
    G.DevicePhone to R.drawable.ic_sp_device_phone, G.DeviceSpeaker to R.drawable.ic_sp_device_speaker, G.DeviceGroup to R.drawable.ic_sp_device_group,
    G.Bluetooth to R.drawable.ic_sp_bluetooth, G.Dots to R.drawable.ic_sp_dots, G.Chevron to R.drawable.ic_sp_chevron,
    G.LyricsTile to R.drawable.ic_sp_lyrics, G.Stats to R.drawable.ic_sp_stats, G.Recents to R.drawable.ic_sp_recents, G.Gear to R.drawable.ic_sp_settings,
    G.SetAccount to R.drawable.ic_sp_set_account, G.SetContent to R.drawable.ic_sp_set_content, G.SetPlayback to R.drawable.ic_sp_set_playback,
    G.SetDevices to R.drawable.ic_sp_set_devices, G.SetOffline to R.drawable.ic_sp_set_offline, G.SetQuality to R.drawable.ic_sp_set_quality, G.SetAbout to R.drawable.ic_sp_set_about,
    G.SetPrivacy to R.drawable.ic_sp_set_privacy, G.DataSaver to R.drawable.ic_sp_datasaver, G.OfflineTile to R.drawable.ic_sp_offline, G.PrivateTile to R.drawable.ic_sp_private, G.Pencil to R.drawable.ic_sp_pencil, G.Link to R.drawable.ic_sp_link, G.Queued to R.drawable.ic_sp_queued,
)

/** One icon at a height; the width follows the icon's own proportions. */
@Composable
fun Icon(kind: G, size: Dp, color: Color = C.text, modifier: Modifier = Modifier, back: Color = C.bg) {
    val res = traced[kind]
    if (res != null) {
        val painter = androidx.compose.ui.res.painterResource(res)
        val ratio = painter.intrinsicSize.let { if (it.height > 0f) it.width / it.height else 1f }
        androidx.compose.foundation.Image(painter, null, modifier.size(size * ratio, size), colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(color))
        return
    }
    Canvas(modifier.size(size * kind.aspect, size)) { draw(kind, color, back) }
}

private fun DrawScope.n(x: Float, y: Float) = Offset(x * size.width, y * size.height)
private fun DrawScope.line(f: Float = 0.096f) = size.width * f

private fun DrawScope.stroke(path: Path, color: Color, width: Float, cap: StrokeCap = StrokeCap.Round, join: StrokeJoin = StrokeJoin.Round) =
    drawPath(path, color, style = Stroke(width = width, cap = cap, join = join))

private fun DrawScope.draw(kind: G, c: Color, back: Color) {
    val w = size.width
    val h = size.height
    when (kind) {
        G.Home, G.HomeOn -> {
            val house = Path().apply {
                moveTo(n(0.5f, 0.07f).x, n(0.5f, 0.07f).y)
                lineTo(n(0.93f, 0.42f).x, n(0.93f, 0.42f).y)
                lineTo(n(0.93f, 0.93f).x, n(0.93f, 0.93f).y)
                lineTo(n(0.07f, 0.93f).x, n(0.07f, 0.93f).y)
                lineTo(n(0.07f, 0.42f).x, n(0.07f, 0.42f).y)
                close()
            }
            if (kind == G.HomeOn) {
                house.fillType = PathFillType.EvenOdd
                house.addRect(Rect(n(0.39f, 0.6f), n(0.61f, 0.94f)))
                drawPath(house, c)
                stroke(house, c, line(0.05f))
            } else {
                stroke(house, c, line())
                val door = Path().apply {
                    moveTo(n(0.39f, 0.93f).x, n(0.39f, 0.93f).y); lineTo(n(0.39f, 0.62f).x, n(0.39f, 0.62f).y)
                    lineTo(n(0.61f, 0.62f).x, n(0.61f, 0.62f).y); lineTo(n(0.61f, 0.93f).x, n(0.61f, 0.93f).y)
                }
                stroke(door, c, line())
            }
        }
        G.Search, G.SearchOn -> {
            val lw = line(if (kind == G.SearchOn) 0.14f else 0.096f)
            drawCircle(c, radius = w * 0.33f, center = n(0.43f, 0.43f), style = Stroke(lw))
            drawLine(c, n(0.68f, 0.68f), n(0.93f, 0.93f), lw, StrokeCap.Round)
        }
        G.Library, G.LibraryOn -> {
            val lw = line(if (kind == G.LibraryOn) 0.13f else 0.096f)
            drawLine(c, n(0.12f, 0.07f), n(0.12f, 0.93f), lw, StrokeCap.Round)
            drawLine(c, n(0.4f, 0.07f), n(0.4f, 0.93f), lw, StrokeCap.Round)
            val slant = Path().apply {
                moveTo(n(0.6f, 0.13f).x, n(0.6f, 0.13f).y); lineTo(n(0.78f, 0.07f).x, n(0.78f, 0.07f).y)
                lineTo(n(0.95f, 0.87f).x, n(0.95f, 0.87f).y); lineTo(n(0.77f, 0.93f).x, n(0.77f, 0.93f).y); close()
            }
            if (kind == G.LibraryOn) drawPath(slant, c)
            stroke(slant, c, lw)
        }
        G.Create, G.Plus -> {
            val lw = line()
            drawLine(c, n(0.5f, 0.08f), n(0.5f, 0.92f), lw, StrokeCap.Round)
            drawLine(c, n(0.08f, 0.5f), n(0.92f, 0.5f), lw, StrokeCap.Round)
        }
        G.Shuffle -> {
            val lw = line()
            val p = Path().apply {
                moveTo(0f, 0.14f * h); lineTo(0.12f * w, 0.14f * h); quadraticTo(0.21f * w, 0.14f * h, 0.29f * w, 0.37f * h)
                moveTo(0f, 0.856f * h); lineTo(0.07f * w, 0.856f * h)
                cubicTo(0.24f * w, 0.856f * h, 0.43f * w, 0.21f * h, 0.63f * w, 0.21f * h); lineTo(0.915f * w, 0.21f * h)
                moveTo(0.48f * w, 0.63f * h); quadraticTo(0.56f * w, 0.784f * h, 0.66f * w, 0.784f * h); lineTo(0.915f * w, 0.784f * h)
            }
            stroke(p, c, lw, StrokeCap.Butt)
            val a = Path().apply {
                moveTo(0.735f * w, 0.04f * h); lineTo(0.915f * w, 0.21f * h); lineTo(0.735f * w, 0.38f * h)
                moveTo(0.735f * w, 0.614f * h); lineTo(0.915f * w, 0.784f * h); lineTo(0.735f * w, 0.954f * h)
            }
            stroke(a, c, lw, StrokeCap.Round, StrokeJoin.Miter)
        }
        G.Loop -> {
            val lw = line()
            val l = 0.05f * w; val r = 0.953f * w; val t = 0.054f * h; val b = 0.794f * h; val rad = w * 0.1375f
            val p = Path().apply {
                moveTo(0.31f * w, b); lineTo(l + rad, b)
                arcTo(Rect(l, b - 2 * rad, l + 2 * rad, b), 90f, 90f, false)
                lineTo(l, t + rad)
                arcTo(Rect(l, t, l + 2 * rad, t + 2 * rad), 180f, 90f, false)
                lineTo(r - rad, t)
                arcTo(Rect(r - 2 * rad, t, r, t + 2 * rad), 270f, 90f, false)
                lineTo(r, b - rad)
                arcTo(Rect(r - 2 * rad, b - 2 * rad, r, b), 0f, 90f, false)
                lineTo(0.49f * w, b)
            }
            stroke(p, c, lw, StrokeCap.Butt)
            val a = Path().apply { moveTo(0.645f * w, 0.62f * h); lineTo(0.49f * w, b); lineTo(0.645f * w, 0.968f * h) }
            stroke(a, c, lw, StrokeCap.Round, StrokeJoin.Miter)
        }
        G.Prev, G.Next -> {
            val draw = {
                val tri = Path().apply { moveTo(0f, 0f); lineTo(w * 0.96f, h / 2); lineTo(0f, h); close() }
                drawPath(tri, c)
                stroke(tri, c, w * 0.05f)
                val bar = w * 0.21f
                drawRoundRect(c, Offset(w - bar, 0f), Size(bar, h), CornerRadius(w * 0.055f))
            }
            if (kind == G.Prev) scale(-1f, 1f) { draw() } else draw()
        }
        G.Queue -> {
            val lw = line(0.107f)
            drawRoundRect(c, Offset(w * 0.054f, h * 0.05f), Size(w * 0.892f, h * 0.25f), CornerRadius(h * 0.125f), style = Stroke(lw))
            drawLine(c, Offset(0f, 0.62f * h), Offset(w, 0.62f * h), lw)
            drawLine(c, Offset(0f, 0.95f * h), Offset(w, 0.95f * h), lw)
        }
        G.Connect -> {
            val lw = line()
            drawRoundRect(c, Offset(w * 0.375f + lw / 2, lw / 2), Size(w * 0.625f - lw, h - lw), CornerRadius(w * 0.11f), style = Stroke(lw))
            val left = lw / 2; val rad = w * 0.07f
            val p = Path().apply {
                moveTo(w * 0.25f, lw / 2); lineTo(left + rad, lw / 2)
                arcTo(Rect(left, lw / 2, left + 2 * rad, lw / 2 + 2 * rad), 270f, -90f, false)
                lineTo(left, h - lw / 2 - rad)
                arcTo(Rect(left, h - lw / 2 - 2 * rad, left + 2 * rad, h - lw / 2), 180f, -90f, false)
                lineTo(w * 0.25f, h - lw / 2)
            }
            stroke(p, c, lw, StrokeCap.Butt)
            drawCircle(c, w * 0.0625f, Offset(w * 0.69f, h * 0.3f))
            drawCircle(c, w * 0.125f, Offset(w * 0.69f, h * 0.65f))
        }
        G.AddCircle -> {
            val lw = line(0.08f)
            drawCircle(c, w * 0.46f, center, style = Stroke(lw))
            drawLine(c, n(0.5f, 0.28f), n(0.5f, 0.72f), lw, StrokeCap.Round)
            drawLine(c, n(0.28f, 0.5f), n(0.72f, 0.5f), lw, StrokeCap.Round)
        }
        G.Check -> {
            drawCircle(c, w * 0.5f, center)
            val p = Path().apply { moveTo(0.28f * w, 0.52f * h); lineTo(0.44f * w, 0.67f * h); lineTo(0.73f * w, 0.36f * h) }
            stroke(p, back, line(0.1f))
        }
        G.Play -> {
            val p = Path().apply { moveTo(0.18f * w, 0.08f * h); lineTo(0.9f * w, 0.5f * h); lineTo(0.18f * w, 0.92f * h); close() }
            drawPath(p, c)
            stroke(p, c, w * 0.08f)
        }
        G.Pause -> {
            drawRoundRect(c, Offset(0.16f * w, 0.06f * h), Size(0.24f * w, 0.88f * h), CornerRadius(w * 0.05f))
            drawRoundRect(c, Offset(0.6f * w, 0.06f * h), Size(0.24f * w, 0.88f * h), CornerRadius(w * 0.05f))
        }
        G.Close -> {
            val lw = line()
            drawLine(c, n(0.16f, 0.16f), n(0.84f, 0.84f), lw, StrokeCap.Round)
            drawLine(c, n(0.84f, 0.16f), n(0.16f, 0.84f), lw, StrokeCap.Round)
        }
        G.Note -> {
            val lw = line(0.1f)
            drawLine(c, n(0.62f, 0.1f), n(0.62f, 0.74f), lw, StrokeCap.Round)
            stroke(Path().apply { moveTo(0.62f * w, 0.1f * h); quadraticTo(0.7f * w, 0.3f * h, 0.88f * w, 0.32f * h) }, c, lw)
            drawOval(c, n(0.2f, 0.62f), Size(0.44f * w, 0.32f * h))
        }
        G.Person -> {
            val lw = line(0.09f)
            drawCircle(c, w * 0.2f, n(0.5f, 0.3f), style = Stroke(lw))
            drawArc(c, 180f, 180f, false, n(0.14f, 0.62f), Size(0.72f * w, 0.62f * h), style = Stroke(lw, cap = StrokeCap.Round))
        }
        G.Disc -> {
            val lw = line(0.09f)
            drawCircle(c, w * 0.45f, center, style = Stroke(lw))
            drawCircle(c, w * 0.12f, center, style = Stroke(lw))
        }
        // Ours (Spotify has no developer options): two angle brackets in the weight of its settings icons.
        G.Code -> {
            val lw = line(0.085f)
            stroke(Path().apply { moveTo(0.34f * w, 0.22f * h); lineTo(0.07f * w, 0.5f * h); lineTo(0.34f * w, 0.78f * h) }, c, lw)
            stroke(Path().apply { moveTo(0.66f * w, 0.22f * h); lineTo(0.93f * w, 0.5f * h); lineTo(0.66f * w, 0.78f * h) }, c, lw)
        }
        G.SearchField, G.Expand -> {}
        G.Downloaded -> {
            // Spotify's downloaded state: a filled circle with the arrow cut out in the background colour,
            // the arrow at the traced download icon's proportions (line 0.085 of the width).
            drawCircle(c, w * 0.5f, center)
            val lw = w * 0.085f
            drawLine(back, n(0.5f, 0.26f), n(0.5f, 0.7f), lw, StrokeCap.Round)
            stroke(Path().apply { moveTo(0.32f * w, 0.53f * h); lineTo(0.5f * w, 0.71f * h); lineTo(0.68f * w, 0.53f * h) }, back, lw)
        }
        G.Handle, G.Timer, G.Checkbox, G.CheckSmall, G.CloseSmall, G.Trash, G.SwipeQueue, G.DevicePhone, G.DeviceSpeaker, G.DeviceGroup, G.Bluetooth, G.Dots, G.Chevron, G.LyricsTile, G.Stats, G.Recents, G.Gear, G.SetAccount, G.SetContent, G.SetPlayback, G.SetDevices, G.SetOffline, G.SetQuality, G.SetAbout, G.SetPrivacy, G.DataSaver, G.OfflineTile, G.PrivateTile, G.Pencil, G.Link, G.Queued -> Unit // traced
        G.Tick -> stroke(Path().apply { moveTo(0.06f * w, 0.52f * h); lineTo(0.36f * w, 0.86f * h); lineTo(0.94f * w, 0.12f * h) }, c, h * 0.13f)
        G.AddQueue -> {
            // As PixelPlayer Mac's addQueue (desktop Spotify): a plus, the hook of the queue, and two lines.
            val lw = w * 0.096f
            drawLine(c, n(0f, 0.183f), n(0.344f, 0.183f), lw, StrokeCap.Butt)
            drawLine(c, n(0.172f, 0f), n(0.172f, 0.367f), lw, StrokeCap.Butt)
            val r = (0.35f - 0.117f) / 2 * h
            val hook = Path().apply {
                moveTo(0.5f * w, 0.117f * h); lineTo(0.844f * w, 0.117f * h)
                arcTo(Rect(Offset(0.844f * w - r, 0.2335f * h - r), Size(r * 2, r * 2)), -90f, 180f, false)
                lineTo(0.45f * w, 0.35f * h)
            }
            stroke(hook, c, lw, StrokeCap.Butt)
            drawLine(c, n(0.125f, 0.65f), n(1f, 0.65f), lw, StrokeCap.Butt)
            drawLine(c, n(0.125f, 0.95f), n(1f, 0.95f), lw, StrokeCap.Butt)
        }
        G.Moon -> {
            val moon = Path().apply {
                fillType = PathFillType.EvenOdd
                addOval(Rect(n(0.08f, 0.08f), n(0.92f, 0.92f)))
                addOval(Rect(n(0.36f, -0.06f), n(1.1f, 0.68f)))
            }
            drawPath(moon, c)
        }
        G.Radio -> {
            val lw = line(0.08f)
            drawCircle(c, w * 0.09f, center)
            for ((r, sweep) in listOf(0.24f to 70f, 0.42f to 70f)) {
                drawArc(c, -35f, sweep, false, Offset(center.x - w * r, center.y - h * r), Size(w * r * 2, h * r * 2), style = Stroke(lw, cap = StrokeCap.Round))
                drawArc(c, 145f, sweep, false, Offset(center.x - w * r, center.y - h * r), Size(w * r * 2, h * r * 2), style = Stroke(lw, cap = StrokeCap.Round))
            }
        }
        G.More -> for (x in listOf(0.15f, 0.5f, 0.85f)) drawCircle(c, w * 0.09f, n(x, 0.5f))
        G.MoreVert -> for (y in listOf(0.15f, 0.5f, 0.85f)) drawCircle(c, w * 0.09f, n(0.5f, y))
        G.Back -> {
            val lw = line()
            drawLine(c, n(0.9f, 0.5f), n(0.12f, 0.5f), lw, StrokeCap.Round)
            val p = Path().apply { moveTo(0.48f * w, 0.14f * h); lineTo(0.12f * w, 0.5f * h); lineTo(0.48f * w, 0.86f * h) }
            stroke(p, c, lw)
        }
        G.Down -> {
            val p = Path().apply { moveTo(0.12f * w, 0.32f * h); lineTo(0.5f * w, 0.7f * h); lineTo(0.88f * w, 0.32f * h) }
            stroke(p, c, line(0.09f))
        }
        G.Share -> {
            val lw = line(0.08f)
            val a = n(0.76f, 0.18f); val b = n(0.24f, 0.5f); val d = n(0.76f, 0.82f)
            drawLine(c, a, b, lw); drawLine(c, b, d, lw)
            for (o in listOf(a, b, d)) { drawCircle(back, w * 0.15f, o); drawCircle(c, w * 0.13f, o, style = Stroke(lw)) }
        }
        G.Download -> {
            val lw = line(0.08f)
            drawCircle(c, w * 0.46f, center, style = Stroke(lw))
            drawLine(c, n(0.5f, 0.26f), n(0.5f, 0.7f), lw, StrokeCap.Round)
            val p = Path().apply { moveTo(0.32f * w, 0.53f * h); lineTo(0.5f * w, 0.71f * h); lineTo(0.68f * w, 0.53f * h) }
            stroke(p, c, lw)
        }
        G.Sort -> {
            val lw = line(0.09f)
            drawLine(c, n(0.3f, 0.12f), n(0.3f, 0.88f), lw, StrokeCap.Round)
            stroke(Path().apply { moveTo(0.1f * w, 0.32f * h); lineTo(0.3f * w, 0.12f * h); lineTo(0.5f * w, 0.32f * h) }, c, lw)
            drawLine(c, n(0.7f, 0.12f), n(0.7f, 0.88f), lw, StrokeCap.Round)
            stroke(Path().apply { moveTo(0.5f * w, 0.68f * h); lineTo(0.7f * w, 0.88f * h); lineTo(0.9f * w, 0.68f * h) }, c, lw)
        }
        // Your Library's switch back to the list: three bars as thick as the middle bar of the sort icon (not traced).
        G.ListView -> for (y in listOf(0.06f, 0.44f, 0.82f)) drawRect(c, n(0f, y), Size(w, 0.12f * h))
        G.Grid -> {
            val lw = line(0.09f)
            for (x in listOf(0.06f, 0.56f)) for (y in listOf(0.06f, 0.56f))
                drawRoundRect(c, n(x, y), Size(0.38f * w, 0.38f * h), CornerRadius(w * 0.06f), style = Stroke(lw))
        }
        G.Pin -> rotate(45f) {
            drawRoundRect(c, n(0.32f, 0.04f), Size(0.36f * w, 0.4f * h), CornerRadius(w * 0.06f))
            drawRoundRect(c, n(0.16f, 0.42f), Size(0.68f * w, 0.14f * h), CornerRadius(w * 0.06f))
            drawLine(c, n(0.5f, 0.55f), n(0.5f, 0.96f), line(0.11f), StrokeCap.Round)
        }
        G.Speaker -> {
            val lw = line(0.09f)
            drawRoundRect(c, n(0.2f, 0.05f), Size(0.6f * w, 0.9f * h), CornerRadius(w * 0.12f), style = Stroke(lw))
            drawCircle(c, w * 0.17f, n(0.5f, 0.62f), style = Stroke(lw))
            drawCircle(c, w * 0.06f, n(0.5f, 0.24f))
        }
        G.Phone -> {
            val lw = line(0.09f)
            drawRoundRect(c, n(0.24f, 0.04f), Size(0.52f * w, 0.92f * h), CornerRadius(w * 0.1f), style = Stroke(lw))
            drawLine(c, n(0.42f, 0.82f), n(0.58f, 0.82f), lw, StrokeCap.Round)
        }
        G.Heart -> {
            val p = Path().apply {
                moveTo(0.5f * w, 0.9f * h)
                cubicTo(0.05f * w, 0.6f * h, 0.0f * w, 0.25f * h, 0.27f * w, 0.14f * h)
                cubicTo(0.4f * w, 0.09f * h, 0.47f * w, 0.18f * h, 0.5f * w, 0.26f * h)
                cubicTo(0.53f * w, 0.18f * h, 0.6f * w, 0.09f * h, 0.73f * w, 0.14f * h)
                cubicTo(1.0f * w, 0.25f * h, 0.95f * w, 0.6f * h, 0.5f * w, 0.9f * h)
                close()
            }
            drawPath(p, c)
        }
        G.Bars -> {
            val hs = listOf(0.55f, 0.95f, 0.4f, 0.75f)
            hs.forEachIndexed { i, f ->
                drawRect(c, Offset((0.04f + i * 0.25f) * w, (1f - f) * h), Size(0.17f * w, f * h))
            }
        }
        G.Clock -> {
            val lw = line(0.08f)
            drawCircle(c, w * 0.46f, center, style = Stroke(lw))
            stroke(Path().apply { moveTo(0.5f * w, 0.24f * h); lineTo(0.5f * w, 0.52f * h); lineTo(0.7f * w, 0.62f * h) }, c, lw)
        }
        G.Settings -> {
            val lw = line(0.09f)
            drawCircle(c, w * 0.15f, center, style = Stroke(lw))
            for (i in 0 until 8) rotate(i * 45f) { drawLine(c, n(0.5f, 0.06f), n(0.5f, 0.2f), lw * 1.6f, StrokeCap.Round) }
            drawCircle(c, w * 0.32f, center, style = Stroke(lw))
        }
        G.SetUpdates -> {
            // A round arrow, in the line of Spotify's settings icons: open at the top right, the head pointing on.
            val lw = line(0.085f)
            val r = w * 0.42f
            drawArc(c, -30f, 300f, false, topLeft = Offset(center.x - r, center.y - r), size = androidx.compose.ui.geometry.Size(2 * r, 2 * r), style = Stroke(lw, cap = StrokeCap.Round))
            val top = center.y - r
            stroke(Path().apply { moveTo(center.x - 0.03f * w, top - 0.15f * h); lineTo(center.x + 0.12f * w, top); lineTo(center.x - 0.03f * w, top + 0.15f * h) }, c, lw)
        }
    }
}
