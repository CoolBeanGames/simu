package com.simu.app

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import kotlinx.coroutines.launch
import java.io.File

/** The menus behind Start, a long press or a right click. */

private fun MainActivity.ui(op: () -> Unit) = runOnUiThread(op)

/** Artwork and song: the same for a game file and an Android app. */
private fun artwork(a: MainActivity, e: Entry) = listOfNotNull(
    head("Artwork and music"),
    Item("Scrape artwork", "Cover, logo and square picture, then you pick a screenshot") { scrape(a, listOf(e), ArtStore.Only.ALL) },
    Item("Choose artwork", "Pick a picture yourself, also from this device") { changeArt(a, e) },
    Item(if (a.app.songs.of(e) == null) "Choose a song" else "Change song", "Plays while this game is in front") { a.pickSong(e) },
    if (a.app.songs.of(e) != null) Item("Remove song") { a.app.songs.remove(e) } else null,
    Item("Scrape settings") { a.nav.open(ListPage("art")) },
).toTypedArray()

fun changeArt(a: MainActivity, e: Entry) {
    a.nav.ask = Choose("Artwork of ${e.title}", "", Icons.Default.Image, listOf(Item("Choose all", "Cover, screenshot, logo and square picture, one after another") { Kind.entries.let { a.nav.open(ArtPage(e, it.first(), a.app.art.nameOf(e), it.drop(1))) } }) + Kind.entries.map { k ->
        Item(k.title.replaceFirstChar { it.uppercase() }, when (k) { Kind.BOX -> "In lists"; Kind.SCREEN -> "The background"; Kind.LOGO -> "On the last played panel"; Kind.SQUARE -> "The last played panel, Android games and small pictures" }, if (a.app.art.art(e, k) != null) "✓" else "None") { a.nav.open(ArtPage(e, k, a.app.art.nameOf(e))) }
    })
}

fun gameMenu(a: MainActivity, g: Game) {
    val app = a.app
    val lib = app.store.library.value
    val discs = if (Discs.canList(g)) Discs.of(g, lib.games) else null
    a.nav.ask = Choose(g.title, "", Icons.Default.SportsEsports, items = listOfNotNull(
        Item("Play") { a.play(g) },
        Item("Details", "Achievements, emulator and file") { a.nav.open(GamePage(g)) },
        favorite(a, g),
        discs?.let { d -> if (d.size > 1) Item("Generate playlist", "Puts ${d.size} discs behind one entry and hides them") { makePlaylists(a, listOf(d)) } else Item("Generate playlist", "No other disc of this game was found") },
        if (g.file.extension.equals("m3u", true)) Item("Remove playlist", "Shows the discs one by one again") { removePlaylist(a, g) } else null,
        if (app.converter.sources(listOf(g)).isNotEmpty()) Item("Convert to CHD", "The same game in a smaller file") { convert(a, listOf(g), g.title) } else null,
        *artwork(a, g),
        head("File"),
        if (g.file.extension.equals("m3u", true)) Item("Delete with all discs", "The playlist and every disc in it") { delete(a, g) } else Item("Delete", "Removes the game from this device") { delete(a, g) },
        head("Simu"),
        Item("Search") { search(a.nav) },
    ))
}

/** Marked games of every system, and marked Android apps, in one alphabetical list. An app that was uninstalled keeps its mark. */
fun favorites(games: List<Game>, apps: List<AndroidApp>, s: Stats): List<Entry> = (games + apps).filter { s.fav(it.id) }.sortedBy { it.title.lowercase() }

fun toggleFav(a: MainActivity, e: Entry) = a.app.store.change { it.toggleFav(e.id, System.currentTimeMillis()) }
private fun favorite(a: MainActivity, e: Entry) = Item(if (a.app.store.stats.value.fav(e.id)) "Remove from favorites" else "Add to favorites") { toggleFav(a, e) }

fun open(a: MainActivity, e: Entry) { when (e) { is Game -> a.play(e); is AndroidApp -> a.play(e) } }
fun menu(a: MainActivity, e: Entry) { when (e) { is Game -> gameMenu(a, e); is AndroidApp -> appMenu(a, e) } }

