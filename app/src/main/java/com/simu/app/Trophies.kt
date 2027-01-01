package com.simu.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

val GOLD = Color(0xFFFFC93C)
private val GEM = Color(0xFF9FE3FF)

/** Trophy for a game with something to earn, cloud while its list isn't on this device, diamond when everything is earned. */
@Composable fun Trophies(m: RaMark?, size: Dp, modifier: Modifier = Modifier, count: Boolean = false) {
    if (m?.earns != true) return
    Row(modifier.clip(CircleShape).background(Color.Black.copy(alpha = .62f)).padding(horizontal = size * .4f, vertical = size * .22f), Arrangement.spacedBy(size * .28f), Alignment.CenterVertically) {
        if (m.complete) Icon(Icons.Default.Diamond, "Every achievement earned", Modifier.size(size), GEM)
        Icon(Icons.Default.EmojiEvents, "Has achievements", Modifier.size(size), GOLD)
        if (count && m.total > 0) T("${m.have}/${m.total}", 13.sp, Color.White, FontWeight.SemiBold)
        if (!m.here) Icon(Icons.Default.Cloud, "Achievements not downloaded", Modifier.size(size), Color.White.copy(alpha = .9f))
    }
}

/** From the options of a game: its achievements, or what is missing to see them. */
fun openAchievements(a: MainActivity, g: Game) {
    if (!a.app.ra.signedIn) a.nav.ask = Choose("See your achievements", "Connect your free RetroAchievements account once. Then Simu shows the achievements of every game here.", Icons.Default.EmojiEvents, listOf(Item("Connect RetroAchievements") { a.nav.open(ListPage("ra")) }, Item("Cancel") {}))
    else a.nav.open(RaPage(a.app.ra.marks.value[g.id]?.id ?: 0, g))
}

/** What the big button in the options of a game says; null where there are no achievements. */
fun achievementsItem(a: MainActivity, g: Game): Item? {
    if ((Systems[g.system]?.ra ?: 0) <= 0) return null
    val m = a.app.ra.marks.value[g.id]
    val text = when {
        !a.app.ra.signedIn -> "Connect RetroAchievements to see them"
        m == null -> "Select to look them up"
        m.id == 0 -> return null
        !m.fits -> "This version of the game can't earn them"
        m.complete -> "All ${m.total} unlocked"
        m.total > 0 -> "${m.have} of ${m.total} unlocked"
        else -> "Select to see them"
    }
    return Item("Achievements", text, big = Icons.Default.EmojiEvents) { openAchievements(a, g) }
}

private val CELL = 62.dp
private val GAP = 8.dp

