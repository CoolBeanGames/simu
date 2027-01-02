package com.simu.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// ---- The button ----

/** The buttons that take a screenshot in a game, held together: RetroPad's numbers. simu.c listens for them. */
object ShotButtons {
    const val KEY = "shot.buttons"
    private const val SELECT = 2; private const val START = 3
    /** Select and the right shoulder. */
    val NORMAL = setOf(SELECT, 11)
    fun of(s: String): Set<Int> = if (s.isEmpty()) NORMAL else s.split('+').mapNotNull(String::toIntOrNull).toSet()
    fun mask(s: String) = of(s).fold(0) { m, i -> m or (1 shl i) }
    fun text(b: Set<Int>) = if (b.isEmpty()) "off" else b.sorted().joinToString("+")
    fun names(b: Set<Int>, pad: List<String>) = if (b.isEmpty()) "Off" else b.sortedBy { if (it == SELECT || it == START) 0 else 1 }.joinToString(" + ") { pad[it] }
    /** Why these can't be it, or null. */
    fun problem(b: Set<Int>) = when {
        b.any { it >= RetroPad.STICKS } -> "A stick can't take screenshots. Choose a button."
        b == setOf(SELECT) -> "Select held down opens the save states. Use it together with another button."
        b == setOf(SELECT, START) -> "Select and Start together open the menu. Choose another pair."
        else -> null
    }
}

fun shotItem(a: MainActivity, now: String) = Item("Screenshot button", "In games. The pictures are in Screenshots on the home tab", ShotButtons.names(ShotButtons.of(now), a.pad.value.names)) { chooseShotButtons(a) }

fun chooseShotButtons(a: MainActivity) = chooseButtons(a, false)
/** rec: those for videos. */
fun chooseButtons(a: MainActivity, rec: Boolean) {
    a.lookAtPad()
    val store = a.app.store
    val normal = if (rec) RecButtons.NORMAL else ShotButtons.NORMAL
    val what = if (rec) "videos" else "screenshots"
    fun set(b: Set<Int>) {
        ShotButtons.problem(b)?.let { return store.say(it) }
        if (RecButtons.clash(b, if (rec) ShotButtons.of(store.settings[ShotButtons.KEY]) else RecButtons.of(store.settings))) return store.say(if (rec) "These take screenshots already. Choose others." else "These record videos already. Choose others.")
        // The normal video buttons depend on those for screenshots: what they are now stays.
        if (!rec && store.settings[RecButtons.KEY].isEmpty()) store.settings[RecButtons.KEY] = ShotButtons.text(RecButtons.of(store.settings))
        store.settings[if (rec) RecButtons.KEY else ShotButtons.KEY] = ShotButtons.text(b)
        store.say(if (b.isEmpty()) "No button ${if (rec) "records" else "takes"} $what now." else "${ShotButtons.names(b, a.pad.value.names)} ${if (rec) "records" else "takes"} $what, from the next game you start.")
    }
    fun press(title: String, then: (Int) -> Unit) { if (PadMap.connected()) a.nav.ask = Press(title, "On your gamepad.", heard = then) else store.say("Connect a gamepad first.") }
    a.nav.ask = Choose(if (rec) "Video button" else "Screenshot button", "The game hears these buttons too, so choose some it doesn't need.", Icons.Default.PhotoCamera, listOf(
        Item("Two buttons together", "Hold the first and press the second") { press("Press the first button") { x -> press("Now the second one") { y -> set(setOf(x, y)) } } },
        Item("One button") { press("Press the button") { set(setOf(it)) } },
        Item(ShotButtons.names(normal, a.pad.value.names), "As normal") { set(normal) },
        Item("Off") { set(emptySet()) },
    ))
}

// ---- The folder ----

/** A screenshot. draft: its post, when it waits; then the picture may be the only thing left. */
class Shot(val file: File, val system: String, val title: String, val draft: String? = null) { val at = file.lastModified(); val video get() = file.extension == "mp4"; val picture get() = if (video) RecFile.picture(file) else file }

