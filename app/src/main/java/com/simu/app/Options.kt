package com.simu.app

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import kotlinx.coroutines.launch
import java.io.File

/** The menus behind Start, a long press or a right click. */

fun MainActivity.ui(op: () -> Unit) = runOnUiThread(op)

/** Artwork and song: the same for a game file and an Android app. */
private fun artwork(a: MainActivity, e: Entry) = listOfNotNull(
    Item("Scrape", "Artwork for this game, its console or everything") { scrapeMenu(a, e) },
    Item(if (a.app.songs.of(e) == null) "Choose a song" else "Change song", "Plays while this game is in front") { a.pickSong(e) },
    if (a.app.songs.of(e) != null) Item("Remove song") { a.app.songs.remove(e) } else null,
).toTypedArray()

private fun about(k: Kind) = when (k) { Kind.BOX -> "In lists"; Kind.SCREEN -> "The background"; Kind.LOGO -> "On the last played panel"; Kind.SQUARE -> "The last played panel, Android games and small pictures" }

/** Everything about getting pictures, from one game. */
private fun scrapeMenu(a: MainActivity, e: Entry) {
    val art = a.app.art
    val system = (e as? Game)?.let { Systems[it.system]!! }
    val name = system?.name?.substringBefore(" /") ?: "Android"
    a.nav.ask = Choose("Scrape", e.title, Icons.Default.Image, listOf(
        Item("All", "Finds cover, logo and square picture, then you pick a screenshot") { scrape(a, listOf(e), ArtStore.Only.ALL) }) +
        Kind.entries.map { k -> Item(k.title.replaceFirstChar { it.uppercase() }, "Pick one yourself. ${about(k)}", if (art.art(e, k) != null) "✓" else "None") { a.nav.open(ArtPage(e, k, art.nameOf(e))) } } +
        listOf(
            head("More games"),
            Item("All $name games") { scrapeMany(a, "All $name games", if (system != null) a.app.store.library.value.bySystem[system.id].orEmpty() else a.app.emulators.apps.value.filter { it.isGame }) },
            Item("All games for all consoles") { scrapeMany(a, "All games for all consoles", art.everything()) },
            Item("Scrape settings", "Where the pictures come from") { a.nav.open(ListPage("art")) },
        ))
}

private fun scrapeMany(a: MainActivity, title: String, all: List<Entry>) {
    val lacking = all.filter(a.app.art::lacks)
    a.nav.ask = Choose(title, "", Icons.Default.Image, listOf(
        Item("Only what is missing", "${plural(lacking.size, "game")} of ${number(all.size)} without all four pictures") { scrape(a, lacking, ArtStore.Only.MISSING) },
        Item("Everything again", "Replaces the pictures of ${plural(all.size, "game")}") { again(a, all) },
        Item("Cancel") {},
    ))
}

fun changeArt(a: MainActivity, e: Entry) {
    a.nav.ask = Choose("Artwork of ${e.title}", "", Icons.Default.Image, listOf(Item("Choose all", "Cover, screenshot, logo and square picture, one after another") { Kind.entries.let { a.nav.open(ArtPage(e, it.first(), a.app.art.nameOf(e), it.drop(1))) } }) + Kind.entries.map { k ->
        Item(k.title.replaceFirstChar { it.uppercase() }, about(k), if (a.app.art.art(e, k) != null) "✓" else "None") { a.nav.open(ArtPage(e, k, a.app.art.nameOf(e))) }
    })
}

