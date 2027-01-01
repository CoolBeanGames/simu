package com.simu.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import java.util.Base64

val TABS = listOf("home", "games", "friends", "profile", "settings")
const val FRIENDS = 2

/** One panel of a tab: what it shows, and the text at the top for when it is in front. zoom: how much larger than the panel its picture is, cut off at the edges. */
class Tile(val title: String, val detail: String, val color: Color, val icon: ImageVector? = null, val image: Any? = null, val mark: String = "", val fit: Boolean = false, val more: String = "", val x: (() -> Unit)? = null, val logo: Any? = null, val over: Entry? = null, val zoom: Float = 1f, val trophy: RaMark? = null, val hero: Hero? = null, val open: () -> Unit)
/** For the large panel of the game played last. */
class Hero(val system: String, val time: String, val game: RaGame?)

fun duration(seconds: Long) = when {
    seconds < 60 -> "Not played yet"
    seconds < 3600 -> "${seconds / 60} min played"
    else -> "${"%,d".format(seconds / 3600)} h ${seconds / 60 % 60} min played"
}
fun number(n: Int): String = "%,d".format(n)
fun plural(n: Int, one: String, many: String = one + "s") = "${number(n)} ${if (n == 1) one else many}"

/** A Sink picture is a small JPEG in base64: with "data:image/jpeg;base64," in front, or, from Sink itself, without. */
fun photo(s: String): Any? = when {
    s.isEmpty() -> null
    s.startsWith("https://") -> s
    else -> runCatching { Base64.getMimeDecoder().decode(s.substringAfter("base64,")).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
}

/** Achievements of a library game, once they are loaded. */
@Composable fun raGame(app: App, g: Game?): RaGame? {
    val me by app.ra.state.collectAsStateWithLifecycle()
    val looked by app.ra.looked.collectAsStateWithLifecycle()
    return produceState<RaGame?>(null, g?.id, me.user, looked) { value = if (g == null) null else withContext(Dispatchers.IO) { app.ra.match(g)?.let { m -> app.ra.game(m.id)?.copy(fits = m.fits != false) } } }.value
}

@Composable fun Dashboard(a: MainActivity) {
    val app = a.app
    val nav = a.nav
    val look = LocalLook.current
    val tiles = when (nav.tab) { 0 -> homeTiles(a); 1 -> gameTiles(a); FRIENDS -> friendTiles(a); 3 -> profileTiles(a); else -> settingTiles(a) }
    val sel = nav.spot("tab${nav.tab}")
    val at = tiles.getOrNull(sel.intValue)
    Over(nav, at?.over)
    OnPad { p ->
        when (p) {
            Pad.UP -> nav.tab = maxOf(0, nav.tab - 1)
            Pad.DOWN -> nav.tab = minOf(TABS.lastIndex, nav.tab + 1)
            Pad.LEFT -> sel.intValue = maxOf(0, sel.intValue - 1)
            Pad.RIGHT -> sel.intValue = minOf(tiles.lastIndex, sel.intValue + 1)
            Pad.L -> sel.intValue = maxOf(0, sel.intValue - 5)
            Pad.R -> sel.intValue = minOf(tiles.lastIndex, sel.intValue + 5)
            Pad.A -> at?.open?.invoke()
            Pad.X, Pad.START -> at?.x?.invoke() ?: simuMenu(a)
            Pad.Y -> nav.side = true
            Pad.B -> if (nav.tab != 0) nav.tab = 0 else return@OnPad false
            Pad.SELECT -> return@OnPad false
        }
        true
    }
    val pads = LocalPads.current
    LaunchedEffect(nav) { snapshotFlow { nav.tab }.drop(1).collect { pads.moved() } }
    val wide = LocalConfiguration.current.run { screenWidthDp > screenHeightDp }
    val info: @Composable (Modifier) -> Unit = { m ->
        Column(m.padding(top = 6.dp), Arrangement.spacedBy(2.dp)) {
            if (at != null) {
                T(at.title, 21.sp, weight = FontWeight.Light, lines = 2)
                FileName(app, at.over)
                T(at.detail, 13.sp, look.dim, lines = 2)
                if (at.more.isNotEmpty()) T(at.more, 13.sp, look.accent, FontWeight.Medium, 2)
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
            Column(Modifier.width(150.dp)) {
                TABS.forEachIndexed { i, t ->
                    val on = i == nav.tab
                    T(t, if (on) 28.sp else 15.sp, if (on) look.text else look.dim.copy(alpha = .75f), FontWeight.Light, modifier = Modifier.clickable(remember { MutableInteractionSource() }, null) { nav.tab = i }.semantics { selected = on; role = Role.Tab }.padding(vertical = if (on) 0.dp else .7.dp).fillMaxWidth())
                }
            }
            if (wide) info(Modifier.weight(1f)) else Spacer(Modifier.weight(1f))
            Box(Modifier.padding(top = 18.dp)) { GamerTag(app) { nav.tab = 3 } }
        }
        if (!wide) info(Modifier.fillMaxWidth().padding(top = 12.dp))
        key(nav.tab) {
            Deck(tiles.size, sel, 1.22f, Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp), { tiles.getOrNull(it)?.open?.invoke() }, { tiles.getOrNull(it)?.title.orEmpty() }, { tiles.getOrNull(it)?.x?.invoke() ?: simuMenu(a) }, if (tiles.firstOrNull()?.hero != null) 1.7f else 0f) { i -> tiles.getOrNull(i)?.let { TileView(it) } }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val stays = remember(nav.tab) { nav.tab == 0 && a.isHome() }
            Hints(*listOfNotNull(Pad.A to "Select", if (stays) null else Pad.B to if (nav.tab == 0) "Leave" else "Back", Pad.START to "Options", Pad.Y to "Favorites", Pad.SELECT to if (nav.tab == FRIENDS) "Find people" else "Search").toTypedArray(), modifier = Modifier.weight(1f))
            val scan by app.store.library.collectAsStateWithLifecycle()
            val art by app.art.progress.collectAsStateWithLifecycle()
            val gone by Deletion.state.collectAsStateWithLifecycle()
            val lists by app.ra.work.collectAsStateWithLifecycle()
            T(gone?.let { "Deleting: ${it.detail}" } ?: art?.takeIf { it.total > 0 }?.let { "Finding artwork: ${it.done} of ${it.total}" + it.now.lastOrNull()?.let { n -> " · $n" }.orEmpty() } ?: if (scan.scanning) "Looking for games" else lists?.let { "${if (it.title.startsWith("Looking")) "Looking for achievements" else "Achievement lists"}: ${it.detail}" } ?: if (tiles.isEmpty()) "" else "${sel.intValue + 1} of ${tiles.size}", 13.sp, look.dim, modifier = Modifier.widthIn(max = 380.dp))
        }
    }
}

fun search(nav: Nav) { nav.ask = Type("Search your games") { if (it.isNotBlank()) nav.open(SearchPage(it.trim())) } }

@Composable private fun GamerTag(app: App, open: () -> Unit) {
    val look = LocalLook.current
    val p by app.store.profile.collectAsStateWithLifecycle()
    val me by app.account.state.collectAsStateWithLifecycle()
    Row(Modifier.clip(RoundedCornerShape(6.dp)).background(look.card).clickable(onClick = open).padding(8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        val pic = remember(me.me?.photo) { photo(me.me?.photo.orEmpty()) }
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(4.dp)).background(look.accent), Alignment.Center) { if (pic != null) Picture(pic, Modifier.fillMaxSize()) else Icon(Icons.Default.Person, null, tint = Color.White) }
        Column(Modifier.widthIn(max = 130.dp)) {
            T(me.me?.name?.ifEmpty { me.me?.handle }?.ifEmpty { null } ?: "Player", 14.sp, weight = FontWeight.SemiBold)
            T("Level ${p.level}", 12.sp, look.dim)
            Bar(p.part, Modifier.padding(top = 3.dp).width(84.dp))
        }
    }
}