/** What the person took in games. The pictures lie on the shared storage, in Simu/screenshots, a folder for each console: RetroArch writes them there (RetroFiles.configure). */
class Screenshots(private val store: Store, private val dir: File, private val videos: File, private val gone: (File) -> Unit, private val name: (Game) -> String) {
    private val _all = MutableStateFlow<List<Shot>>(emptyList())
    val all: StateFlow<List<Shot>> = _all
    /** Not on the main thread. */
    fun look() {
        val ends = setOf("png", "jpg", "jpeg")
        _all.value = dir.walkTopDown().maxDepth(3).onEnter { !it.name.startsWith(".") }.filter { it.isFile && it.extension.lowercase() in ends && it.length() > 0 }.map { shot(it, dir) }.toList().plus(
            videos.walkTopDown().maxDepth(3).onEnter { !it.name.startsWith(".") }.filter { it.isFile && it.extension == "mp4" && it.length() > 0 }.onEach(RecFile::thumb).map { shot(it, videos) }).sortedByDescending { it.at }
    }
    private fun shot(f: File, dir: File): Shot {
        val system = f.relativeTo(dir).invariantSeparatorsPath.substringBefore('/', "")
        val stem = f.nameWithoutExtension.replace(DATE, "").replace(CHEEVO, "")
        return Shot(f, system, if (Systems[system] != null) name(Game(system, "", "$stem.x")) else titleOf(stem))
    }
    fun delete(s: Shot): Boolean = (s.file.delete() || !s.file.exists()).also { if (it) { if (s.video) s.picture.delete() else gone(s.file) }; look() }

    companion object {
        /** What RetroArch puts behind the name of the game. */
        private val DATE = Regex("-\\d{6}-\\d{6}$"); private val CHEEVO = Regex("-cheevo-\\d+$")
        fun words(title: String) = "Shared a screen shot from Simu in $title"
    }
}

data object ShotsPage : Page { override val key get() = "shots" }
/** One of them, large. Which one is the page's own selection. */
data object ShotPage : Page { override val key get() = "shot" }

private fun counted(all: List<Shot>) = all.count { it.video }.let { v -> listOfNotNull(if (v < all.size) plural(all.size - v, "picture") else null, if (v > 0) plural(v, "video") else null).joinToString(", ") }

@Composable fun shotsTile(a: MainActivity): Tile {
    val all by a.app.shots.all.collectAsStateWithLifecycle()
    val settings by a.app.store.settings.all.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { a.app.shots.look() } }
    val buttons = ShotButtons.of(settings[ShotButtons.KEY].orEmpty())
    val how = if (buttons.isEmpty()) "Take one from the menu in a game" else "Press ${ShotButtons.names(buttons, a.pad.value.names)} in a game"
    return Tile("Screenshots", if (all.isEmpty()) how else counted(all), Color(0xFF16697A), Icons.Default.PhotoCamera, all.firstOrNull()?.picture, more = if (all.isEmpty()) "" else "Newest: ${all[0].title}") { a.nav.open(ShotsPage) }
}

/** The screenshots, and the posts that wait although their screenshot was deleted. */
@Composable private fun shots(a: MainActivity): List<Shot> {
    val all by a.app.shots.all.collectAsStateWithLifecycle()
    val kept by a.app.pictures.state.collectAsStateWithLifecycle()
    return remember(all, kept) {
        val there = all.map { it.file.path }.toSet()
        kept.drafts.values.filter { it.own.chosen && it.source !in there }.map { Shot(a.app.pictures.file(it), "", it.own.title, it.own.id) } + all.map { s -> kept.drafts.values.firstOrNull { it.source == s.file.path }?.let { Shot(s.file, s.system, s.title, it.own.id) } ?: s }
    }
}
private fun status(k: Kept, s: Shot) = s.draft?.let { k.drafts[it] }?.let { if (it.stop.isEmpty()) "Waiting to be posted" else "Not posted" } ?: if (s.file.path in k.posted) "Posted" else ""