fun gameMenu(a: MainActivity, g: Game) {
    val app = a.app
    val lib = app.store.library.value
    val discs = if (Discs.canList(g)) Discs.of(g, lib.games) else null
    a.nav.ask = Choose(g.title, "", Icons.Default.SportsEsports, items = listOfNotNull(
        achievementsItem(a, g),
        Item("Details", "Emulator, artwork and file") { a.nav.open(GamePage(g)) },
        reviewItem(a, g),
        buttonsItem(a, Systems[g.system]!!, g),
        discs?.let { d -> if (d.size > 1) Item("Generate playlist", "Puts ${d.size} discs behind one entry and hides them") { makePlaylists(a, listOf(d)) } else Item("Generate playlist", "No other disc of this game was found") },
        if (g.file.extension.equals("m3u", true)) Item("Remove playlist", "Shows the discs one by one again") { removePlaylist(a, g) } else null,
        if (app.converter.sources(listOf(g)).isNotEmpty()) Item("Convert to CHD", "The same game in a smaller file") { convert(a, listOf(g), g.title) } else null,
        *artwork(a, g),
        if (g.file.extension.equals("m3u", true)) Item("Delete with all discs", "The playlist and every disc in it") { delete(a, listOf(g)) } else Item("Delete", "Removes the game from this device") { delete(a, listOf(g)) },
    ), y = favorite(a, g))
}

/** Marked games of every system, and marked Android apps, in one alphabetical list. An app that was uninstalled keeps its mark. */
fun favorites(games: List<Game>, apps: List<AndroidApp>, s: Stats): List<Entry> = (games + apps).filter { s.fav(it.id) }.sortedBy { it.title.lowercase() }

fun toggleFav(a: MainActivity, e: Entry) = a.app.store.change { it.toggleFav(e.id, System.currentTimeMillis()) }
private fun favorite(a: MainActivity, e: Entry) = Flip({ if (a.app.store.stats.value.fav(e.id)) "Remove from favorites" else "Add to favorites" }) { toggleFav(a, e) }

fun open(a: MainActivity, e: Entry) { when (e) { is Game -> a.play(e); is AndroidApp -> a.play(e) } }
fun menu(a: MainActivity, e: Entry) { when (e) { is Game -> gameMenu(a, e); is AndroidApp -> appMenu(a, e) } }

/** For one panel of the games tab: a system or "android". */
fun systemMenu(a: MainActivity, id: String, title: String, all: List<Entry>) {
    val app = a.app
    val system = Systems[id]
    val games = all.filterIsInstance<Game>()
    val sets = playlists(games)
    a.nav.ask = Choose("$title · ${plural(all.size, "game")}", "", Icons.Default.Folder, items = listOfNotNull(
        system?.let { Item("Emulator", "What ${it.name} games are played with", value = coreName(app.emulators.chosen(it))) { a.nav.open(ListPage("core:${it.id}")) } },
        system?.let { buttonsItem(a, it, null) },
        if (sets.isNotEmpty() || id in DISCS) allPlaylists(a, sets) else null,
        if (id in Cards.SYSTEMS) Item("Memory cards", "What is saved on them, slots and backup") { a.nav.open(ListPage("cards")) } else null,
        if (system != null && "chd" in system.exts) Item("Convert all to CHD", "Every .cue, .iso and .bin in this folder") { convert(a, games, title) } else null,
        if (system != null && games.isNotEmpty()) Item("Delete games by tag", "Only in $title") { byTag(a, setOf(id)) } else null,
        head("Artwork"),
        Item(if (app.art.panel(id) == null) "Choose a picture for this panel" else "Change the picture of this panel", "From the artwork sources, Google or this device") { a.nav.open(ArtPage(Panel(id, title), Kind.SCREEN, title.substringBefore(" /"))) },
        if (app.art.panel(id) != null) Item("Remove the picture of this panel") { app.art.remove(Panel(id, title), Kind.SCREEN) } else null,
        Item("Scrape missing artwork") { scrape(a, all.filter(app.art::lacks), ArtStore.Only.MISSING) },
        Item("Scrape all artwork again") { again(a, all) },
        Item("Scrape settings") { a.nav.open(ListPage("art")) },
    ))
}

