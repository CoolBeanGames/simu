package com.simu.app

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import kotlinx.coroutines.launch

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
    a.nav.ask = Choose("Artwork of ${e.title}", "", Icons.Default.Image, Kind.entries.map { k ->
        Item(k.title.replaceFirstChar { it.uppercase() }, when (k) { Kind.BOX -> "In lists"; Kind.SCREEN -> "The background, and the last played panel"; Kind.LOGO -> "On the last played panel"; Kind.SQUARE -> "For Android games and small pictures" }, if (a.app.art.art(e, k) != null) "✓" else "None") { a.nav.open(ArtPage(e, k, a.app.art.nameOf(e))) }
    })
}

fun gameMenu(a: MainActivity, g: Game) {
    val app = a.app
    val lib = app.store.library.value
    val fav = app.store.stats.value.fav(g.id)
    val discs = if (Discs.canList(g)) Discs.of(g, lib.games) else null
    a.nav.ask = Choose(g.title, "", Icons.Default.SportsEsports, items = listOfNotNull(
        Item("Play") { a.play(g) },
        Item("Details", "Achievements, emulator and file") { a.nav.open(GamePage(g)) },
        Item(if (fav) "Remove from favorites" else "Add to favorites") { app.store.change { it.toggleFav(g.id, System.currentTimeMillis()) } },
        discs?.let { d -> if (d.size > 1) Item("Generate playlist", "Puts ${d.size} discs behind one entry and hides them") { makePlaylists(a, listOf(d)) } else Item("Generate playlist", "No other disc of this game was found") },
        if (g.file.extension.equals("m3u", true)) Item("Remove playlist", "Shows the discs one by one again") { removePlaylist(a, g) } else null,
        if (app.converter.sources(listOf(g)).isNotEmpty()) Item("Convert to CHD", "The same game in a smaller file") { convert(a, listOf(g), g.title) } else null,
        *artwork(a, g),
        head("Simu"),
        Item("Search") { search(a.nav) },
    ))
}

/** For one panel of the games tab: a system, "favorites" or "android". */
fun systemMenu(a: MainActivity, id: String, title: String, all: List<Entry>) {
    val app = a.app
    val system = Systems[id]
    val games = all.filterIsInstance<Game>()
    val sets = playlists(games)
    a.nav.ask = Choose("$title · ${plural(all.size, "game")}", "", Icons.Default.Folder, items = listOfNotNull(
        system?.let { Item("Play with", value = coreName(app.emulators.chosen(it))) { a.nav.open(ListPage("core:${it.id}")) } },
        if (sets.isNotEmpty()) Item("Generate playlists", "${plural(sets.size, "game")} on several discs") { makePlaylists(a, sets) } else null,
        if (system != null && "chd" in system.exts) Item("Convert all to CHD", "Every .cue, .iso and .bin in this folder") { convert(a, games, title) } else null,
        head("Artwork"),
        Item(if (app.art.panel(id) == null) "Choose a picture for this panel" else "Change the picture of this panel", "From this device") { a.pickPicture { app.art.setPanel(id, it) } },
        if (app.art.panel(id) != null) Item("Remove the picture of this panel") { app.art.removePanel(id) } else null,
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
        playlists(games).let { s -> if (s.isNotEmpty()) Item("Generate playlists", "${plural(s.size, "game")} on several discs") { makePlaylists(a, s) } else null },
        head("Artwork for every game"),
        Item("Scrape missing artwork") { scrape(a, app.art.everything().filter(app.art::lacks), ArtStore.Only.MISSING) },
        Item("Scrape all artwork again") { again(a, app.art.everything()) },
        Item("Scrape settings") { a.nav.open(ListPage("art")) },
    ))
}

fun appMenu(a: MainActivity, x: AndroidApp) {
    a.nav.ask = Choose(x.label, "", Icons.Default.Android, items = listOf(Item("Open") { a.play(x) }, Item("App info") { a.app.emulators.openInfo(a, x.pkg) }, *artwork(a, x), head("Simu"), Item("Search your games") { search(a.nav) }))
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

// ---- Playlists ----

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
