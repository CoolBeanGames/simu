package com.simu.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The friends tab, a person's page with their feed, and the search for people. */

private val COLORS = listOf(0xFF1F72C4, 0xFF6B4E8E, 0xFF9A3B2B, 0xFF16697A, 0xFF8A6A14, 0xFF3F7F0E).map(::Color)
private fun colorOf(p: Person) = COLORS[Math.floorMod(p.handle.hashCode(), COLORS.size)]

@Composable fun friendTiles(a: MainActivity): List<Tile> {
    val social = a.app.social
    val me by a.app.account.state.collectAsStateWithLifecycle()
    val s by social.state.collectAsStateWithLifecycle()
    val life = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(me.me?.handle, me.me?.complete) { life.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { social.open(); delay(3 * 60_000) } } }
    LaunchedEffect(me.me?.complete) { if (me.me?.complete == true && !a.app.playing.asked && a.nav.ask == null) askToShare(a) }
    // Someone who starts a game moves to the front: the same person stays selected.
    val sel = a.nav.spot("tab$FRIENDS")
    val before = remember { arrayOf(s.friends) }
    if (before[0] !== s.friends) {
        val h = before[0]?.getOrNull(sel.intValue)?.handle
        before[0] = s.friends
        s.friends?.indexOfFirst { it.handle == h }?.takeIf { it >= 0 && it != sel.intValue }?.let { n -> SideEffect { sel.intValue = n } }
    }
    val friends = s.friends
    val menu = { friendsMenu(a) }
    if (me.me?.complete != true) return listOf(Tile("Sign in with Sink", "Then the people you follow in Sink are here too", Color(0xFF3F7F0E), Icons.Default.AccountCircle) { a.nav.open(ListPage("account")) })
    return buildList {
        if (friends == null) add(if (s.busy || s.error == null) Tile("Looking for your friends", "The people you follow in Sink", Color(0xFF515B66), Icons.Default.Group, x = menu) {} else Tile("Couldn't load your friends", "${s.error} Select to try again", Color(0xFFB4541A), Icons.Default.CloudOff, x = menu) { social.open(true) })
        friends?.forEach { p -> val n = s.playing[p.handle]; val l = s.listening[p.handle]; val hears = l?.let { "Listening to ${it.title}${it.from}" }
            add(Tile(p.title, n?.let { "Playing ${it.title}" } ?: hears ?: about(p), colorOf(p), Icons.Default.Person, p.picture, more = if (n != null) listOfNotNull(n.detail, hears).joinToString(" · ") else l?.let { "in ${social.title(it.app)}" } ?: p.bio, x = { personMenu(a, p) }) { a.nav.open(PersonPage(p.handle)) }) }
        add(Tile("Find people", if (friends?.isEmpty() == true) "You don't follow anyone yet" else "By name or user name", Color(0xFF5B9A10), Icons.Default.PersonSearch, x = menu) { findPeople(a) })
    }
}

/** Once. Who closes it without an answer is asked again another time. */
private fun askToShare(a: MainActivity) {
    a.nav.ask = Choose("Show what you play?", "While a game runs, everyone who opens your profile in Simu or another Sink app can see its name. You can change this in Settings, Sink account.", Icons.Default.Group, listOf(
        Item("Show it") { a.app.playing.share(true) }, Item("Don't show it") { a.app.playing.share(false) },
    ))
}

fun about(p: Person) = "@${p.handle}" + if (p.level > 0) " · Level ${p.level}" else ""

fun findPeople(a: MainActivity) { a.nav.ask = Type("Find people", "The start of their name or user name in Sink.") { if (it.isNotBlank()) a.nav.open(PeoplePage(it.trim())) } }

private fun friendsMenu(a: MainActivity) { a.nav.ask = Choose("Friends", "", Icons.Default.Group, listOf(Item("Find people") { findPeople(a) }, Item("Refresh") { a.app.social.open(true) }, head("Simu"), Item("Search your games") { search(a.nav) })) }

private fun follow(a: MainActivity, p: Person): Item {
    val on = a.app.social.follows(p)
    return Item(if (on) "Unfollow" else "Follow", if (on) "" else "In every Sink app") { a.app.social.follow(p, !on, a.app.store::say) }
}

private fun personMenu(a: MainActivity, p: Person) {
    a.nav.ask = Choose(p.title, about(p), Icons.Default.Person, listOf(Item("Open", "Their feed") { a.nav.open(PersonPage(p.handle)) }, follow(a, p), head("Friends"), Item("Find people") { findPeople(a) }, Item("Refresh") { a.app.social.open(true) }))
}