@Composable fun BoxScope.TileView(t: Tile) = Glass(t.color) {
    if (t.hero != null) return@Glass HeroView(t, t.hero)
    if (t.image != null) Picture(t.image, Modifier.matchParentSize().then(if (t.fit) Modifier.padding(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 44.dp) else Modifier.padding(2.dp).clipToBounds().scale(t.zoom)), t.fit)
    else if (t.icon != null) Icon(t.icon, null, Modifier.align(Alignment.Center).fillMaxSize(.42f).padding(bottom = 14.dp), Color.White.copy(alpha = .92f))
    else if (t.mark.isNotEmpty()) T(t.mark, 44.sp, Color.White, FontWeight.Black, modifier = Modifier.align(Alignment.Center).padding(bottom = 20.dp))
    if (t.logo != null) {
        Box(Modifier.matchParentSize().background(Brush.linearGradient(0f to Color.Black.copy(alpha = .5f), .45f to Color.Transparent)))
        Picture(t.logo, Modifier.align(Alignment.TopStart).padding(12.dp).fillMaxWidth(.46f).fillMaxHeight(.3f), true, Alignment.TopStart)
    }
    Trophies(t.trophy, 15.dp, Modifier.align(Alignment.TopEnd).padding(8.dp))
    PanelLabel(t.title, t.detail)
}