/** Where nothing in particular is selected. */
fun simuMenu(a: MainActivity) {
    val app = a.app
    val games = app.store.library.value.games
    a.nav.ask = Choose("Simu · ${plural(games.size, "game")}", "", Icons.Default.Tune, items = listOfNotNull(
        Item("Look for new games") { app.store.rescan { app.art.fetchMissing() } },
        allPlaylists(a, playlists(games)),
        head("Artwork for every game"),
        Item("Scrape missing artwork") { scrape(a, app.art.everything().filter(app.art::lacks), ArtStore.Only.MISSING) },
        Item("Scrape all artwork again") { again(a, app.art.everything()) },
        Item("Scrape settings") { a.nav.open(ListPage("art")) },
    ))
}

fun appMenu(a: MainActivity, x: AndroidApp) {
    a.nav.ask = Choose(x.label, "", Icons.Default.Android, y = favorite(a, x), items = listOfNotNull(if (x.isGame) reviewItem(a, x) else null, Item("App info") { a.app.emulators.openInfo(a, x.pkg) }, *artwork(a, x), Item("Uninstall", "Android asks you to confirm") { a.uninstall(x) }))
}

// ---- Artwork ----

fun scrape(a: MainActivity, list: List<Entry>, only: ArtStore.Only) {
    val app = a.app
    if (list.isEmpty()) { app.store.say("Nothing is missing here."); return }
    val page = a.nav.pages.lastOrNull()
    val one = list.singleOrNull()
    val began = app.art.scrape(list, only) { found ->
        if (one == null) app.store.say("Found artwork for $found of ${plural(list.size, "game")}")
        else if (found == 0) app.store.say("No source has artwork for this game.")
        else a.ui {
            // Which screenshot is a matter of taste. Not when the person has moved on.
            if (app.art.art(one, Kind.SCREEN) != null && a.nav.pages.lastOrNull() == page) a.nav.open(ArtPage(one, Kind.SCREEN, app.art.nameOf(one)))
            else app.store.say("Artwork found")
        }
    }
    if (!began) app.store.say("Simu is already looking for artwork.")
    showScraping(a)
}
fun showScraping(a: MainActivity) { a.nav.ask = Progress("Scraping artwork", Icons.Default.Image, a.app.art.work) { a.app.art.cancel() } }

fun again(a: MainActivity, list: List<Entry>) {
    a.nav.ask = Choose("Scrape ${plural(list.size, "game")} again?", "New pictures replace the old ones, also those you chose yourself. Where nothing is found, the old picture stays.", Icons.Default.Image, listOf(Item("Scrape") { scrape(a, list, ArtStore.Only.ALL) }, Item("Cancel") {}))
}

/** Google has no way for apps to search its pictures, so the person does it in the browser and shares one back. */
fun google(a: MainActivity, p: ArtPage) {
    a.nav.ask = Choose("Search Google Images", "Your browser opens with a search. Hold down on a picture you like, choose Share image, and pick Simu.\nOr download it, come back and use “From this device”.", Icons.Default.Search, listOf(
        Item("Open the browser") { a.app.art.expect(p.game, p.kind); a.browse("https://www.google.com/search?udm=2&q=${enc(ArtStore.words(p.game, p.kind, p.title))}") }, Item("Cancel") {}))
}

// ---- Playlists ----

/** Systems whose games often come on several discs: they always offer to make playlists. */
private val DISCS = setOf("psx", "ps2", "dreamcast", "gc")

private fun allPlaylists(a: MainActivity, sets: List<List<Game>>) = Item("Make all playlists", if (sets.isEmpty()) "No game here has several discs without a playlist" else "${plural(sets.size, "game")} on several discs: one entry each, and the discs are hidden") {
    if (sets.isEmpty()) a.app.store.say("Nothing to do: no game here has several discs without a playlist.") else makePlaylists(a, sets)
}

private fun playlists(games: List<Game>) = games.filter(Discs::canList).groupBy { it.system to Discs.base(it.stem).lowercase() }.values.map { Discs.of(it.first(), games) }.filter { it.size > 1 }

