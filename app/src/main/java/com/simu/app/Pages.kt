package com.simu.app

import android.content.Context
import android.graphics.drawable.Drawable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

@Composable fun PageView(a: MainActivity, p: Page) = when (p) {
    is SystemPage -> when (p.id) {
        "android" -> AppsPage(a, p)
        else -> {
            val lib by a.app.store.library.collectAsStateWithLifecycle()
            GamesPage(a, p, Systems[p.id]!!.name, lib.bySystem[p.id].orEmpty())
        }
    }
    is SearchPage -> {
        val lib by a.app.store.library.collectAsStateWithLifecycle()
        GamesPage(a, p, "“${p.text}”", remember(lib, p) { plainName(p.text).let { q -> lib.games.filter { q in plainName(it.title) } } })
    }
    is TagPage -> {
        val lib by a.app.store.library.collectAsStateWithLifecycle()
        GamesPage(a, p, p.rule.title, remember(lib, p) { lib.games.filter { p.rule.covers(it) && p.rule.matches(Tags.of(it.stem)) } })
    }
    is GamePage -> GameView(a, p)
    is ButtonsPage -> { LaunchedEffect(Unit) { while (true) { a.lookAtPad(); kotlinx.coroutines.delay(1000) } }; ButtonsView(a, p) }
    is RaPage -> RaView(a, p)
    is PersonPage -> PersonView(a, p)
    is PeoplePage -> PeopleView(a, p)
    is FeedPage -> FeedView(a, p)
    is ReviewsPage -> ReviewsView(a, p)
    is PostPage -> PostView(a, p)
    is ShotsPage, is ShotPage -> ShotsView(a, p)
    is ArtPage -> ArtView(a, p)
    is FolderPage -> FolderView(a, p)
    is ListPage -> ListView(a, p)
}

@Composable fun Title(text: String, detail: String = "") = Row(Modifier.fillMaxWidth().padding(end = 196.dp, bottom = 6.dp), Arrangement.spacedBy(12.dp), Alignment.Bottom) {
    T(text, 28.sp, weight = FontWeight.Light, modifier = Modifier.weight(1f, false))
    if (detail.isNotEmpty()) T(detail, 13.sp, LocalLook.current.dim, modifier = Modifier.padding(bottom = 4.dp))
}

/** The next or previous first letter in an alphabetical list. */
fun jump(titles: List<String>, from: Int, by: Int): Int {
    fun letter(n: Int) = titles[n].firstOrNull()?.uppercaseChar()?.let { if (it.isLetter()) it else '#' }
    if (from !in titles.indices) return 0
    var n = from
    while (n + by in titles.indices && letter(n) == letter(from)) n += by
    if (by < 0) while (n - 1 >= 0 && letter(n - 1) == letter(n)) n--
    return n
}

@Composable private fun GamesPage(a: MainActivity, p: Page, title: String, games: List<Entry>) {
    val app = a.app
    val look = LocalLook.current
    val sel = a.nav.spot(p.key)
    val v by app.art.version.collectAsStateWithLifecycle()
    val s by app.store.stats.collectAsStateWithLifecycle()
    val marks by app.ra.marks.collectAsStateWithLifecycle()
    // The list gets shorter when games are deleted or unmarked.
    LaunchedEffect(games.size) { if (games.isNotEmpty()) sel.intValue = minOf(sel.intValue, games.lastIndex) }
    val at = games.getOrNull(minOf(sel.intValue, games.lastIndex))
    Over(a.nav, at)
    val picked = a.nav.picked(p)
    OnPad { b ->
        if (!picking(a, p, games, at, b)) when (b) {
            Pad.LEFT -> sel.intValue = maxOf(0, sel.intValue - 1)
            Pad.RIGHT -> sel.intValue = (sel.intValue + 1).coerceIn(0, maxOf(0, games.lastIndex))
            Pad.L, Pad.UP -> sel.intValue = jump(games.map { it.title }, sel.intValue, -1)
            Pad.R, Pad.DOWN -> sel.intValue = jump(games.map { it.title }, sel.intValue, 1)
            Pad.A -> at?.let { open(a, it) }
            Pad.START -> if (at != null) menu(a, at) else simuMenu(a)
            Pad.Y -> at?.let { toggleFav(a, it) }
            Pad.B -> a.nav.back()
            Pad.X, Pad.SELECT -> Unit
        }
        true
    }
    Column(Modifier.fillMaxSize()) {
        Title(title, if (games.isEmpty()) "" else "${sel.intValue + 1} of ${games.size}" + pickedText(picked, games))
        if (at != null) {
            T(at.title, 18.sp, weight = FontWeight.Medium)
            FileName(app, at)
            val play = s.games[at.id]
            T(listOfNotNull(if (p is SystemPage) null else (at as? Game)?.let { Systems[it.system]!!.name } ?: "Android", duration(play?.seconds ?: 0), if (s.fav(at.id)) "Favorite" else null).joinToString(" · "), 13.sp, look.dim)
            Deck(games.size, sel, .74f, Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp), { if (picked != null) togglePick(a.nav, p, games[it]) else open(a, games[it]) }, { games.getOrNull(it)?.title.orEmpty() }, { games.getOrNull(it)?.let { g -> if (picked != null) pickedMenu(a, p, games) else menu(a, g) } }) { i -> games.getOrNull(i)?.let { if (it is Game) Cover(app, it, v, marks[it.id], if (picked != null) Alignment.TopStart else Alignment.TopEnd) else if (it is AndroidApp) AppPanel(app, it, v, true); if (picked != null) PickMark(it.id in picked) } }
        } else Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) { T(if (p is SearchPage) "No game matches." else "No games here.", 16.sp, look.dim) }
        if (picked != null) PickHints(picked, games) else Hints(*(if (at != null) arrayOf(Pad.A to "Play", Pad.B to "Back", Pad.START to "Options", Pad.X to "Select", Pad.Y to "Favorite", Pad.SELECT to "Search", Pad.L to "", Pad.R to "Letter") else arrayOf(Pad.B to "Back", Pad.START to "Options", Pad.SELECT to "Search")))
    }
}

/** Below a game's title: its region and version are only in the name of its file. Two lines, because they are at its end. */
@Composable fun FileName(app: App, e: Entry?) {
    val settings by app.store.settings.all.collectAsStateWithLifecycle()
    if (e is Game && settings["filenames"] != "0") T(e.file.name, 12.sp, LocalLook.current.dim, lines = 2)
}