@Composable fun ShotsView(a: MainActivity, p: Page) {
    val app = a.app
    val look = LocalLook.current
    val large = p is ShotPage
    val sel = a.nav.spot(ShotsPage.key)
    LaunchedEffect(Unit) { a.lookAtPad(); withContext(Dispatchers.IO) { app.shots.look(); app.pictures.look(); if (app.posts.signedIn) app.pictures.ask() } }
    val all = shots(a)
    val kept by app.pictures.state.collectAsStateWithLifecycle()
    val settings by app.store.settings.all.collectAsStateWithLifecycle()
    LaunchedEffect(all.size) { if (all.isNotEmpty()) sel.intValue = minOf(sel.intValue, all.lastIndex) else if (large) a.nav.back() }
    val at = all.getOrNull(minOf(sel.intValue, all.lastIndex))
    val open = settings["pictures.open"] != "0"
    OnPad { b ->
        when (b) {
            Pad.LEFT -> sel.intValue = maxOf(0, sel.intValue - 1)
            Pad.RIGHT -> sel.intValue = (sel.intValue + 1).coerceIn(0, maxOf(0, all.lastIndex))
            Pad.L -> sel.intValue = maxOf(0, sel.intValue - 5)
            Pad.R -> sel.intValue = (sel.intValue + 5).coerceIn(0, maxOf(0, all.lastIndex))
            Pad.A -> if (at?.video == true && large) playVideo(a, at) else if (!large && at != null) a.nav.open(ShotPage)
            Pad.X -> at?.let { if (it.video) youtube(a, it) else post(a, it) }
            Pad.START -> if (at != null) shotMenu(a, at) else chooseShotButtons(a)
            Pad.B -> a.nav.back()
            else -> Unit
        }
        true
    }
    Column(Modifier.fillMaxSize()) {
        Title(if (large) at?.title.orEmpty() else "Screenshots", if (at == null) "" else "${sel.intValue + 1} of ${all.size}" + if (open) "" else " · Posting is off: the storage for pictures is full")
        if (at == null) Box(Modifier.weight(1f).fillMaxWidth(), Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                T("No screenshots yet", 20.sp, weight = FontWeight.Light)
                val b = ShotButtons.of(settings[ShotButtons.KEY].orEmpty())
                T((if (b.isEmpty()) "" else "Press ${ShotButtons.names(b, a.pad.value.names)} in a game, or ").plus("open the menu in the game and choose Take Screenshot.").replaceFirstChar { it.uppercase() }, 14.sp, look.dim, lines = 3)
            }
        } else {
            if (!large) T(at.title, 18.sp, weight = FontWeight.Medium)
            T(listOf(Systems[at.system]?.name.orEmpty(), moment(at.at), if (at.video) "Video" else "", status(kept, at)).filter(String::isNotEmpty).joinToString(" · "), 13.sp, look.dim)
            if (large) Picture(at.picture, Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black).testTag("large"), true)
            else Deck(all.size, sel, 16 / 9f, Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp), { a.nav.open(ShotPage) }, { all.getOrNull(it)?.title.orEmpty() }, { all.getOrNull(it)?.let { s -> shotMenu(a, s) } }) { i ->
                all.getOrNull(i)?.let { s -> Glass(Color(0xFF15191A)) {
                    if (s.video) Icon(Icons.Default.Videocam, "Video", Modifier.align(Alignment.TopStart).padding(10.dp).size(26.dp).clip(CircleShape).background(Color.Black.copy(alpha = .6f)).padding(5.dp).zIndex(1f), Color.White)
                    Picture(s.picture, Modifier.matchParentSize().padding(3.dp).clip(RoundedCornerShape(4.dp)))
                    status(kept, s).let { if (it.isNotEmpty()) T(it, 12.sp, Color.White, FontWeight.SemiBold, modifier = Modifier.align(Alignment.TopEnd).padding(10.dp).clip(CircleShape).background(if (it == "Posted") Color(0xFF4F9410) else if (it == "Not posted") Color(0xFFB4541A) else Color(0xFF1F72C4)).padding(horizontal = 10.dp, vertical = 3.dp)) }
                } }
            }
        }
        Hints(*listOfNotNull(if (at != null && !large) Pad.A to "View" else if (at?.video == true) Pad.A to "Play" else null, Pad.B to "Back", if (at != null) Pad.X to if (at.video) "Upload to YouTube" else if (!open) "Posting is off" else if (at.draft != null) "Its post" else "Post" else null, Pad.START to if (at != null) "Options" else "Screenshot button").toTypedArray())
    }
}

private fun shotMenu(a: MainActivity, s: Shot) {
    if (s.video) return videoMenu(a, s)
    a.nav.ask = Choose(s.title, listOf(Systems[s.system]?.name.orEmpty(), moment(s.at)).filter(String::isNotEmpty).joinToString(" · "), Icons.Default.PhotoCamera, listOfNotNull(
        Item(if (s.draft != null) "Its post" else "Post", "To your feed, for everyone to see") { post(a, s) },
        if (s.system.isEmpty() && s.draft != null) null else Item("Delete", "Removes the screenshot from this device") { a.nav.ask = Choose("Delete this screenshot?", "It can't be undone. A post with it stays." + if (a.app.photos.on) " What Google Photos has uploaded stays there too." else "", Icons.Default.Warning, listOf(Item("Cancel") {}, Item("Delete") { a.app.store.scope.launch { if (!a.app.shots.delete(s)) a.app.store.say("The screenshot couldn't be deleted.") } })) },
        head("In games"),
        shotItem(a, a.app.store.settings[ShotButtons.KEY]),
        recItem(a),
        photosItem(a),
    ))
}