private fun makePlaylists(a: MainActivity, sets: List<List<Game>>) {
    val app = a.app
    app.store.scope.launch {
        val made = ArrayList<Game>(); val problems = ArrayList<String>()
        for (d in sets) try { made += Discs.write(d).also { app.inherit(d.first(), it) } } catch (e: Exception) { problems += (e as? DiscError)?.message ?: "The playlist for “${Discs.base(d.first().stem)}” couldn't be saved." }
        app.store.rescan()?.join()
        if (problems.isNotEmpty()) a.ui { a.nav.ask = Choose("Some playlists weren't made", problems.joinToString("\n"), Icons.Default.Warning, listOf(Item("OK") {})) }
        else app.store.say(if (made.size == 1) "Playlist made for ${made[0].title}" else "${made.size} playlists made")
    }
}

private fun removePlaylist(a: MainActivity, g: Game) {
    val left = Scanner.parts(g.file).count { it.isFile }
    a.nav.ask = Choose("Remove this playlist?", "Only the .m3u file is deleted. ${if (left == 0) "None of its discs were found, though." else "Its ${plural(left, "disc")} will be listed one by one."}", Icons.Default.Warning, listOf(Item("Cancel") {}, Item("Remove") {
        a.app.store.scope.launch { if (g.file.delete()) a.app.store.rescan() else a.app.store.say("The playlist couldn't be deleted.") }
    }))
}

/** A deletion that is running. It stops between two games, never in the middle of one. */
object Deletion {
    val state = kotlinx.coroutines.flow.MutableStateFlow<Work?>(null)
    @Volatile var stop = false
    const val TITLE = "Deleting games"

    /** How many files are gone, and how many couldn't be deleted. */
    fun run(files: List<File>, games: List<Game>): Pair<Int, Int> {
        val first = games.mapTo(HashSet()) { it.path }
        var gone = 0; var left = 0
        for ((n, f) in files.withIndex()) {
            if (stop && f.path in first) break
            state.value = Work(TITLE, "${number(n)} of ${plural(files.size, "file")} · ${f.name}", n / files.size.toFloat())
            if (f.delete() || !f.exists()) gone++ else left++
        }
        return gone to left
    }
}
fun showDeleting(a: MainActivity) { a.nav.ask = Progress(Deletion.TITLE, Icons.Default.Delete, Deletion.state) { Deletion.stop = true } }

/** Lists what goes, and only then deletes. Saves, history and artwork stay. */
fun delete(a: MainActivity, going: List<Game>) {
    val app = a.app
    if (app.converter.state.value != null) { app.store.say("Wait until the conversion is finished."); return }
    if (Deletion.state.value != null) { showDeleting(a); return }
    val what = going.singleOrNull()?.title ?: plural(going.size, "game")
    Deletion.stop = false
    // Playlists and disc sheets are read for this, which takes a moment for hundreds of games.
    if (going.size > 50) { Deletion.state.value = Work(Deletion.TITLE, "Checking which files belong to $what", 0f); showDeleting(a) }
    app.store.scope.launch {
        val files = Discs.files(going, app.store.library.value.games)
        val old = going.any { g -> g.file.extension.equals("chd", true) && Chd.SOURCES.any { File(g.file.parentFile, "${g.stem}.$it").isFile } }
        val bytes = files.sumOf { it.length() }
        if (Deletion.stop) { Deletion.state.value = null; return@launch }
        a.ui {
            if (files.isEmpty()) a.nav.ask = Choose("Nothing to delete", "The files of $what aren't there any more, or another game uses them.", Icons.Default.Warning, listOf(Item("OK") {}))
            else a.nav.ask = Choose("Delete $what?", "This deletes ${plural(files.size, "file")}, ${size(bytes)}. It can't be undone. Your saves stay." + (if (old) " Files that were converted stay too, and show up again." else "") + "\n" + files.take(8).joinToString("\n") { it.name } + if (files.size > 8) "\nand ${files.size - 8} more" else "", Icons.Default.Warning,
                listOf(Item("Cancel") {}, Item(if (files.size == 1) "Delete" else "Delete ${files.size} files") {
                    a.nav.picking = null
                    Deletion.stop = false
                    Deletion.state.value = Work(Deletion.TITLE, "0 of ${plural(files.size, "file")}", 0f)
                    // A few files are gone before anyone could read it.
                    if (files.size > 10) showDeleting(a)
                    app.store.scope.launch {
                        val (gone, left) = try { Deletion.run(files, going) } finally { Deletion.state.value = null }
                        app.store.say(if (left > 0) "${plural(left, "file")} couldn't be deleted." else if (gone < files.size) "Stopped. ${number(gone)} of ${plural(files.size, "file")} deleted" else "$what deleted")
                        a.ui { a.nav.pages.removeAll { p -> p is GamePage && going.any { it.id == p.game.id } } }
                        app.store.rescan()
                    }
                }))
            // Only now, or the end of the check would close the question.
            Deletion.state.value = null
        }
    }
}