@Composable private fun BoxScope.Cover(app: App, g: Game, v: Int, mark: RaMark? = null, corner: Alignment = Alignment.TopEnd) {
    val f = remember(g.id, v) { app.art.cover(g) }
    val sys = Systems[g.system]!!
    Glass(if (f != null) Color(0xFF15191A) else Color(sys.color)) {
        if (f != null) Picture(f, Modifier.matchParentSize().padding(3.dp), true)
        else {
            T(sys.short, 34.sp, Color.White.copy(alpha = .5f), FontWeight.Black, modifier = Modifier.align(Alignment.Center))
            PanelLabel(g.title)
        }
        Trophies(mark, 17.dp, Modifier.align(corner).padding(7.dp))
    }
}

@Composable private fun AppsPage(a: MainActivity, p: Page) {
    val apps by a.app.emulators.apps.collectAsStateWithLifecycle()
    val sel = a.nav.spot(p.key)
    // The list gets shorter when games are deleted or unmarked.
    LaunchedEffect(apps.size) { if (apps.isNotEmpty()) sel.intValue = minOf(sel.intValue, apps.lastIndex) }
    val at = apps.getOrNull(minOf(sel.intValue, apps.lastIndex))
    val v by a.app.art.version.collectAsStateWithLifecycle()
    Over(a.nav, at)
    val picked = a.nav.picked(p)
    val s by a.app.store.stats.collectAsStateWithLifecycle()
    OnPad { b ->
        if (!picking(a, p, apps, at, b)) when (b) {
            Pad.LEFT -> sel.intValue = maxOf(0, sel.intValue - 1)
            Pad.RIGHT -> sel.intValue = (sel.intValue + 1).coerceIn(0, maxOf(0, apps.lastIndex))
            Pad.L, Pad.UP -> sel.intValue = jump(apps.map { it.label }, sel.intValue, -1)
            Pad.R, Pad.DOWN -> sel.intValue = jump(apps.map { it.label }, sel.intValue, 1)
            Pad.A -> at?.let(a::play)
            Pad.START -> at?.let { appMenu(a, it) }
            Pad.Y -> at?.let { toggleFav(a, it) }
            Pad.B -> a.nav.back()
            else -> Unit
        }
        true
    }
    Column(Modifier.fillMaxSize()) {
        Title("Android", if (apps.isEmpty()) "" else "${sel.intValue + 1} of ${apps.size}" + pickedText(picked, apps))
        T(at?.label ?: "No apps", 18.sp, weight = FontWeight.Medium)
        T(if (at != null && s.fav(at.id)) "Favorite" else "", 13.sp, LocalLook.current.dim)
        Deck(apps.size, sel, 1f, Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp), { if (picked != null) togglePick(a.nav, p, apps[it]) else a.play(apps[it]) }, { apps.getOrNull(it)?.label.orEmpty() }, { apps.getOrNull(it)?.let { x -> if (picked != null) pickedMenu(a, p, apps) else appMenu(a, x) } }) { i ->
            apps.getOrNull(i)?.let { AppPanel(a.app, it, v); if (picked != null) PickMark(it.id in picked) }
        }
        if (picked != null) PickHints(picked, apps) else Hints(Pad.A to "Open", Pad.B to "Back", Pad.START to "Options", Pad.X to "Select", Pad.Y to "Favorite", Pad.L to "", Pad.R to "Letter")
    }
}

private fun pickedText(on: Set<String>?, list: List<Entry>) = if (on == null) "" else " · ${number(list.count { it.id in on })} selected"
@Composable private fun PickHints(on: Set<String>, list: List<Entry>) = Hints(Pad.X to "Select", Pad.Y to if (list.all { it.id in on }) "None" else "All", Pad.START to "Actions", Pad.B to "Done", Pad.L to "", Pad.R to "Letter")

private val icons = java.util.concurrent.ConcurrentHashMap<String, Drawable>()

/** tall: among the covers of other games, where its own cover comes first and a square picture is shown whole. */
@Composable private fun BoxScope.AppPanel(app: App, x: AndroidApp, v: Int, tall: Boolean = false) {
    val icon by produceState(icons[x.pkg], x.pkg) { if (value == null) value = withContext(Dispatchers.IO) { app.emulators.icon(x.pkg) }?.also { icons[x.pkg] = it } }
    val art = remember(x.id, v, tall) { if (tall) app.art.cover(x) ?: app.art.square(x) else app.art.square(x) }
    Glass(if (x.isGame) Color(0xFF5B9A10) else Color(0xFF4A6572)) {
        if (art != null) Picture(art, Modifier.matchParentSize().padding(if (tall) 3.dp else 2.dp), tall)
        else Picture(icon, Modifier.align(Alignment.Center).fillMaxSize(.52f).padding(bottom = 12.dp), true)
        PanelLabel(x.label)
    }
}

@Composable private fun GameView(a: MainActivity, p: GamePage) {
    val app = a.app
    val g = p.game
    val sys = Systems[g.system]!!
    val v by app.art.version.collectAsStateWithLifecycle()
    val s by app.store.stats.collectAsStateWithLifecycle()
    val settings by app.store.settings.all.collectAsStateWithLifecycle()
    val ra = raGame(app, g)
    val marks by app.ra.marks.collectAsStateWithLifecycle()
    val play = s.games[g.id]
    val buttons by app.buttons.version.collectAsStateWithLifecycle()
    val reviews by app.reviews.version.collectAsStateWithLifecycle()
    val rated = reviewsOf(a, g)
    Over(a.nav, g)
    val songs by app.songs.version.collectAsStateWithLifecycle()
    val items = listOfNotNull(
        Item("Play", play?.takeIf { it.last > 0 }?.let { "Last played ${day(it.last)}" }.orEmpty()) { a.play(g) },
        ra?.let { Item("Achievements", it.title, "${it.have} of ${it.total}") { a.nav.open(RaPage(it.id, g)) } },
        ra?.takeIf { !it.fits }?.let { Item("This version can't earn achievements", "RetroAchievements supports other files of this game. Select to see which", "!") { unfit(a, g, it.id) } },
        ra?.takeIf { it.fits && app.emulators.chosen(g) == Ps2.CORE }?.let { Item("No achievements with ARMSX2 yet", "It doesn't show Simu the game's memory. ${if (app.emulators.find(Emulators.NETHERSX2) != null) "NetherSX2 and LRPS2 can" else "LRPS2 can"}: choose one under “Play with”", "!") { a.nav.open(ListPage("core:${g.id}")) } },
        remember(g.id, reviews, rated) { reviewItem(a, g, rated) },
        Item("Play with", if (settings["core:${g.id}"] == null) "Same as the other ${sys.name} games" else "Only for this game", coreName(app.emulators.chosen(g))) { a.nav.open(ListPage("core:${g.id}")) },
        remember(settings, buttons) { buttonsItem(a, sys, g) },
        if (g.system in Cards.SYSTEMS) Item("Memory cards", "What is saved on them, slots and backup") { a.nav.open(ListPage("cards")) } else null,
        Item("Artwork", "Cover, screenshot, logo and square picture") { changeArt(a, g) },
        remember(g.id, songs) { app.songs.of(g) != null }.let { has -> Item("Song", "Plays while this game is in front", if (has) "✓" else "None") { a.pickSong(g) } },
        Item("File", g.path),
    )
    Column(Modifier.fillMaxSize()) {
        Title(g.title, "${sys.name} · ${duration(play?.seconds ?: 0)}")
        Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(18.dp)) {
            Box(Modifier.fillMaxHeight().widthIn(max = 240.dp).aspectRatio(.74f, true)) { Cover(app, g, v, marks[g.id]) }
            Menu(items, a.nav.spot(p.key), Modifier.weight(1f)) { if (it == Pad.B) a.nav.back() else if (it == Pad.X || it == Pad.START) gameMenu(a, g) else if (it == Pad.Y) toggleFav(a, g); true }
        }
        Hints(Pad.A to "Select", Pad.B to "Back", Pad.START to "Options", Pad.Y to if (s.fav(g.id)) "Remove from favorites" else "Add to favorites")
    }
}