@Composable private fun Face(p: Person?, modifier: Modifier) = Box(modifier.clip(RoundedCornerShape(8.dp)).background(p?.let(::colorOf) ?: LocalLook.current.dim), Alignment.Center) {
    if (p?.picture != null) Picture(p.picture, Modifier.fillMaxSize()) else Icon(Icons.Default.Person, null, Modifier.fillMaxSize(.6f), Color.White)
}

@Composable fun PersonView(a: MainActivity, p: PersonPage) {
    val social = a.app.social
    val look = LocalLook.current
    val s by social.state.collectAsStateWithLifecycle()
    var turn by remember { mutableIntStateOf(0) }
    val who by produceState<Result<Person?>?>(null, p.handle, turn) { value = withContext(Dispatchers.IO) { runCatching { social.person(p.handle) } } }
    val feed by produceState<Result<List<Post>>?>(null, p.handle, turn) { value = null; value = withContext(Dispatchers.IO) { runCatching { social.feed(p.handle) } } }
    val playing by produceState<Now?>(null, p.handle, turn) { value = withContext(Dispatchers.IO) { social.playing(p.handle) } }
    val hears by produceState<Listen?>(null, p.handle, turn) { value = withContext(Dispatchers.IO) { social.listening(p.handle) } }
    val x = who?.getOrNull()
    val mine = a.app.account.state.collectAsStateWithLifecycle().value.me
    val items = buildList {
        val retry = { turn++; Unit }
        // Unfollowing is in the options: not something for one press on the first line.
        if (x != null && mine?.complete == true && mine.handle != x.handle && s.friends != null && !social.follows(x)) add(follow(a, x))
        playing?.let { add(Item("Playing ${it.title}", "${it.detail} · started ${ago(it.at)}")) }
        hears?.let { add(Item("Listening to ${it.title}", listOf(it.artist, "in ${social.title(it.app)}").filter(String::isNotEmpty).joinToString(" · "))) }
        val posts = feed?.getOrNull()
        when {
            who?.isFailure == true || feed?.isFailure == true -> add(Item("Couldn't load this page", "Are you online? Select to try again", onClick = retry))
            who?.isSuccess == true && x == null -> add(Item("This person isn't in Sink any more"))
            posts == null -> add(Item("Loading"))
            posts.isEmpty() -> add(Item("Nothing posted yet"))
            else -> { add(head("Feed")); posts.forEach { t -> add(Item(t.text, "${ago(t.at)} · from ${social.title(t.from)}") { a.nav.ask = Choose(x?.title ?: "@${p.handle}", t.text, Icons.Default.Person, listOf(Item("OK", "${day(t.at)} · from ${social.title(t.from)}") {})) }) } }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Title(x?.title ?: "@${p.handle}", x?.let(::about).orEmpty())
        Row(Modifier.weight(1f).fillMaxWidth(), Arrangement.spacedBy(18.dp)) {
            Column(Modifier.width(150.dp), Arrangement.spacedBy(8.dp)) {
                Face(x, Modifier.size(150.dp))
                if (!x?.bio.isNullOrEmpty()) T(x!!.bio, 12.sp, look.dim, lines = 5)
            }
            Menu(items, a.nav.spot(p.key), Modifier.weight(1f)) { if (it == Pad.B) a.nav.back() else if (it == Pad.X) turn++ else if (it == Pad.START) x?.let { q -> personMenu(a, q) }; true }
        }
        Hints(Pad.A to "Select", Pad.B to "Back", Pad.START to "Options", Pad.X to "Refresh")
    }
}

@Composable fun PeopleView(a: MainActivity, p: PeoplePage) {
    val found by produceState<Result<List<Person>>?>(null, p.text) { value = withContext(Dispatchers.IO) { runCatching { a.app.social.search(p.text) } } }
    val all = found?.getOrNull()
    Listing(a, p, "People: “${p.text}”", all?.let { plural(it.size, "person", "people") }.orEmpty(), when {
        found == null -> listOf(Item("Searching"))
        all == null -> listOf(Item("Couldn't search", "Are you online?"))
        all.isEmpty() -> listOf(Item("Nobody found", "Try the first letters of their name or user name") { findPeople(a) })
        else -> all.map { Item(it.title, it.bio, about(it), it.picture) { a.nav.open(PersonPage(it.handle)) } }
    }, "Search again" to { findPeople(a) })
}
