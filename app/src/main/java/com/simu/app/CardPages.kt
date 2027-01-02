package com.simu.app

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private fun amount(n: Long) = if (n >= 10 shl 20) "${n shr 20} MB" else if (n >= 1 shl 20) "%.1f MB".format(n / 1048576.0) else "${(n + 1023) / 1024} KB"
private fun what(c: CardContent) = when { c.problem != null && c.saves.isEmpty() -> "Can't be read"; c.blank -> "Empty, not formatted yet"; else -> "${if (c.saves.isEmpty()) "Empty" else plural(c.saves.size, "save")} · ${amount(c.free)} free" }
private fun names(c: CardContent) = c.saves.take(4).joinToString(", ") { it.title } + if (c.saves.size > 4) " and ${c.saves.size - 4} more" else ""

/** Work with files, not on the page's thread. why: what went wrong, or null. */
private fun MainActivity.work(op: () -> String?) { app.store.scope.launch { runCatching(op).getOrElse { it.message ?: "That didn't work." }?.let { why -> ui { nav.ask = Choose("That didn't work", why, Icons.Default.Warning, listOf(Item("OK") {})) } } } }

/** All cards of both consoles. */
@Composable fun CardsView(a: MainActivity, p: ListPage) {
    val app = a.app
    val cards = app.cards
    val v by cards.version.collectAsStateWithLifecycle()
    val settings by app.store.settings.all.collectAsStateWithLifecycle()
    val backup by app.cardBackup.state.collectAsStateWithLifecycle()
    val there by produceState<Map<String, List<Card>>?>(null, v) { value = withContext(Dispatchers.IO) { Cards.SYSTEMS.associateWith(cards::all) } }
    val slots = remember(v, settings) { Cards.SYSTEMS.associateWith { s -> (1..2).map { cards.slot(s, it) } } }
    fun slotItem(s: String, n: Int): Item {
        val f = slots.getValue(s)[n - 1]
        val card = there?.get(s)?.firstOrNull { it.file == f }
        val none = if (s == "ps2") "Empty" else if (n == 1) "Each game's own card" else "Empty"
        return Item("Slot $n", when {
            !cards.ready(s) -> "ARMSX2 makes two cards at its first start. After that you can change them here"
            f == null -> if (s == "psx" && n == 1) "Every game saves on a card of its own. Select to put in one for all games" else "Select to put in a card"
            card == null && there != null -> if (s == "ps2") "ARMSX2 makes this card when a game starts" else "This card isn't there any more"
            else -> card?.let { what(it.content) }.orEmpty()
        }, f?.nameWithoutExtension ?: if (cards.ready(s)) none else "") { if (cards.ready(s)) choose(a, s, n, there?.get(s).orEmpty(), f) }
    }
    Listing(a, p, "Memory cards", "PlayStation 1 and 2 games in Simu", buildList {
        add(backupItem(a, backup))
        for (s in Cards.SYSTEMS) {
            add(head(Systems[s]!!.name))
            add(slotItem(s, 1)); add(slotItem(s, 2))
            there?.get(s).orEmpty().forEach { c ->
                val at = slots.getValue(s).indexOf(c.file) + 1
                val lrps2 = s == "ps2" && c.file.parentFile != cards.memcards
                add(Item(c.title, listOf(names(c.content), if (c.game != null) "The card of this game, made by ${c.file.parentFile!!.name}" else if (lrps2) "LRPS2's own card" else "").filter(String::isNotEmpty).joinToString("\n").ifEmpty { c.content.problem ?: "No saves on it" }, if (at > 0) "In slot $at" else what(c.content), image = c.content.saves.firstNotNullOfOrNull { it.icon }) { a.nav.open(ListPage("card:$s:${c.file.path}")) })
            }
            if (there == null) add(Item("Looking at the cards"))
            add(Item("Make a card", if (s == "psx") "128 KB, 15 blocks" else "8 MB. The first game you save with asks to format it: say yes") { a.nav.ask = Type("Name of the card", start = "My card") { name -> a.work { cards.make(s, name).exceptionOrNull()?.let { it.message ?: "The card couldn't be made." } } } })
        }
        add(head("Good to know"))
        add(Item("Older copies", "Simu copies a card before a game and after it when it changed, and keeps the last ${Cards.COPIES}. Loading a save state can also put back the card as it was then. Open a card to get an older copy back"))
        add(Item("NetherSX2's cards", "They are in its own folder, which Android closes to other apps. NetherSX2 can bring in and send out cards itself, under its memory card settings"))
    })
}