/** The whole picture on the left, and beside it where the person left off. */
@Composable private fun BoxScope.HeroView(t: Tile, h: Hero) {
    if (t.image != null) Picture(t.image, Modifier.matchParentSize().padding(2.dp).clipToBounds().scale(1.5f))
    Box(Modifier.matchParentSize().background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = .55f), Color.Black.copy(alpha = .82f)))))
    Row(Modifier.matchParentSize().padding(8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Box(Modifier.fillMaxHeight().aspectRatio(if (t.fit) .74f else 1f, true).clip(RoundedCornerShape(4.dp)), Alignment.Center) {
            if (t.image != null) Picture(t.image, Modifier.fillMaxSize(), t.fit) else T(t.mark, 38.sp, Color.White, FontWeight.Black)
        }
        Column(Modifier.weight(1f).fillMaxHeight().padding(vertical = 4.dp), Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
            T("LAST PLAYED", 11.sp, GOLD, FontWeight.Bold)
            if (t.logo != null) Picture(t.logo, Modifier.fillMaxWidth().weight(1f, false).heightIn(max = 64.dp).padding(vertical = 2.dp), true, Alignment.CenterStart)
            T(t.title, if (t.logo != null) 15.sp else 20.sp, Color.White, FontWeight.SemiBold, if (t.logo != null) 1 else 3)
            T("${h.system} · ${h.time}", 12.sp, Color.White.copy(alpha = .85f), lines = 2)
            val g = h.game
            if (g != null && g.fits && g.total > 0) {
                Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    Icon(if (g.have >= g.total) Icons.Default.Diamond else Icons.Default.EmojiEvents, null, Modifier.size(16.dp), GOLD)
                    T("${g.have} of ${g.total}", 12.sp, Color.White, FontWeight.SemiBold)
                    Bar(g.have.toFloat() / g.total, Modifier.weight(1f))
                }
                g.achievements.firstOrNull { it.earned == null }?.let { T("Next: ${it.title}", 12.sp, Color.White.copy(alpha = .85f)) }
            }
        }
    }
}

@Composable private fun gameTile(a: MainActivity, g: Game, more: String = "", hero: Hero? = null): Tile {
    val marks by a.app.ra.marks.collectAsStateWithLifecycle()
    val v by a.app.art.version.collectAsStateWithLifecycle()
    val s by a.app.store.stats.collectAsStateWithLifecycle()
    val sys = Systems[g.system]!!
    // Recent games fill their panels: the square picture, or else the screenshot, with the logo on it.
    val large = remember(g.id, v) { a.app.art.art(g, Kind.SQUARE) ?: a.app.art.art(g, Kind.SCREEN) }
    val logo = remember(g.id, v) { if (large != null) a.app.art.art(g, Kind.LOGO) else null }
    val cover = remember(g.id, v) { a.app.art.cover(g) }
    return Tile(g.title, listOf((if (hero != null) "Last played · " else "") + sys.name, duration(s.games[g.id]?.seconds ?: 0)).joinToString(" · "), Color(sys.color), null, large ?: cover, sys.short, large == null, more, { gameMenu(a, g) }, logo, g, trophy = marks[g.id], hero = hero) { a.play(g) }
}