fun byTag(a: MainActivity, systems: Set<String> = emptySet()) { a.nav.tags = TagRule(systems = systems); a.nav.open(ListPage("tags")) }

// ---- Bulk select ----

fun togglePick(nav: Nav, p: Page, e: Entry) { nav.picked(p)?.let { nav.pick(p, if (e.id in it) it - e.id else it + e.id) } }

/** The buttons of a list while bulk select is on, and X, which turns it on; false for those that do what they always do. */
fun picking(a: MainActivity, p: Page, list: List<Entry>, at: Entry?, b: Pad): Boolean {
    val on = a.nav.picked(p)
    if (on == null) { if (b != Pad.X || at == null) return false; a.nav.pick(p, setOf(at.id)); return true }
    when (b) {
        Pad.X, Pad.A -> at?.let { togglePick(a.nav, p, it) }
        Pad.Y -> a.nav.pick(p, if (list.all { it.id in on }) emptySet() else list.mapTo(HashSet()) { it.id })
        Pad.START -> pickedMenu(a, p, list)
        Pad.B -> a.nav.picking = null
        else -> return false
    }
    return true
}

fun pickedMenu(a: MainActivity, p: Page, list: List<Entry>) {
    val app = a.app
    val ids = a.nav.picked(p) ?: return
    val all = list.filter { it.id in ids }
    if (all.isEmpty()) { app.store.say("Nothing is selected. Press X on a game to select it."); return }
    val games = all.filterIsInstance<Game>(); val apps = all.filterIsInstance<AndroidApp>()
    val lib = app.store.library.value.games
    // One disc is enough to mean the whole game.
    val sets = games.filter(Discs::canList).groupBy { it.system to Discs.base(it.stem).lowercase() }.values.map { Discs.of(it.first(), lib) }.filter { it.size > 1 }
    val stats = app.store.stats.value
    fun mark(on: Boolean) = app.store.change { s -> val now = System.currentTimeMillis(); all.filter { s.fav(it.id) != on }.fold(s) { x, e -> x.toggleFav(e.id, now) } }
    a.nav.ask = Choose("${number(all.size)} selected", "", Icons.Default.Checklist, items = listOfNotNull(
        if (all.any { !stats.fav(it.id) }) Item("Add to favorites") { mark(true) } else Item("Remove from favorites") { mark(false) },
        if (games.isEmpty()) null else if (sets.isEmpty()) Item("Make playlists", "No selected game has several discs without a playlist") { app.store.say("Nothing to do: no selected game has several discs without a playlist.") }
        else Item("Make playlists", "${plural(sets.size, "game")} on several discs: one entry each, and the discs are hidden") { makePlaylists(a, sets) },
        if (games.isEmpty()) null else Item("Convert to CHD", "Every selected .cue, .iso and .bin") { convert(a, games, plural(games.size, "selected game")) },
        head("Artwork"),
        Item("Scrape missing artwork") { scrape(a, all.filter(app.art::lacks), ArtStore.Only.MISSING) },
        Item("Scrape artwork again") { again(a, all) },
        head("File"),
        if (games.isEmpty()) null else Item("Delete ${plural(games.size, "game")}", "Playlists go with all their discs") { delete(a, games) },
        if (apps.isEmpty()) null else Item("Uninstall ${plural(apps.size, "app")}", "Android asks you to confirm each one") { a.nav.picking = null; a.uninstall(apps) },
        head("Select"),
        Item("Clear the selection") { a.nav.pick(p, emptySet()) },
        Item("Stop selecting") { a.nav.picking = null },
    ))
}