private fun choose(a: MainActivity, s: String, n: Int, all: List<Card>, now: File?) {
    val cards = a.app.cards
    val fits = all.filter { it.file != now && it.content.let { c -> c.good || c.saves.isNotEmpty() } && (s == "psx" || it.file.parentFile == cards.memcards) }
    a.nav.ask = Choose("${Systems[s]!!.name}, slot $n", if (s == "psx" && n == 1) "With a card in slot 1, all PS1 games save on it. Their own cards stay as they are, and count again when you take it out." else if (s == "ps2") "For ARMSX2, from the next start on." else "For games played with swanstation or pcsx rearmed.", Icons.Default.SdCard,
        listOfNotNull(if (now != null) Item(if (s == "psx" && n == 1) "Take it out: each game's own card" else "Take the card out", "“${now.nameWithoutExtension}” stays in the list") { a.work { cards.insert(s, n, null) } } else null) +
            fits.map { c -> Item(c.title, names(c.content).ifEmpty { what(c.content) }) { a.work { cards.insert(s, n, c.file) } } } +
            listOfNotNull(if (fits.isEmpty()) Item("No other cards", "Make one first") {} else null, Item("Cancel") {}))
}

/** One card: what is on it, and what can be done with it. */
@Composable fun CardView(a: MainActivity, p: ListPage) {
    val app = a.app
    val cards = app.cards
    val (s, path) = p.id.removePrefix("card:").split(':', limit = 2)
    val f = File(path)
    val v by cards.version.collectAsStateWithLifecycle()
    val settings by app.store.settings.all.collectAsStateWithLifecycle()
    val card by produceState<Card?>(null, v) { value = withContext(Dispatchers.IO) { if (f.exists()) cards.card(s, f) else null } }
    val copies by produceState(emptyList<CardCopy>(), v) { value = withContext(Dispatchers.IO) { cards.copies(s, f) } }
    val at = remember(v, settings) { (1..2).firstOrNull { cards.slot(s, it) == f } }
    val c = card
    val own = s == "psx" || f.parentFile == cards.memcards
    Listing(a, p, c?.title ?: f.nameWithoutExtension, c?.let { what(it.content) + if (at != null) " · in slot $at" else "" }.orEmpty(), if (c == null) listOf(Item("Looking at the card")) else buildList {
        c.content.problem?.let { add(Item(it, "An older copy may be whole. See below", "!")) }
        c.content.saves.forEach { x -> add(Item(x.title, listOf(x.code.takeIf { it != x.title }.orEmpty(), if (x.at > 0) moment(x.at) else "").filter(String::isNotEmpty).joinToString(" · "), amount(x.size) + if (s == "psx") " · ${plural((x.size / 8192).toInt(), "block")}" else "", image = x.icon)) }
        if (c.content.saves.isEmpty() && c.content.good) add(Item("No saves", if (c.content.blank) "A game formats it when it first saves" else ""))
        add(head("This card"))
        if (at != null) add(Item("Take it out of slot $at", "It stays in the list") { a.work { cards.insert(s, at, null) } })
        else if (own && cards.ready(s)) for (n in 1..2) add(Item("Put in slot $n", if (s == "psx") (if (n == 1) "All PS1 games then save on it" else "For swanstation and pcsx rearmed") else "For ARMSX2") { a.work { cards.insert(s, n, f) } })
        add(Item("Make a copy", if (c.game != null) "As a card for all games. The one of this game stays" else if (!own) "For ARMSX2. This one stays" else "The same saves on a new card") { a.nav.ask = Type("Name of the copy", start = c.title + if (c.game == null) " copy" else "") { name -> a.work { cards.copy(c, name).exceptionOrNull()?.let { it.message ?: "It couldn't be copied." } } } })
        add(Item("Older copies", copies.firstOrNull()?.let { "The newest is how the card was on ${moment(it.at)}" } ?: "None yet. The first is made with the next game", "${copies.size}") { if (copies.isNotEmpty()) older(a, c, copies) })
        add(Item("Delete", "Asks first") {
            a.nav.ask = if (at != null) Choose("It's in slot $at", "Take the card out of its slot first.", Icons.Default.Warning, listOf(Item("OK") {})) else
                Choose("Delete “${c.title}”?", (if (c.content.saves.isEmpty()) "There are no saves on it." else "On it: ${names(c.content)}.") + (if (c.game != null) " It is the card of this game: the game starts without saves." else "") + "\nA last copy stays in ${cards.older.path}.", Icons.Default.Warning,
                    listOf(Item("Cancel") {}, Item("Delete the card") { a.work { cards.delete(c).also { why -> if (why == null) a.ui { a.nav.back() } } } }))
        })
        add(Item("File", "${f.path}\nChanged ${moment(c.at)}"))
    })
}