@Composable private fun homeTiles(a: MainActivity): List<Tile> {
    val app = a.app
    val lib by app.store.library.collectAsStateWithLifecycle()
    val s by app.store.stats.collectAsStateWithLifecycle()
    val settings by app.store.settings.all.collectAsStateWithLifecycle()
    val ra by app.ra.state.collectAsStateWithLifecycle()
    val update by app.updater.state.collectAsStateWithLifecycle()
    val recent = remember(lib, s) { s.games.entries.sortedByDescending { it.value.last }.mapNotNull { lib.byId[it.key] }.take(8) }
    val last = raGame(app, recent.firstOrNull())
    val shots = shotsTile(a)
    return buildList {
        if (!a.files.value) add(Tile("Let Simu use your files", "Your games are opened by the emulators, so Simu needs access to all files", Color(0xFFB4541A), Icons.Default.LockOpen) { a.askFiles() })
        else if (settings["root"].isNullOrEmpty()) add(Tile("Choose your games folder", "One folder with a folder per system inside, such as snes, psx and psp", Color(0xFFB4541A), Icons.Default.CreateNewFolder) { pickRoot(a) })
        else if (lib.error != null) add(Tile("Games folder not found", lib.error!!, Color(0xFFB4541A), Icons.Default.SdCardAlert) { app.store.rescan() })
        recent.firstOrNull()?.let { g ->
            val next = last?.achievements?.firstOrNull { it.earned == null }
            add(gameTile(a, g, last?.let { if (!it.fits) "This version of the game can't earn achievements" else "${it.have} of ${it.total} achievements" + if (next != null) " · Next: ${next.title}" else "" }.orEmpty(), Hero(Systems[g.system]!!.name, duration(s.games[g.id]?.seconds ?: 0), last)))
        }
        update.ready?.let { add(Tile("Update to Simu $it", "Downloaded and ready. Select to install", Color(0xFF1F72C4), Icons.Default.SystemUpdate) { app.updater.install() }) }
        if (lib.games.isNotEmpty() || shots.image != null) add(shots)
        recent.drop(1).forEach { add(gameTile(a, it)) }
        ra.recent.firstOrNull()?.let { x -> add(Tile("Latest achievement", "${x.title} · ${x.game}", Color(0xFF8A6A14), image = RetroAchievements.badge(x), more = x.what, zoom = 1.1f) { a.nav.open(ListPage("recent")) }) }
        if (recent.isEmpty() && lib.games.isNotEmpty()) add(Tile("Pick a game", "${plural(lib.games.size, "game")} ready to play", Color(0xFF5B9A10), Icons.Default.SportsEsports) { a.nav.tab = 1 })
        if (!app.ra.signedIn) add(Tile("Connect RetroAchievements", "See your achievements for every game here", Color(0xFF8A6A14), Icons.Default.EmojiEvents) { a.nav.open(ListPage("ra")) })
    }
}

@Composable private fun gameTiles(a: MainActivity): List<Tile> {
    val app = a.app
    val lib by app.store.library.collectAsStateWithLifecycle()
    val s by app.store.stats.collectAsStateWithLifecycle()
    val apps by app.emulators.apps.collectAsStateWithLifecycle()
    val v by app.art.version.collectAsStateWithLifecycle()
    return buildList {
        for (sys in Systems.all) {
            val games = lib.bySystem[sys.id] ?: continue
            val cover = remember(lib, v, sys.id) { games.maxByOrNull { s.games[it.id]?.last ?: 0 }?.let(app.art::cover) ?: games.firstNotNullOfOrNull(app.art::cover) }
            val own = remember(v, sys.id) { app.art.panel(sys.id) }
            add(Tile(sys.name, plural(games.size, "game"), Color(sys.color), image = own ?: cover, mark = sys.short, fit = own?.let { f -> remember(v, sys.id) { !app.art.isWide(f) } } ?: true, more = coreName(app.emulators.chosen(sys)), x = { systemMenu(a, sys.id, sys.name, games) }) { a.nav.open(SystemPage(sys.id)) })
        }
        add(Tile("Android", plural(apps.size, "app"), Color(0xFF2E8B57), Icons.Default.Android, remember(v) { app.art.panel("android") }, x = { systemMenu(a, "android", "Android", apps.filter { it.isGame }) }) { a.nav.open(SystemPage("android")) })
        if (lib.games.isEmpty()) add(0, Tile(if (lib.scanning) "Looking for games" else "No games yet", "Choose the folder your games are in", Color(0xFFB4541A), Icons.Default.CreateNewFolder) { if (a.files.value) pickRoot(a) else a.askFiles() })
    }
}