/** Which files of the game would do. Asked first, because the list comes from the site. */
private fun unfit(a: MainActivity, g: Game, id: Int) {
    val app = a.app
    app.store.scope.launch {
        val names = app.ra.supported(id)
        a.runOnUiThread { a.nav.ask = Choose("Achievements need another version", "RetroAchievements knows games by the exact file, and yours isn't one it supports:\n${g.file.name}\n\n" +
            if (names.isEmpty()) "Its list couldn't be loaded. The page of the game on retroachievements.org shows it under “Supported Game Files”." else "It supports:\n" + names.take(5).joinToString("\n") + if (names.size > 5) "\nand ${names.size - 5} more" else "", Icons.Default.Warning, listOf(
            Item("OK") {},
            Item("Check the file again", "After you have replaced it") { app.ra.again(g); app.ra.looked.value++ },
            Item("Open the game's page", "retroachievements.org") { a.browse("https://retroachievements.org/game/$id") },
        )) }
    }
}

fun day(t: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(t))

@Composable fun Listing(a: MainActivity, p: Page, title: String, detail: String, items: List<Item>, x: Pair<String, () -> Unit>? = null) = Column(Modifier.fillMaxSize()) {
    Title(title, detail)
    Menu(items, a.nav.spot(p.key), Modifier.weight(1f).fillMaxWidth()) { if (it == Pad.B) a.nav.back() else if (it == Pad.X) x?.second?.invoke() else if (it == Pad.START) simuMenu(a) else if (it == Pad.Y) a.nav.side = true; true }
    Hints(*listOfNotNull(Pad.A to "Select", Pad.B to "Back", x?.let { Pad.X to it.first }).toTypedArray())
}

