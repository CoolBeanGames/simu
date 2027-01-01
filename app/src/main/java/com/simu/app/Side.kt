package com.simu.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/** The favorites, from the left edge. Y opens and closes it. */
@Composable fun Side(a: MainActivity) {
    val nav = a.nav
    val part by animateFloatAsState(if (nav.side) 1f else 0f, tween(200), label = "side")
    if (!nav.side && part == 0f) return
    val app = a.app
    val look = LocalLook.current
    val lib by app.store.library.collectAsStateWithLifecycle()
    val apps by app.emulators.apps.collectAsStateWithLifecycle()
    val stats by app.store.stats.collectAsStateWithLifecycle()
    val v by app.art.version.collectAsStateWithLifecycle()
    val marks by app.ra.marks.collectAsStateWithLifecycle()
    val all = remember(lib, apps, stats) { favorites(lib.games, apps, stats) }
    val items = remember(all, v, stats, marks) {
        all.map { e ->
            val image: Any? = app.art.square(e) ?: app.art.cover(e) ?: (e as? AndroidApp)?.let { app.emulators.icon(it.pkg) }
            Item(e.title, listOf((e as? Game)?.let { Systems[it.system]!!.name } ?: "Android", duration(stats.games[e.id]?.seconds ?: 0)).joinToString(" · "), image = image, trophy = marks[e.id]) { nav.side = false; open(a, e) }
        }.ifEmpty { listOf(Item("No favorites yet", "Press Y on a game in its list or in its options.")) }
    }
    val sel = nav.spot("side")
    val at = all.getOrNull(sel.intValue)
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = part }.background(Color.Black.copy(alpha = .45f)).clickable(remember { MutableInteractionSource() }, null) { nav.side = false })
        Column(
            Modifier.fillMaxHeight().width(420.dp).graphicsLayer { translationX = (part - 1) * size.width }.background(Brush.verticalGradient(listOf(look.top, look.bottom)))
                .clickable(remember { MutableInteractionSource() }, null) {}.safeDrawingPadding().padding(start = 14.dp, end = 14.dp, top = 8.dp).testTag("side"),
        ) {
            Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Icon(Icons.Default.Favorite, null, Modifier.size(24.dp), Color(0xFFB8323A))
                T("Favorites", 26.sp, weight = FontWeight.Light, modifier = Modifier.weight(1f))
                if (all.isNotEmpty()) T("${sel.intValue + 1} of ${all.size}", 13.sp, look.dim)
            }
            if (nav.side) Menu(items, sel, Modifier.weight(1f).fillMaxWidth(), hold = { i -> all.getOrNull(i)?.let { menu(a, it) } }) {
                when (it) {
                    Pad.B, Pad.Y -> nav.side = false
                    Pad.START -> if (at != null) menu(a, at)
                    Pad.X -> if (at != null) toggleFav(a, at)
                    else -> Unit
                }
                true
            } else Spacer(Modifier.weight(1f))
            Hints(*(if (at == null) arrayOf(Pad.Y to "Close") else arrayOf(Pad.A to "Play", Pad.Y to "Close", Pad.START to "Options", Pad.X to "Remove")))
        }
    }
}