@Composable private fun profileTiles(a: MainActivity): List<Tile> {
    val app = a.app
    val p by app.store.profile.collectAsStateWithLifecycle()
    val me by app.account.state.collectAsStateWithLifecycle()
    val ra by app.ra.state.collectAsStateWithLifecycle()
    val id = me.me
    return buildList {
        if (id?.complete == true) add(Tile(id.name.ifEmpty { id.handle }, "@${id.handle} · Level ${p.level}", Color(0xFF3F7F0E), Icons.Default.Person, remember(id.photo) { photo(id.photo) }, more = id.bio) { a.nav.open(ListPage("account")) })
        else add(Tile("Sign in with Sink", "One account and level for every Sink app", Color(0xFF3F7F0E), Icons.Default.AccountCircle) { a.nav.open(ListPage("account")) })
        add(Tile("Level ${p.level}", "${number(p.total)} XP · ${number(levelStart(p.level + 1) - p.total)} to level ${p.level + 1}", Color(0xFF1F72C4), Icons.Default.Star, more = if (p.elsewhere > 0) "${number(p.xp)} from Simu, ${number(p.elsewhere)} from your other Sink apps" else "") { a.nav.open(ListPage("level")) })
        // RetroAchievements, diamond trophies, the latest ones and Simu's awards are all behind this one.
        val awards = "${p.earned} of ${plural(p.awards.size, "award")}"
        add(Tile("Achievements", if (app.ra.signedIn) listOfNotNull(plural(ra.games.sumOf { it.have }, "achievement"), ra.games.count { it.complete }.takeIf { it > 0 }?.let { plural(it, "diamond") }, awards).joinToString(" · ") else awards, Color(0xFF8A6A14), Icons.Default.EmojiEvents,
            more = if (app.ra.signedIn) "${ra.user} · ${number(ra.points)} points · ${number(p.raXp)} XP toward your level" else "Connect RetroAchievements to see those of your games") { a.nav.open(ListPage("achievements")) })
        add(Tile("Most played", duration(p.seconds), Color(0xFF9A3B2B), Icons.Default.Timer) { a.nav.open(ListPage("played")) })
    }
}

@Composable private fun settingTiles(a: MainActivity): List<Tile> {
    val app = a.app
    val lib by app.store.library.collectAsStateWithLifecycle()
    val drive by app.drive.state.collectAsStateWithLifecycle()
    val ftp by FtpService.address.collectAsStateWithLifecycle()
    app.ra.state.collectAsStateWithLifecycle().value
    val account by app.account.state.collectAsStateWithLifecycle()
    fun t(title: String, detail: String, color: Long, icon: ImageVector, page: String) = Tile(title, detail, Color(color), icon) { a.nav.open(ListPage(page)) }
    return listOf(
        t("Games", if (lib.scanning) "Looking for games" else plural(lib.games.size, "game"), 0xFF5B9A10, Icons.Default.FolderOpen, "games"),
        t("Emulation", "Video, sound, controllers, saving, cores and everything else", 0xFF3B4A5A, Icons.Default.SportsEsports, "emulation"),
        t("Connections", listOfNotNull(account.me?.takeIf { it.complete }?.let { "@${it.handle}" }, if (app.ra.signedIn) "RetroAchievements" else null, if (app.drive.on) (if (drive.busy) "Syncing saves" else "Save sync") else null).joinToString(" · ").ifEmpty { "Sink account, RetroAchievements, save sync, artwork" }, 0xFF1F72C4, Icons.Default.Hub, "connections"),
        t("File transfer", ftp ?: "Send games from a PC over FTP", 0xFF16697A, Icons.Default.SwapHoriz, "ftp"),
        t("Display and controls", "Theme, rotation, music, home screen, buttons", 0xFF9A3B2B, Icons.Default.Tune, "display"),
        t("About and updates", "Simu ${BuildConfig.VERSION_NAME}", 0xFF515B66, Icons.Default.Info, "about"),
    )
}

fun pickRoot(a: MainActivity) = a.nav.open(FolderPage("") { path ->
    a.app.store.settings["root"] = path
    a.app.store.rescan { a.app.art.fetchMissing() }
})