/** X on a screenshot: what the post will say, and then it goes. */
private fun post(a: MainActivity, s: Shot) {
    val app = a.app
    if (!app.posts.signedIn) { a.nav.ask = Choose("Sign in first", "Posts go to your feed in Sink. Simu needs your Sink account for that.", Icons.Default.PhotoCamera, listOf(Item("Sign in") { a.nav.open(ListPage("account")) }, Item("Cancel") {})); return }
    s.draft?.let { id -> app.pictures.state.value.drafts[id]?.let { return waiting(a, it) } }
    if (!app.pictures.open) return app.store.say("Pictures can't be added right now: the storage for them is full.")
    confirm(a, s, app.drafts[s.file.path]?.text ?: Screenshots.words(s.title), s.file.path in app.pictures.state.value.posted)
}

private fun confirm(a: MainActivity, s: Shot, words: String, before: Boolean) {
    fun edit() = write(a, s.file.path, words, { confirm(a, s, it, before) }) { confirm(a, s, it, before) }
    a.nav.ask = Choose(if (before) "Post this screenshot again?" else "Post this screenshot?", (if (words.isBlank()) "Without words" else "“$words”") + "\nEveryone can see it, in Simu and every other Sink app.", Icons.Default.PhotoCamera, listOf(
        Item("Post it") { if (words.trim().length > a.app.pictures.room) edit() else send(a, s, words.trim()) },
        Item("Change the text") { edit() },
        Item("Cancel") {},
    ))
}
/** What is typed is kept under this key until the post goes out. */
private fun write(a: MainActivity, key: String, words: String, back: (String) -> Unit = {}, done: (String) -> Unit) {
    a.nav.ask = Words("What should it say?", "Everyone can see it", words, a.app.pictures.room, "Done", keep = { a.app.drafts.keep(key, it) }, back = back, done = done)
}

private fun send(a: MainActivity, s: Shot, words: String) {
    val app = a.app
    app.store.say("Posting your screenshot")
    app.store.scope.launch {
        val b = Small.read(s.file) ?: return@launch app.store.say("This picture couldn't be read.")
        val now = System.currentTimeMillis()
        val own = Own("shot-${now.toString(36)}-${Posts.short(s.file.path)}", Own.PLAY, s.title, Systems[s.system]?.name ?: "Simu", now, words = words, chosen = true)
        app.pictures.add(own, Small.jpeg(b), s.file.path)
        app.drafts.drop(s.file.path)
        app.share().join()
        app.store.say(app.pictures.outcome(own.id))
    }
}

/** A post that hasn't gone out. Its words are never thrown away without the person saying so. */
private fun waiting(a: MainActivity, d: Draft) {
    val app = a.app
    fun again(words: String?) { app.store.scope.launch { app.pictures.again(d.own.id, words); app.share(online = true).join(); app.store.say(app.pictures.outcome(d.own.id)) } }
    a.nav.ask = Choose(if (d.stop.isEmpty()) "Waiting to be posted" else "Not posted", (d.stop.ifEmpty { if (d.offline) "You were offline. It goes out by itself once you're connected." else "It goes out by itself." }) + "\n" + (if (d.own.words.isBlank()) "Without words" else "“${d.own.words}”"), Icons.Default.PhotoCamera, listOf(
        Item("Try now") { again(null) },
        Item("Change the text") { write(a, d.own.id, app.drafts[d.own.id]?.text ?: d.own.words) { app.drafts.drop(d.own.id); again(it) } },
        Item("Don't post it", "Removes the post. The screenshot stays") { app.store.scope.launch { app.pictures.cancel(d.own.id); app.drafts.drop(d.own.id); app.share() } },
    ))
}

/** Over a game for a moment. file: empty when it couldn't be saved. */
@Composable fun BoxScope.ShotNote(file: String, text: String = "") {
    val show = remember(file) { Animatable(0f) }
    LaunchedEffect(file) { show.animateTo(1f, spring(dampingRatio = .8f, stiffness = Spring.StiffnessMedium)) }
    Row(Modifier.align(Alignment.BottomEnd).padding(20.dp).graphicsLayer { alpha = show.value.coerceIn(0f, 1f); translationX = (1 - show.value) * 60 * density }.clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = .78f)).border(2.dp, Color.White.copy(alpha = .6f), RoundedCornerShape(8.dp)).padding(8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        if (file.isNotEmpty()) Picture(File(file), Modifier.size(96.dp, 54.dp).clip(RoundedCornerShape(4.dp))) else Icon(Icons.Default.SportsEsports, null, Modifier.size(28.dp), Color.White)
        T(text.ifEmpty { if (file.isNotEmpty()) "Screenshot saved" else "No screenshot could be taken" }, 14.sp, Color.White, FontWeight.SemiBold, modifier = Modifier.padding(end = 6.dp))
    }
}