/** The achievements of a game as a wall of pictures. What the selected one is about stands above. */
@OptIn(ExperimentalFoundationApi::class)
@Composable fun RaView(a: MainActivity, p: RaPage) {
    val ra = a.app.ra
    val look = LocalLook.current
    val pads = LocalPads.current
    val got by produceState<Result<RaGame?>?>(null, p) {
        val id = if (p.id > 0) p.id else withContext(Dispatchers.IO) { p.game?.let(ra::match)?.id ?: 0 }
        value = Result.success(if (id > 0) withContext(Dispatchers.IO) { ra.game(id) } else null)
        if (id > 0) withContext(Dispatchers.IO) { ra.keep(id) }
    }
    val x = got?.getOrNull()
    val marks by ra.marks.collectAsStateWithLifecycle()
    val unfit = p.game?.let { marks[it.id] }?.let { it.id > 0 && !it.fits } == true
    val list = remember(x) { x?.achievements.orEmpty().sortedBy { it.earned == null } }
    val sel = a.nav.spot(p.key)
    HearMoves(sel)
    LaunchedEffect(list.size) { if (list.isNotEmpty()) sel.intValue = sel.intValue.coerceIn(0, list.lastIndex) }
    var columns by remember { mutableIntStateOf(1) }
    OnPad { b ->
        fun to(n: Int) { if (n in list.indices) sel.intValue = n }
        when (b) {
            Pad.LEFT -> to(sel.intValue - 1)
            Pad.RIGHT -> to(sel.intValue + 1)
            Pad.UP -> to(sel.intValue - columns)
            // From above a last row that isn't full, to its end.
            Pad.DOWN -> if (sel.intValue / columns < list.lastIndex / columns) to(minOf(sel.intValue + columns, list.lastIndex))
            Pad.L -> if (list.isNotEmpty()) to(maxOf(0, sel.intValue - columns * 3))
            Pad.R -> if (list.isNotEmpty()) to(minOf(list.lastIndex, sel.intValue + columns * 3))
            Pad.B -> a.nav.back()
            else -> pads.idle = true
        }
        true
    }
    Column(Modifier.fillMaxSize()) {
        Title(x?.title ?: p.game?.title ?: "Achievements", x?.let { "${it.have} of ${it.total}" }.orEmpty())
        val at = list.getOrNull(sel.intValue)
        if (x == null || at == null) Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            if (got == null) Spinner(44.dp)
            else Column(Modifier.widthIn(max = 480.dp).clip(RoundedCornerShape(8.dp)).background(look.card).padding(24.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                Icon(if (x == null) Icons.Default.CloudOff else Icons.Default.EmojiEvents, null, Modifier.size(44.dp), look.dim)
                val none = p.game != null && marks[p.game.id]?.id == 0
                T(if (x != null || none) "No achievements" else "Couldn't reach RetroAchievements", 18.sp, weight = FontWeight.Medium)
                T(if (x != null || none) "RetroAchievements has none for this game yet." else "Its list isn't on this device yet. Try again when you're online.", 13.sp, look.dim, lines = 3)
            }
        } else {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(look.card).padding(10.dp).height(78.dp).testTag("about"), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                Picture(RetroAchievements.badge(at), Modifier.size(76.dp).clip(RoundedCornerShape(6.dp)))
                Column(Modifier.weight(1f), Arrangement.spacedBy(1.dp)) {
                    T(at.title, 18.sp, weight = FontWeight.SemiBold)
                    T(at.what, 13.sp, look.dim, lines = 2)
                    T(when { at.waiting -> "Unlocked · Waiting to be sent"; at.earned != null -> "Unlocked" + (earnedOn(at.earned)?.let { " $it" } ?: "") + if (at.hardcore) " · Hardcore" else ""; unfit -> "Your version of this game can't earn it"; else -> "Not unlocked yet" }, 13.sp, if (at.earned != null) look.accent else look.dim, FontWeight.Medium)
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) { T("${at.points}", 26.sp, look.accent, FontWeight.Light); T(if (at.points == 1) "point" else "points", 11.sp, look.dim) }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp)) {
                val n = maxOf(1, ((maxWidth + GAP) / (CELL + GAP)).toInt())
                SideEffect { columns = n }
                val grid = rememberLazyGridState()
                LaunchedEffect(sel.intValue, n) {
                    val i = grid.layoutInfo
                    val seen = i.visibleItemsInfo.firstOrNull { it.index == sel.intValue }
                    if (seen == null || seen.offset.y < 0 || seen.offset.y + seen.size.height > i.viewportEndOffset) grid.animateScrollToItem(maxOf(0, sel.intValue - n))
                }
                LazyVerticalGrid(GridCells.Fixed(n), Modifier.fillMaxSize(), grid, PaddingValues(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(GAP), verticalArrangement = Arrangement.spacedBy(GAP)) {
                    itemsIndexed(list, key = { _, e -> e.id }) { i, e ->
                        val on = i == sel.intValue
                        Box(
                            Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp)).background(if (on) look.accent else look.card).border(3.dp, if (on) look.accent else if (e.hardcore) GOLD else Color.Transparent, RoundedCornerShape(8.dp))
                                .semantics { contentDescription = e.title; selected = on }.clickable(remember { MutableInteractionSource() }, null) { sel.intValue = i }.padding(5.dp),
                        ) {
                            Picture(RetroAchievements.badge(e), Modifier.fillMaxSize().clip(RoundedCornerShape(5.dp)), true)
                            if (e.waiting) Icon(Icons.Default.Schedule, "Waiting to be sent", Modifier.align(Alignment.BottomEnd).size(18.dp).clip(CircleShape).background(Color.Black.copy(alpha = .6f)).padding(2.dp), Color.White)
                        }
                    }
                }
            }
        }
        Hints(*(if (list.isEmpty()) arrayOf(Pad.B to "Back") else arrayOf(Pad.B to "Back", Pad.L to "", Pad.R to "Scroll")))
    }
}

/** The site writes "2024-05-01 18:30:00", Simu itself an instant. */
private fun earnedOn(s: String?): String? = s?.take(10)?.let { runCatching { day(java.time.LocalDate.parse(it).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()) }.getOrNull() }

/** Everything about achievements in one place: RetroAchievements, diamond trophies and Simu's own awards. */
@Composable fun AchievementsView(a: MainActivity, p: Page) {
    val ra by a.app.ra.state.collectAsStateWithLifecycle()
    val me by a.app.store.profile.collectAsStateWithLifecycle()
    val diamonds = ra.games.count { it.complete }
    fun page(id: String): () -> Unit = { a.nav.open(ListPage(id)) }
    Listing(a, p, "Achievements", if (a.app.ra.signedIn) "${plural(ra.games.sumOf { it.have }, "achievement")} · ${number(ra.points)} points" else "", buildList {
        if (!a.app.ra.signedIn) add(Item("Connect RetroAchievements", "See your achievements for every game, and earn new ones", onClick = page("ra")))
        else {
            val last = ra.recent.firstOrNull()
            add(Item("Latest achievements", last?.let { "${it.title} · ${it.game}" } ?: "Nothing in the last two months", image = last?.let(RetroAchievements::badge), onClick = page("recent")))
            add(Item("Diamond trophies", if (diamonds == 0) "Earn every achievement in a game" else "Games with every achievement", "$diamonds", onClick = page("diamonds")))
        }
        add(Item("Simu's awards", "For playing, collecting and exploring", "${me.earned} of ${me.awards.size}", onClick = page("awards")))
        if (a.app.ra.signedIn) {
            add(head("Your games"))
            if (ra.games.isEmpty()) add(Item(ra.error ?: "No achievements yet", "Play a game with a trophy on its picture"))
            ra.games.forEach { g -> add(Item(g.title, g.console, image = RetroAchievements.MEDIA + g.icon, trophy = RaMark(g.id, true, g.have, g.total, true, g.complete)) { a.nav.open(RaPage(g.id)) }) }
        }
    })
}