@Composable private fun ArtView(a: MainActivity, p: ArtPage) {
    val app = a.app
    val sel = a.nav.spot(p.key)
    val k = p.kind
    val search by produceState(ArtSearch(1), p) { app.art.all(p.game, k, p.title).conflate().collect { value = it } }
    val list = search.found
    val what = if (p.game is Panel) "picture" else k.title
    /** Done with this picture: on to the next kind, with the title that was searched for. */
    fun next() {
        a.nav.back()
        val to = p.rest?.firstOrNull()
        if (to != null) a.nav.open(p.copy(kind = to, rest = p.rest.drop(1))) else if (p.rest != null) app.store.say("That was all the artwork for ${p.game.title}")
    }
    fun use(n: Int) { list.getOrNull(n)?.let { c -> app.store.scope.launch { val ok = runCatching { app.art.use(p.game, k, c) }.getOrDefault(false); if (!ok) app.store.say("That picture couldn't be loaded.") else if (p.rest == null) app.store.say("${what.replaceFirstChar { it.uppercase() }} changed") }; next() } }
    fun other() { a.nav.ask = Type("Search for a $what", start = p.title) { t -> if (t.isNotBlank()) { a.nav.back(); a.nav.open(p.copy(title = t.trim())) } } }
    OnPad { b ->
        when (b) {
            Pad.LEFT -> sel.intValue = maxOf(0, sel.intValue - 1)
            Pad.RIGHT -> sel.intValue = (sel.intValue + 1).coerceIn(0, maxOf(0, list.lastIndex))
            Pad.A -> use(sel.intValue)
            Pad.X -> { app.art.remove(p.game, k); next() }
            Pad.Y -> other()
            Pad.L -> google(a, p)
            Pad.R -> if (p.rest != null) next()
            Pad.START -> { next(); a.pickPicture { app.art.use(p.game, k, it) } }
            Pad.B -> a.nav.back()
            else -> Unit
        }
        true
    }
    Column(Modifier.fillMaxSize()) {
        Title("Choose a $what", (if (p.rest != null) "${Kind.entries.size - p.rest.size} of ${Kind.entries.size} · " else "") + p.title)
        Row(Modifier.heightIn(min = 22.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            T(list.getOrNull(sel.intValue)?.let { "${it.source} · ${it.kind} · ${sel.intValue + 1} of ${list.size}" }.orEmpty(), 14.sp, LocalLook.current.dim)
            if (search.busy && list.isNotEmpty()) { Spinner(16.dp); T("Still looking: ${search.answered} of ${search.sources} sources answered", 13.sp, LocalLook.current.dim) }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Deck(list.size, sel, k.aspect, Modifier.fillMaxSize().padding(top = 8.dp), ::use, { list.getOrNull(it)?.source.orEmpty() }) { i -> list.getOrNull(i)?.let { c -> Glass(Color(0xFF15191A)) { LoadingPicture(if (c.url.startsWith("/")) File(c.url) else c.url, Modifier.matchParentSize().padding(if (k == Kind.LOGO) 20.dp else 3.dp)) } } }
            if (list.isEmpty()) Column(Modifier.align(Alignment.Center).widthIn(max = 460.dp).clip(RoundedCornerShape(8.dp)).background(LocalLook.current.card).padding(24.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
                val offline = search.failed.isNotEmpty()
                if (search.busy) Spinner(44.dp) else Icon(if (offline) Icons.Default.CloudOff else Icons.Default.SearchOff, null, Modifier.size(44.dp), LocalLook.current.dim)
                T(if (search.busy) "Looking for a $what" else if (offline) "Couldn't reach every source" else "No $what found", 18.sp, weight = FontWeight.Medium)
                T(if (search.busy) "${search.answered} of ${search.sources} sources answered" else if (offline) "No answer from ${search.failed.joinToString(", ")}. Check your connection, then try again." else if (search.sources == 0) "Every source is off. Turn them on in Settings › Connections › Artwork." else "Try another title, turn on more sources in Settings › Connections › Artwork, search Google, or use a picture from this device.", 13.sp, LocalLook.current.dim, lines = 4)
            }
        }
        val has = remember(p) { app.art.art(p.game, k) != null }
        if (p.rest != null) Hints(Pad.A to "Use", Pad.R to if (has) "Keep current" else "Skip", Pad.X to "None", Pad.Y to "Other title", Pad.L to "Google", Pad.START to "Device", Pad.B to "Stop")
        else Hints(Pad.A to "Use", Pad.B to if (has) "Keep current" else "Back", Pad.X to "None", Pad.Y to "Other title", Pad.L to "Google", Pad.START to "From this device")
    }
}

/** Every storage the device has: its own, SD cards, USB. */
fun storages(ctx: Context): List<File> = ctx.getExternalFilesDirs(null).filterNotNull().map { File(it.path.substringBefore("/Android/data")) }.distinct()

@Composable private fun FolderView(a: MainActivity, p: FolderPage) {
    val here = p.path.takeIf { it.isNotEmpty() }?.let(::File)
    val folders = remember(p.path) { if (here == null) storages(a) else Scanner.folders(here) }
    val known = remember(p.path) { folders.count { Systems.forFolder(it.name) != null } }
    val items = buildList {
        if (here != null) add(Item("Use this folder", if (known > 0) "${plural(known, "folder")} here ${if (known == 1) "is" else "are"} named after a system" else "Simu adds folders for your systems here, such as snes and psx") {
            while (a.nav.pages.lastOrNull() is FolderPage) a.nav.back()
            p.done(here.path)
        })
        folders.forEach { f -> add(Item(if (here != null) f.name else if (f.path.startsWith("/storage/emulated")) "Internal storage" else "Storage ${f.name}", if (here == null) f.path else Systems.forFolder(f.name)?.name.orEmpty()) { a.nav.open(FolderPage(f.path, p.done)) }) }
    }
    Listing(a, p, "Choose a folder", here?.path.orEmpty(), items)
}

private fun core(a: MainActivity, id: String): Pair<String, List<Item>> {
    val app = a.app
    val isSystem = Systems[id] != null
    val sys = Systems[id] ?: Systems[id.substringBefore('/')]!!
    val have = app.emulators.cores.value
    fun pick(v: String) { app.store.settings["core:$id"] = v; a.nav.back() }
    val now = app.store.settings["core:$id"]
    val name = if (isSystem) sys.name else app.store.library.value.byId[id]?.title ?: sys.name
    return "Play $name with" to listOf(Item(if (isSystem) "Automatic" else "Same as the other games", if (isSystem) "The best one you have installed" else coreName(app.emulators.chosen(sys)), if (now.isEmpty()) "✓" else "") { pick("") }) +
        app.emulators.options(sys).map { c ->
            val own = Emulators.ALONE.firstOrNull { it.id == c }
            val there = if (own != null) app.emulators.find(own) != null else c in have
            Item(coreName(c), when (there) { true -> "Installed"; false -> if (own != null) "Not installed" else "Downloaded when a game first needs it" } + aboutCore(c).let { if (it.isEmpty()) "" else ". $it" }, if (now == c) "✓" else "") { pick(c) }
        } + if (isSystem) apps(a, sys) else emptyList()
}

/** What there is to do about the apps that play a system outside of Simu. */
private fun apps(a: MainActivity, sys: GameSystem): List<Item> = a.app.run {
    val own = Emulators.ALONE.filter { it.system == sys.id }
    if (own.isEmpty()) return emptyList()
    listOf(head("Apps")) + own.map { x -> val s = emulators.find(x); Item(x.title, s ?: x.about, if (s != null) "Installed" else "") { if (s == null) a.browse(x.site) else emulators.openInfo(a, s) } } + listOfNotNull(
        if (sys.id == "ps2" && emulators.find(Emulators.NETHERSX2) != null) Item("Games folder for NetherSX2", netherHelp(store.library.value.bySystem["ps2"]?.firstOrNull()?.let(Emulators::folder) ?: "${store.settings["root"].ifEmpty { "Your games folder" }}/ps2")) { emulators.open(a, emulators.find(Emulators.NETHERSX2)!!) } else null,
        if (sys.id == "ps2") Item("PS2 BIOS", "From your own console. Games inside Simu need it, NetherSX2 has its own") { showBios(a) } else null,
        if (sys.id == "psp") Item("Bring saves from the PPSSPP app", "Saves and save states. Newer ones win, and nothing is deleted") { if (emulators.running() != null) store.say("Close the game that is running first.") else bringSaves(a, null, null) {} } else null,
    )
}

@Composable private fun ListView(a: MainActivity, p: ListPage) {
    val app = a.app
    val store = app.store
    val settings by store.settings.all.collectAsStateWithLifecycle()
    val secrets by store.secrets.all.collectAsStateWithLifecycle()
    val lib by store.library.collectAsStateWithLifecycle()
    val stats by store.stats.collectAsStateWithLifecycle()
    val profile by store.profile.collectAsStateWithLifecycle()
    val ra by app.ra.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    fun ask(title: String, text: String = "", start: String = "", secret: Boolean = false, done: (String) -> Unit) { a.nav.ask = Type(title, text, start, secret, done) }
    fun confirm(title: String, text: String, yes: String, op: () -> Unit) { a.nav.ask = Choose(title, text, items = listOf(Item("Cancel") {}, Item(yes, onClick = op))) }
    fun flip(title: String, detail: String, key: String, default: Boolean) = toggle(title, detail, settings[key]?.let { it == "1" } ?: default) { store.settings[key] = if (it) "1" else "0" }

    when {
        p.id.startsWith("core:") -> { settings.size; val (t, items) = core(a, p.id.removePrefix("core:")); Listing(a, p, t, "", items) }

        p.id == "games" -> {
            val root = store.root
            val folders = remember(settings, lib) { root?.let(Scanner::folders).orEmpty() }
            Listing(a, p, "Games", plural(lib.games.size, "game"), buildList {
                add(Item("Games folder", settings["root"] ?: "Not chosen yet") { if (a.files.value) pickRoot(a) else a.askFiles() })
                add(Item("Rescan", if (lib.scanning) "Looking for games" else lib.error ?: "Do this after adding or removing games. It also happens when you open Simu") { store.rescan { app.art.fetchMissing() } })
                add(Item("Options for every game", "Playlists and artwork. Convert to CHD from the options of a system or game") { simuMenu(a) })
                add(Item("Delete games by tag", "Such as Japan, Demo or Prototype, or everything that isn't USA. In all or some systems") { byTag(a) })
                val work by app.converter.state.collectAsStateWithLifecycle()
                work?.let { add(Item("Converting to CHD", it.detail, "${(it.part * 100).toInt()}%") { showConverting(a) }) }
                if (folders.isNotEmpty()) add(head("Folders"))
                val assigned = store.assigned()
                folders.forEach { f ->
                    val sys = Scanner.systemOf(f.name, assigned)
                    add(Item(f.name, value = sys?.name ?: if (assigned.containsKey(f.name)) "Hidden" else "Not recognized") {
                        fun set(v: String) { store.settings[Store.FOLDER + f.name] = v; store.rescan { app.art.fetchMissing() } }
                        a.nav.ask = Choose("What is in “${f.name}”?", items = listOf(Item("Automatic", Systems.forFolder(f.name)?.name ?: "Not recognized") { set("") }, Item("Hide this folder") { set(" ") }) + Systems.all.map { s -> Item(s.name) { set(s.id) } })
                    })
                }
            })
        }

        p.id == "tags" -> {
            val nav = a.nav
            val rule = nav.tags
            val of = remember(lib.games, rule.systems) { lib.games.filter(rule::covers).map { it to Tags.of(it.stem) } }
            val counts = remember(of) { HashMap<String, Int>().also { m -> of.forEach { (_, t) -> t.forEach { m.merge(it.name, 1, Int::plus) } } } }
            val going = remember(of, rule) { of.filter { rule.matches(it.second) }.map { it.first } }
            val none = remember(of) { of.count { it.second.isEmpty() } }
            fun go() = if (going.isEmpty()) store.say(if (rule.tags.isEmpty()) (if (rule.without) "First tick the tags you want to keep." else "First tick the tags you don't want.") else "No game goes with these tags.") else delete(a, going)
            // A ticked tag stays in the list when another system is chosen, so nothing is ticked unseen.
            fun rows(regions: Boolean) = Tags.ALL.filter { it.region == regions && (it.name in counts || it.name in rule.tags) }.map { t ->
                val on = t.name in rule.tags
                Item(t.name, plural(counts[t.name] ?: 0, "game"), if (on) "✓" else "") { nav.tags = rule.copy(tags = if (on) rule.tags - t.name else rule.tags + t.name) }
            }
            val regions = rows(true); val kinds = rows(false)
            Listing(a, p, "Delete games by tag", "${plural(going.size, "game")} to delete", buildList {
                add(Item("Delete ${plural(going.size, "game")}", "Shows what goes and asks first") { go() })
                add(Item("Look through them first", "Opens them as a selection: unmark what you want to keep, then delete") { if (going.isEmpty()) go() else TagPage(rule).let { nav.open(it); nav.pick(it, going.mapTo(HashSet()) { g -> g.id }) } })
                add(head("Which games"))
                // The ticks would mean the opposite, so they go.
                add(Item("Delete games", if (rule.without) "Tick the tags to keep. Everything else goes" else "Tick the tags to delete", if (rule.without) "Without the ticked tags" else "With a ticked tag") { nav.tags = rule.copy(without = !rule.without, tags = emptySet()) })
                add(Item("Systems", value = if (rule.systems.isEmpty()) "All" else if (rule.systems.size > 2) plural(rule.systems.size, "system") else Systems.all.filter { it.id in rule.systems }.joinToString(", ") { it.name }) { nav.open(ListPage("tagsystems")) })
                if (rule.without) add(toggle("Also games without any tag", "${plural(none, "game")} with no known tag in the file name", rule.untagged) { nav.tags = rule.copy(untagged = it) })
                else add(toggle("Also games for several regions", "Off: “(USA, Europe)” is only deleted when both are ticked", rule.any) { nav.tags = rule.copy(any = it) })
                if (regions.isNotEmpty()) { add(head("Regions")); addAll(regions) }
                if (kinds.isNotEmpty()) { add(head("Versions")); addAll(kinds) }
                if (regions.isEmpty() && kinds.isEmpty()) add(Item("No tags found", "None of these games has a tag such as (USA) or [Demo] in the name of its file"))
            }, "Delete" to { go() })
        }

        p.id == "tagsystems" -> {
            val rule = a.nav.tags
            Listing(a, p, "Systems", "Where to delete by tag", listOf(Item("All systems", value = if (rule.systems.isEmpty()) "✓" else "") { a.nav.tags = rule.copy(systems = emptySet()) }) + Systems.all.filter { it.id in lib.bySystem }.map { sys ->
                val on = sys.id in rule.systems
                Item(sys.name, plural(lib.bySystem.getValue(sys.id).size, "game"), if (on) "✓" else "") { a.nav.tags = rule.copy(systems = if (on) rule.systems - sys.id else rule.systems + sys.id) }
            })
        }

        p.id == "controls" -> {
            val v by app.buttons.version.collectAsStateWithLifecycle()
            val list = Systems.all.filter { it.id in lib.bySystem }
            Listing(a, p, "Controls in games", "", remember(v, settings, lib) { list.map { x -> buttonsItem(a, x, null).let { Item(x.name, value = it.value.ifEmpty { "Its own app" }, onClick = it.onClick) } } }.ifEmpty { listOf(Item("No games yet")) })
        }

        p.id == "cards" -> CardsView(a, p)
        p.id == "backup" -> BackupView(a, p)
        p.id == "saves" -> SavesView(a, p)
        p.id.startsWith("save:") -> SaveView(a, p)
        p.id.startsWith("card:") -> CardView(a, p)

        p.id == "emulation" -> Listing(a, p, "Emulation", "RetroArch, part of Simu", buildList {
            fun page(title: String, detail: String, way: String) = add(Item(title, detail) { app.emulators.openRetroArch(a, way) })
            add(Item("Emulator of a console", "In the games tab, press Start on the console and choose Emulator. Select to go there") { a.nav.pages.clear(); a.nav.tab = 1 })
            add(Item("Controls in games", "Which button does what, for each console. Single games have their own in their options") { a.nav.open(ListPage("controls")) })
            add(Item("Memory cards", "PlayStation 1 and 2: what is saved on them, slots and backup") { a.nav.open(ListPage("cards")) })
            add(head("While playing"))
            page("Video", "Size, filters, sync, fullscreen", "settings/video_settings")
            page("Audio", "Volume, delay, sync", "settings/audio_settings")
            page("Controllers", "Buttons, hotkeys, vibration, turbo", "settings/input_settings")
            page("Touch controls", "The buttons on the screen", "settings/onscreen_display_settings/onscreen_overlay_settings")
            page("Latency", "Run-ahead and what else makes games react faster", "settings/latency_settings")
            page("Saving", "Save states, automatic saves", "settings/saving_settings")
            page("Fast forward and rewind", "", "settings/frame_throttle_settings")
            page("On-screen messages", "Notifications and their looks", "settings/onscreen_display_settings")
            page("Achievements", "How they are shown. You sign in under Connections", "settings/retro_achievements_settings")
            page("Cores", "How they may use the device", "settings/core_settings")
            add(head("Everything else"))
            page("Configuration", "When settings are saved", "settings/configuration_settings")
            page("Drivers", "For video, sound and controllers", "settings/driver_settings")
            page("Recording", "", "settings/recording_settings")
            page("Menu", "What RetroArch's own menu shows", "settings/user_interface_settings")
            page("Accessibility", "", "settings/accessibility_settings")
            page("Power management", "", "settings/power_management_settings")
            page("Network", "Netplay and remote control", "settings/network_settings")
            page("Playlists", "", "settings/playlist_settings")
            page("User", "Name and language", "settings/user_settings")
            page("Folders", "Where its files are", "settings/directory_settings")
            page("Logging", "For finding problems", "settings/logging_settings")
            add(head("More"))
            page("Download and update", "Cores, cheats, shaders, touch controls", "online_updater")
            page("RetroArch's main menu", "Netplay, information, playlists", "")
        })

        p.id == "connections" -> {
            val me by app.account.state.collectAsStateWithLifecycle()
            val d by app.drive.state.collectAsStateWithLifecycle()
            val on = remember(settings, secrets, ra.user) { ArtSource.entries.count(app.art::on) }
            fun page(title: String, detail: String, value: String, id: String) = Item(title, detail, value) { a.nav.open(ListPage(id)) }
            val b by app.backups.saves.state.collectAsStateWithLifecycle()
            Listing(a, p, "Connections", "", listOfNotNull(
                page("Sink account", "Your name, level and friends in every Sink app", me.me?.takeIf { it.complete }?.let { "@${it.handle}" } ?: "Not signed in", "account"),
                page("Backup of your saves", "All games, by itself after playing. In Google Drive or any other place, also for a second device", if (!app.backups.saves.on) "Off" else if (b.problem != null) "!" else "On", "backup"),
                if (app.drive.works) page("Save sync", "The old way, with Google Drive", if (!app.drive.on) "Off" else if (d.busy) "Syncing" else "On", "drive") else null,
                page("RetroAchievements", "Sign in to see and earn achievements", if (!app.ra.signedIn) "Not signed in" else ra.user, "ra"),
                page("Artwork", "Where covers, screenshots and logos come from", "$on of ${ArtSource.entries.size} sources", "art"),
            ))
        }

        p.id == "art" -> {
            val busy by app.art.progress.collectAsStateWithLifecycle()
            Listing(a, p, "Artwork", busy?.let { "${it.done} of ${it.total}, ${it.found} found" }.orEmpty(), buildList {
                add(flip("Find artwork by itself", "For new games, whenever Simu looks for games", "art.auto", true))
                if (busy != null) add(Item("Scraping artwork", "Select to see the progress or stop") { showScraping(a) })
                else {
                    add(Item("Scrape missing artwork", "Covers, screenshots, logos and square pictures for every game, also Android games. Asks again where nothing was found") { scrape(a, app.art.everything().filter(app.art::lacks), ArtStore.Only.MISSING) })
                    add(Item("Scrape all artwork again", "Replaces the pictures of every game") { again(a, app.art.everything()) })
                }
                add(head("Sources, asked in this order"))
                ArtSource.entries.forEach { s ->
                    val ready = remember(secrets, ra.user) { app.art.ready(s) }
                    add(Item(s.title, s.about, if (!ready) "Set up" else if (settings["art.${s.id}"] == "0") "Off" else "On") {
                        if (s == ArtSource.RA && !ready) a.nav.open(ListPage("ra")) else if (s.needs.isNotEmpty()) a.nav.open(ListPage("art:${s.id}")) else store.settings["art.${s.id}"] = if (settings["art.${s.id}"] == "0") "1" else "0"
                    })
                }
            })
        }
        p.id.startsWith("art:") -> {
            val s = ArtSource.entries.first { it.id == p.id.removePrefix("art:") }
            Listing(a, p, s.title, "", listOf(flip("Use ${s.title}", s.about, "art.${s.id}", true)) +
                s.needs.map { (k, t) -> val hide = k != "ss.user" && k != "igdb.id"; Item(t, value = secrets[k]?.let { if (hide) "Entered" else it } ?: "Not entered") { ask(t, start = if (hide) "" else secrets[k].orEmpty(), secret = "assword" in t) { store.secrets[k] = it.trim() } } } +
                Item("Get it on the web", s.site) { a.browse(s.site) })
        }

        p.id == "ra" -> {
            val lists by app.ra.work.collectAsStateWithLifecycle()
            val here = remember(lists == null, secrets) { app.ra.offline.count() }
            val late = remember(lists == null, secrets, ra) { app.ra.offline.waiting(app.ra.player).size }
            fun password(user: String) = ask("Password of $user", "Sent to RetroAchievements once, to get the key emulators use. Simu doesn't keep the password.", secret = true) { pw ->
                if (pw.isNotEmpty()) store.scope.launch { store.say(app.ra.signInToPlay(user, pw) ?: "You earn achievements in games now"); app.lists() }
            }
            val playing = listOfNotNull(
                head("While playing"),
                if (app.ra.plays) Item("Earn achievements in games", "As ${app.ra.player}. Also offline: what you earn is sent as soon as there is internet", "On") {
                    confirm("Stop earning achievements?", if (late > 0) "${plural(late, "achievement")} not sent yet will go out when you turn this on again." else "Games go on without them, and the downloaded lists are removed.", "Turn off") { app.ra.stopPlaying() }
                } else Item("Earn achievements in games", "Sign in once with your RetroAchievements password", "Off") {
                    if (app.ra.player.isNotEmpty()) password(app.ra.player) else ask("RetroAchievements user name") { if (it.isNotBlank()) password(it.trim()) }
                },
                if (app.ra.signedIn) flip("Get lists by itself", "New games get their achievement lists after they are found, so they work offline. Many at once wait for Wi-Fi", "ra.auto", true).let { x -> Item(x.title, x.detail, x.value) { x.onClick!!(); if (store.settings.on("ra.auto", true)) app.lists() else if (app.ra.quiet) app.ra.stop() } } else null,
                if (app.ra.plays && app.ra.signedIn) Item("Download all achievements", lists?.let { it.title + if (it.detail.isEmpty()) "" else ": ${it.detail}" } ?: "So a game you never started works offline too. Those you play are kept anyway", if (lists != null) "Running" else plural(here, "game")) {
                    getLists(a, store.library.value.games.filter { (Systems[it.system]?.ra ?: 0) > 0 })
                } else null,
                if (late > 0) Item("Waiting to be sent", "Earned offline. Select to try now", "$late") { store.scope.launch { store.say(app.ra.sendLate() ?: "Everything is sent"); app.ra.refresh() } } else null,
                Item("Casual, not hardcore", "RetroAchievements counts hardcore only for emulators it has approved, and Simu is new. Until then your unlocks count as casual"),
            )
            Listing(a, p, "RetroAchievements", ra.user, (if (app.ra.signedIn) listOf(
            Item("Refresh", ra.error ?: if (ra.busy) "Loading" else "${number(ra.points)} points, ${plural(ra.games.sumOf { it.have }, "achievement")}") { store.scope.launch { app.ra.refresh() } },
            Item("Your achievements") { a.nav.open(ListPage("achievements")) },
            Item("Sign out") { confirm("Sign out of RetroAchievements?", "The XP from it leaves your level until you sign in again.", "Sign out") { app.ra.signOut() } },
        ) else listOf(
            Item("Sign in", "With your user name and web API key") {
                ask("RetroAchievements user name") { user -> if (user.isNotBlank()) ask("Web API key", "On retroachievements.org: Settings › Keys. It shows Simu your profile and progress.") { key ->
                    store.scope.launch { store.say(app.ra.signIn(user, key) ?: "Signed in"); app.lists() }
                } }
            },
            Item("Find your web API key", "retroachievements.org/settings") { a.browse("https://retroachievements.org/settings") },
            Item("What it's worth", "Each achievement adds $XP_PER_RA XP to your level, and mastering a game $XP_PER_RA_MASTERY XP"),
        )) + playing)
        }

        p.id == "drive" -> {
            val d by app.drive.state.collectAsStateWithLifecycle()
            Listing(a, p, "Save sync", if (d.at > 0) "Last synced ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(d.at))}" else "", buildList {
                add(toggle("Sync with Google Drive", "Optional. Keeps your saves in a “Simu Saves” folder in your own Drive. Simu can't see your other files", settings["drive"] == "1") { if (it) a.connectDrive() else app.drive.turnOff() })
                if (settings["drive"] == "1") add(Item("Sync now", if (d.busy) "Syncing" else d.message ?: "Also happens when you open Simu and after every game") { store.scope.launch { app.drive.sync() } })
                else if (d.message != null) add(Item("Not connected", d.message!!))
                add(head("What to sync"))
                DriveSync.FOLDERS.forEach { f -> add(flip(f.title, settings["save.${f.id}"] ?: f.path, "sync.${f.id}", f.default)) }
                add(head("Where they are"))
                DriveSync.FOLDERS.forEach { f -> add(Item("${f.title} folder", settings["save.${f.id}"] ?: f.path) { a.nav.open(FolderPage("") { store.settings["save.${f.id}"] = it }) }) }
                add(Item("Good to know", "Nothing is ever deleted by syncing. A save that gets replaced is first copied to Android/data/com.simu.app/files/save-backups."))
            })
        }

        p.id == "ftp" -> {
            val on by FtpService.address.collectAsStateWithLifecycle()
            val error by FtpService.error.collectAsStateWithLifecycle()
            Listing(a, p, "File transfer", "", buildList {
                add(toggle("FTP server", error ?: "Lets a PC on the same Wi-Fi put games in your games folder. Turn it off when you're done: FTP isn't encrypted", on != null) { if (it) a.startFtp() else FtpService.stop(a) })
                add(Item("Address", "Type this in FileZilla, WinSCP or the Windows Explorer address bar", on ?: "Off"))
                add(Item("User name", value = FtpService.USER))
                val password = remember(secrets) { FtpService.password(store) }
                add(Item("Password", "Select to make a new one", password) { FtpService.stop(a); FtpService.newPassword(store) })
            })
        }

        p.id == "account" -> {
            val s by app.account.state.collectAsStateWithLifecycle()
            val me = s.me
            fun name() = ask("Choose your user name", "Lowercase letters, numbers and _. It's the same in every Sink app and can't be changed later.") { t ->
                if (SinkAccount.HANDLE.matches(t)) app.account.create(t) else store.say("Only a-z, 0-9 and _, at most 40 characters.")
            }
            Listing(a, p, "Sink account", if (s.busy) "One moment" else "", buildList {
                s.error?.let { add(Item("Something went wrong", it)) }
                when {
                    me == null && !app.accountsReady -> add(Item("Sign-in isn't ready yet", "It comes with an update. Your history is kept on this device and moves to your account then."))
                    me == null -> add(Item("Sign in with Google", "Your Sink account: the same name, picture and level in every Sink app. Your play history and favorites follow you to other devices") { app.account.signIn { googleToken(a) } })
                    !me.complete && s.full -> {
                        add(Item("New accounts are full right now", "Join the waitlist and we'll write to you when there's room."))
                        add(Item("Join the waitlist", "Opens sinkme.app in the browser") { a.browse("https://sinkme.app/waitlist") })
                        add(Item("Look again", "Is there room by now?") { app.account.again() })
                        add(Item("Sign out", "Everything else in Simu works without an account") { app.account.signOut() })
                    }
                    !me.complete -> { add(Item("Choose a user name", "You're new to Sink: one more step") { name() }); add(Item("Sign out") { app.account.signOut() }) }
                    else -> {
                        add(Item(me.name.ifEmpty { me.handle }, me.bio, "@${me.handle}", remember(me.photo) { photo(me.photo) }))
                        add(Item("Sync now", if (s.synced > 0) "Up to date" else "Your play history, favorites and level") { scope.launch { app.account.sync() } })
                        val no by app.playing.refused.collectAsStateWithLifecycle()
                        val shows = settings[NowPlaying.KEY] == "1"
                        add(toggle("Show what I play", if (shows && no) "Sink Accounts doesn't take it yet: its new rules have to be published first" else "Everyone sees the name of your game while it runs, in Simu and other Sink apps", shows) { app.playing.share(it) })
                        val noPosts by app.posts.refused.collectAsStateWithLifecycle()
                        val late by app.posts.late.collectAsStateWithLifecycle()
                        val posts = settings[Posts.KEY] == "1"
                        add(toggle("Post what I play and earn", if (posts && noPosts) "Sink Accounts doesn't take your posts right now. They wait on this device" else if (late) "Some of your posts couldn't move to Sink Accounts for days. Nothing is lost, and Simu keeps trying" else "Games, achievements and Simu's trophies go to your feed, for everyone to see", posts) { app.posts.share(it) })
                        if (posts) add(toggle("Pictures of achievements", "A screenshot of each moment, all in one picture, in the post about them", settings[Wins.PICTURES] == "1") { app.wins.choose(it); app.share() })
                        add(toggle("Offer a review after a game", "Once for each game, after you have played it for an hour", settings[Reviews.ASK] != "0") { app.store.settings[Reviews.ASK] = if (it) "1" else "0" })
                        if (app.alerts.there) add(Item("Alerts", "Comments, likes and new followers, also while Simu is closed") { a.nav.open(ListPage("alerts")) })
                        add(Item("Your feed", "What others see. You can delete Simu's posts there") { a.nav.open(PersonPage(me.handle)) })
                        add(Item("Sign out") { confirm("Sign out?", "Your games and history stay on this device.", "Sign out") { app.account.signOut() } })
                    }
                }
            })
        }

        p.id == "alerts" -> { app.alerts.elsewhere.collectAsStateWithLifecycle().value; Listing(a, p, "Alerts", "", remember(settings, app.alerts.elsewhere.value) { alertItems(a) }) }

        p.id == "display" -> { LaunchedEffect(Unit) { a.lookAtPad() }; Listing(a, p, "Display and controls", "", listOfNotNull(
            Item("Theme", value = (LOOKS.firstOrNull { it.id == settings["look"] } ?: LOOKS[0]).title) { a.nav.ask = Choose("Theme", items = LOOKS.map { l -> Item(l.title) { store.settings["look"] = l.id } }) },
            flip("File names", "Below the titles of games, with their region and version", "filenames", true),
            flip("Moving background", "The green ribbons flow", "flow", true),
            flip("Swap A and B", "In Simu's menus. Also X and Y. For controllers with the Nintendo layout", "swap", false),
            Item("Controls in games", "Which button does what, for each console. Single games have their own in their options") { a.nav.open(ListPage("controls")) },
            *HotKey.entries.map { hotItem(a, it) }.toTypedArray(),
            photosItem(a),
            flip("Music", "Plays while Simu is open, and stops for games and other music", "music", true).let { x -> Item(x.title, x.detail, x.value) { x.onClick!!(); app.music.update(asked = true) } },
            Item("Music volume", value = (Music.LEVELS[settings["music.level"].orEmpty()] ?: Music.LEVELS.getValue("")).first) {
                a.nav.ask = Choose("Music volume", items = Music.LEVELS.map { (k, v) -> Item(v.first) { store.settings["music.level"] = k; app.music.update() } })
            },
            Item("Choose a song", "Any music file on this device") { a.pickSong() },
            if (app.music.song.collectAsStateWithLifecycle().value) flip("Simu's own theme", "Plays instead of your song, which is kept", "music.theme", false).let { x -> Item(x.title, x.detail, x.value) { x.onClick!!(); app.music.update(again = true) } } else null,
            flip("Sounds", "For moving, selecting, going back, trophies and updates", "sounds", true),
            if (app.sounds.others) flip("Simu's own sounds", "Play instead of the sounds from your personal build, which are kept", "sounds.theme", false).let { x -> Item(x.title, x.detail, x.value) { x.onClick!!(); app.sounds.load() } } else null,
            if (!Batteries.allowed(a)) Item("Battery of headphones", "Allow access to nearby devices to see it in the corner", "Off") { a.askBluetooth() } else null,
            settings["home.offered"].let { toggle("Use as home screen", "Optional. Android then asks which home screen to use", a.offersHome()) { on -> a.offerHome(on); store.settings["home.offered"] = if (on) "1" else "" } },
        )) }

        p.id == "about" -> {
            val u by app.updater.state.collectAsStateWithLifecycle()
            Listing(a, p, "About and updates", "", listOfNotNull(
                Item("Simu ${BuildConfig.VERSION_NAME}", "With RetroArch inside, also starts PPSSPP and NetherSX2. It comes without games"),
                Item("Source code and licenses", "Free software under the GNU GPL, version 3, without warranty. Contains RetroArch by the libretro team. Genres of games from Wikidata (CC0) and libretro-database (CC BY-SA 4.0)") { a.browse("https://github.com/CoolBeanGames/simu") },
                u.ready?.let { Item("Install Simu $it", "Downloaded and checked") { app.updater.install() } },
                flip("Update by itself", "New versions from GitHub are downloaded and go in when you leave Simu. Android asks you to confirm the first one", "update.auto", true),
                Item("Check for updates", if (u.busy) "Checking" else u.message ?: "Simu also looks by itself") { app.updater.check(asked = true) },
                Item("What's new", "github.com/${BuildConfig.REPO}") { a.browse("https://github.com/${BuildConfig.REPO}/releases") },
            ))
        }

        p.id == "level" -> Listing(a, p, "Level ${profile.level}", "${number(profile.total)} XP", listOf(
            Item("Next level", "${number(levelStart(profile.level + 1) - profile.total)} XP to go", "${(profile.part * 100).toInt()}%"),
            Item("Playing", "1 XP for every $MINUTES_PER_XP minutes", "${number((profile.seconds / 60 / MINUTES_PER_XP).toInt())} XP"),
            Item("Awards", "${profile.earned} earned", "${number(profile.awards.filter { it.earned }.sumOf { it.xp })} XP") { a.nav.open(ListPage("awards")) },
            Item("RetroAchievements", "$XP_PER_RA XP each, $XP_PER_RA_MASTERY for mastering a game", "${number(profile.raXp)} XP"),
            Item("Other Sink apps", "Sink, Pod-Sink and the rest count toward the same level", "${number(profile.elsewhere)} XP"),
        ))
        p.id == "awards" -> Listing(a, p, "Awards", "${profile.earned} of ${profile.awards.size}", profile.awards.groupBy { it.group }.flatMap { (group, all) ->
            listOf(head(group)) + all.map { Item(it.title, it.what, if (it.earned) "✓ ${it.xp} XP" else "${number(it.have.toInt())} of ${number(it.need.toInt())} · ${it.xp} XP") }
        })
        p.id == "diamonds" -> ra.games.filter { it.complete }.let { all -> Listing(a, p, "Diamond trophies", plural(all.size, "game"), all.map { g -> Item(g.title, g.console, "${g.total} of ${g.total}", RetroAchievements.MEDIA + g.icon) { app.diamonds.again(g) } }.ifEmpty { listOf(Item("None yet", "Earn every achievement in a game, and its diamond trophy goes here. Your games show how far you are.") { a.nav.open(ListPage("achievements")) }) }) }
        p.id == "achievements" -> AchievementsView(a, p)
        p.id == "played" -> {
            val list = remember(stats, lib) { stats.games.entries.filter { it.value.seconds > 0 }.sortedByDescending { it.value.seconds }.take(100) }
            Listing(a, p, "Most played", duration(profile.seconds), if (list.isEmpty()) listOf(Item("Nothing yet", "Play something, and it shows up here.")) else list.map { (id, x) ->
                val g = lib.byId[id]
                Item(g?.title ?: titleOf(id.substringAfterLast('/').substringBeforeLast('.')), Systems[id.substringBefore('/')]?.name ?: "Android", duration(x.seconds).removeSuffix(" played"), g?.let(app.art::square), onClick = g?.let { { a.nav.open(GamePage(it)) } })
            })
        }
        p.id == "recent" -> Listing(a, p, "Latest achievements", "", if (ra.recent.isEmpty()) listOf(Item("Nothing in the last two months")) else ra.recent.map { Item(it.title, "${it.game} · ${it.what}", "${it.points}", RetroAchievements.badge(it)) })
    }
}