private fun older(a: MainActivity, c: Card, all: List<CardCopy>) {
    a.nav.ask = Choose("Older copies", "An older copy comes back as a card of its own. This card stays as it is.", Icons.Default.SaveAs, all.map { x -> Item(moment(x.at)) { a.work { a.app.cards.restore(c.system, c.title, x).fold({ f -> a.app.store.say("It's in the list as “${f.nameWithoutExtension}”."); null }, { it.message ?: "It couldn't be read." }) } } } + Item("Cancel") {})
}

private fun backupItem(a: MainActivity, s: CardBackup.State): Item {
    val b = a.app.cardBackup
    val last = if (b.at > 0) "Written to “${b.name}” ${moment(b.at)}" else ""
    if (a.app.backups.saves.on) return Item("Backup", "Your cards are in the backup of all saves", "On") { a.nav.open(ListPage("backup")) }
    if (!b.on) return Item("Backup", "Your cards and the saves of all other games, for example in your Google Drive", "Off") { a.nav.open(ListPage("backup")) }
    return Item("Backup", if (!b.on) "Off. All cards in one file, for example in your Google Drive" else if (s.busy) "Writing" else s.problem?.let { "$it${if (last.isEmpty()) "" else "\nBefore: $last"}" } ?: last, if (!b.on) "" else if (s.problem != null) "!" else if (s.busy) "…" else "On") { backup(a) }
}

private fun backup(a: MainActivity) {
    val b = a.app.cardBackup
    val how = "Android asks where to put the file. Choose Google Drive there once and save. From then on Simu writes your cards and their older copies into it after every game."
    a.nav.ask = Choose("Backup of your memory cards", if (!b.on) how else "“${b.name}”" + (if (b.at > 0) ", written and checked ${moment(b.at)}." else ", not written yet.") + if (b.drive) " Google Drive sends it on when you are online. Simu can't see when that is done: the Drive app shows it." else " This file isn't in Google Drive, so it's only as safe as the place it's in.", Icons.Default.SaveAs, listOfNotNull(
        if (b.on) Item("Write it now") { a.app.store.scope.launch { b.run(always = true) } } else null,
        Item(if (b.on) "Choose another place" else "Choose the place", if (b.on) "The file of before stays where it is" else "") { a.makeBackup() },
        Item("Bring cards back from a backup", "They come in beside the cards you have. Nothing is replaced") { a.pickFile { _, open ->
            val n = runCatching { b.bring(open()) }
            a.ui { a.nav.ask = Choose("Backup", n.fold({ when (it) { null -> "This file isn't a backup of Simu's memory cards."; 0 -> "Every card in it is here already."; else -> "${plural(it, "card")} came back." } }, { it.message ?: "The file couldn't be read." }), Icons.Default.SaveAs, listOf(Item("OK") {})) }
        } },
        if (b.on) Item("Turn off", "The file stays where it is") { b.forget() } else null,
        Item("Cancel") {},
    ))
}