// ---- CHD ----

fun convert(a: MainActivity, games: List<Game>, title: String) {
    val c = a.app.converter
    if (c.state.value != null) { showConverting(a); return }
    a.app.store.scope.launch {
        val (broken, list) = c.sources(games).partition { (_, f) -> c.missing(f).isNotEmpty() }
        val bytes = list.sumOf { (_, f) -> c.files(f).sumOf { it.length() } }
        val lost = if (broken.isEmpty()) "" else "\n${plural(broken.size, "game")} can't be converted, because the file with the game itself is missing. Only the small .cue is there:\n" +
            broken.take(5).joinToString("\n") { (_, f) -> "“${f.name}” needs “${c.missing(f).first()}”" } + if (broken.size > 5) "\nand ${broken.size - 5} more" else ""
        a.ui {
            if (list.isEmpty()) a.nav.ask = Choose("Nothing to convert", if (broken.isEmpty()) "No .cue, .iso or .bin in “$title” is left to convert." else lost.trim(), Icons.Default.Compress, listOf(Item("OK") {}))
            else a.nav.ask = Choose("Convert to CHD?", "$title · ${plural(list.size, "disc")}, ${size(bytes)}\nThe game stays the same but takes less space. This can take several minutes per disc. Your original files are kept until you decide.$lost", Icons.Default.Compress,
                listOf(Item("Convert") { c.start(list.map { it.first }.distinctBy { it.id }); showConverting(a) }, Item("Cancel") {}))
        }
    }
}

// ---- Achievements for offline ----

/** New games get their lists by themselves; this is for all at once. */
fun getLists(a: MainActivity, games: List<Game>) {
    val ra = a.app.ra
    if (ra.work.value != null) return showLists(a)
    if (!ra.signedIn || !ra.plays) {
        a.nav.ask = Choose("Sign in first", if (ra.signedIn) "Turn on “Earn achievements in games” in the RetroAchievements settings. It asks for your password once." else "Simu needs your RetroAchievements account for this: “Sign in”, and then “Earn achievements in games”.", Icons.Default.EmojiEvents, listOf(Item("RetroAchievements settings") { a.nav.open(ListPage("ra")) }, Item("Cancel") {}))
        return
    }
    // Pictures are many small files: with all of a collection's, RetroAchievements would have to send thousands.
    fun go() { ra.download(games, again = games.size == 1, pictures = games.size <= 20) { a.app.store.say(it) }; showLists(a) }
    if (games.size <= 20) go() else a.nav.ask = Choose("Download achievement lists?", "${plural(games.size, "game")}, one list per second to go easy on RetroAchievements: a large collection takes a while. You can use Simu meanwhile, stop, and go on later.", Icons.Default.EmojiEvents, listOf(Item("Download") { go() }, Item("Cancel") {}))
}

// ---- PSP saves ----