/** For one panel of the games tab: a system, "favorites" or "android". */
fun systemMenu(a: MainActivity, id: String, title: String, all: List<Entry>) {
    val app = a.app
    val system = Systems[id]
    val games = all.filterIsInstance<Game>()
    val sets = playlists(games)
    a.nav.ask = Choose("$title · ${plural(all.size, "game")}", "", Icons.Default.Folder, items = listOfNotNull(
        system?.let { Item("Play with", value = coreName(app.emulators.chosen(it))) { a.nav.open(ListPage("core:${it.id}")) } },
        if (sets.isNotEmpty() || id in DISCS) allPlaylists(a, sets) else null,
        if (system != null && "chd" in system.exts) Item("Convert all to CHD", "Every .cue, .iso and .bin in this folder") { convert(a, games, title) } else null,
        head("Artwork"),
        Item(if (app.art.panel(id) == null) "Choose a picture for this panel" else "Change the picture of this panel", "From the artwork sources, Google or this device") { a.nav.open(ArtPage(Panel(id, title), Kind.SCREEN, title.substringBefore(" /"))) },
        if (app.art.panel(id) != null) Item("Remove the picture of this panel") { app.art.remove(Panel(id, title), Kind.SCREEN) } else null,
        Item("Scrape missing artwork") { scrape(a, all.filter(app.art::lacks), ArtStore.Only.MISSING) },
        Item("Scrape all artwork again") { again(a, all) },
        Item("Scrape settings") { a.nav.open(ListPage("art")) },
        head("Simu"),
        Item("Search") { search(a.nav) },
    ))
}

/** Where nothing in particular is selected. */
fun simuMenu(a: MainActivity) {
    val app = a.app
    val games = app.store.library.value.games
    a.nav.ask = Choose("Simu · ${plural(games.size, "game")}", "", Icons.Default.Tune, items = listOfNotNull(
        Item("Search") { search(a.nav) },
        Item("Look for new games") { app.store.rescan { app.art.fetchMissing() } },
        allPlaylists(a, playlists(games)),
        head("Artwork for every game"),
        Item("Scrape missing artwork") { scrape(a, app.art.everything().filter(app.art::lacks), ArtStore.Only.MISSING) },
        Item("Scrape all artwork again") { again(a, app.art.everything()) },
        Item("Scrape settings") { a.nav.open(ListPage("art")) },
    ))
}

fun appMenu(a: MainActivity, x: AndroidApp) {
    a.nav.ask = Choose(x.label, "", Icons.Default.Android, items = listOf(Item("Open") { a.play(x) }, favorite(a, x), Item("App info") { a.app.emulators.openInfo(a, x.pkg) }, *artwork(a, x), Item("Uninstall", "Android asks you to confirm") { a.uninstall(x) }, head("Simu"), Item("Search your games") { search(a.nav) }))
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
private val DISCS = setOf("psx", "ps2", "dreamcast")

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

/** Lists what goes, and only then deletes. Saves, history and artwork stay. */
private fun delete(a: MainActivity, g: Game) {
    val app = a.app
    if (app.converter.state.value != null) { app.store.say("Wait until the conversion is finished."); return }
    app.store.scope.launch {
        val files = Discs.files(g, app.store.library.value.games)
        val old = if (g.file.extension.equals("chd", true)) Chd.SOURCES.any { File(g.file.parentFile, "${g.stem}.$it").isFile } else false
        a.ui {
            if (files.isEmpty()) a.nav.ask = Choose("Nothing to delete", "The files of ${g.title} aren't there any more, or another game uses them.", Icons.Default.Warning, listOf(Item("OK") {}))
            else a.nav.ask = Choose("Delete ${g.title}?", "This deletes ${plural(files.size, "file")}, ${size(files.sumOf { it.length() })}. It can't be undone. Your saves stay." + (if (old) " The files it was converted from stay too, and show up again." else "") + "\n" + files.take(8).joinToString("\n") { it.name } + if (files.size > 8) "\nand ${files.size - 8} more" else "", Icons.Default.Warning,
                listOf(Item("Cancel") {}, Item(if (files.size == 1) "Delete" else "Delete ${files.size} files") {
                    app.store.scope.launch {
                        val left = files.count { !it.delete() && it.exists() }
                        app.store.say(if (left == 0) "${g.title} deleted" else "${plural(left, "file")} couldn't be deleted.")
                        a.ui { a.nav.pages.removeAll { it is GamePage && it.game.id == g.id } }
                        app.store.rescan()
                    }
                }))
        }
    }
}

// ---- CHD ----

fun convert(a: MainActivity, games: List<Game>, title: String) {
    val c = a.app.converter
    if (c.state.value != null) { showConverting(a); return }
    a.app.store.scope.launch {
        val list = c.sources(games)
        val bytes = list.sumOf { (_, f) -> c.files(f).sumOf { it.length() } }
        a.ui {
            if (list.isEmpty()) a.nav.ask = Choose("Nothing to convert", "No .cue, .iso or .bin in “$title” is left to convert.", Icons.Default.Compress, listOf(Item("OK") {}))
            else a.nav.ask = Choose("Convert to CHD?", "$title · ${plural(list.size, "disc")}, ${size(bytes)}\nThe game stays the same but takes less space. This can take several minutes per disc. Your original files are kept until you decide.", Icons.Default.Compress,
                listOf(Item("Convert") { c.start(games); showConverting(a) }, Item("Cancel") {}))
        }
    }
}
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