/** Copies what the PPSSPP app has saved. first: the game that waits for it; then only something worth telling is told. */
fun bringSaves(a: MainActivity, from: List<File>?, first: Game?, then: () -> Unit) {
    val psp = a.app.psp
    val store = a.app.store
    val wait = Progress(PspSaves.TITLE, Icons.Default.Save, psp.work) { psp.stop() }
    psp.bring(from) { m, why -> a.ui {
        if (a.nav.ask === wait) a.nav.ask = null
        val go = if (first != null) Item("Play ${first.title}") { then() } else Item("OK") {}
        when {
            why != null -> a.nav.ask = Choose("Your PSP saves weren't copied", why, Icons.Default.Warning, if (first != null) listOf(Item("Cancel") {}, Item("Play without them") { then() }) else listOf(go))
            m == null -> if (first != null) then() else a.nav.ask = Choose("No saves found", "Simu found no folder with SAVEDATA or PPSSPP_STATE in it. PPSSPP shows where its memory stick is under Settings › System.", Icons.Default.Search, listOf(Item("Choose the folder") { a.nav.open(FolderPage("") { bringSaves(a, listOf(File(it)), null) {} }) }, Item("Cancel") {}))
            else -> {
                store.settings[PspSaves.DONE] = "1"
                if (m.saves + m.states.size == 0 && m.problems.isEmpty()) { if (first != null) then() else store.say(if (m.kept > 0) "Nothing to copy: the saves in Simu are newer." else "Nothing new to copy.") }
                else a.nav.ask = Choose("Your PSP saves are here", listOfNotNull(
                    "${plural(m.saves, "save")} and ${plural(m.states.size, "save state")} from the PPSSPP app are in Simu now. The originals stay where they are.",
                    m.states.groupBy({ it.first.title }, { it.second }).entries.joinToString("\n") { (t, s) -> "$t: state ${if (s.size == 1) "slot" else "slots"} ${s.sorted().joinToString(", ")}" }.ifEmpty { null },
                    if (m.states.isEmpty()) null else "To load one, open the menu in the game, choose the state slot and then Load State.",
                    if (m.kept > 0) "${plural(m.kept, "save")} in Simu ${if (m.kept == 1) "is" else "are"} newer and ${if (m.kept == 1) "was" else "were"} kept." else null,
                    if (m.replaced > 0) "${plural(m.replaced, "older file")} of RetroArch went to RetroArch/simu-backup." else null,
                    m.problems.distinct().take(4).joinToString("\n").ifEmpty { null },
                ).joinToString("\n"), Icons.Default.Save, listOf(go))
            }
        }
    } }
    if (psp.work.value != null) a.nav.ask = wait
}

fun showLists(a: MainActivity) { a.nav.ask = Progress("Achievements for offline", Icons.Default.EmojiEvents, a.app.ra.work) { a.app.ra.stop() } }
fun showConverting(a: MainActivity) { a.nav.ask = Progress("Convert to CHD", Icons.Default.Compress, a.app.converter.state) { a.app.converter.cancel() } }

/** The question at the end of a conversion. */
fun converted(a: MainActivity, c: Converted): Choose {
    val text = listOfNotNull(
        if (c.count > 0) "${plural(c.count, "disc")} converted and checked. " + (if (c.saved > 0) "The new ${if (c.count == 1) "file is" else "files are"} ${size(c.saved)} smaller." else "") else if (c.stopped) "Stopped. Nothing was changed." else null,
        c.problems.takeIf { it.isNotEmpty() }?.joinToString("\n"),
        if (c.files.isNotEmpty()) "Your originals are still there, hidden from the list. Delete them?" else null,
    ).joinToString("\n")
    return Choose(if (c.count > 0) "Conversion finished" else if (c.stopped) "Conversion stopped" else "Couldn't convert", text, if (c.count > 0) Icons.Default.CheckCircle else Icons.Default.Warning,
        if (c.files.isEmpty()) listOf(Item("OK") {}) else listOf(Item("Keep the originals") {}, Item("Delete the originals", "Frees ${size(c.files.sumOf { it.length() })}. This can't be undone") { a.app.converter.deleteOriginals(c) }))
}
