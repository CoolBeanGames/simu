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
import kotlinx.coroutines.launch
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
    LaunchedEffect(me.me?.complete) { if (me.me?.complete == true && a.nav.ask == null) { if (!a.app.playing.asked) askToShare(a) else if (!a.app.posts.asked) askToPost(a) } }
    // Someone who starts a game moves to the front: the same person stays selected.
    val sel = a.nav.spot("tab$FRIENDS")
    val before = remember { arrayOf(s.friends) }
    if (before[0] !== s.friends) {
        val h = before[0]?.getOrNull(sel.intValue - 1)?.handle
        before[0] = s.friends
        s.friends?.indexOfFirst { it.handle == h }?.takeIf { it >= 0 && it + 1 != sel.intValue }?.let { n -> SideEffect { sel.intValue = n + 1 } }
    }
    val friends = s.friends
    val menu = { friendsMenu(a) }
    if (me.me?.complete != true) return listOf(Tile("Sign in with Sink", "Then the people you follow in Sink are here too", Color(0xFF3F7F0E), Icons.Default.AccountCircle) { a.nav.open(ListPage("account")) })
    s.banned?.let { why -> return listOf(Tile("You're banned", why.ifEmpty { "No reason given" }, Color(0xFFB4541A), Icons.Default.Warning, x = menu) { social.open(true) }) }
    return buildList {
        if (friends == null) add(if (s.busy || s.error == null) Tile("Looking for your friends", "The people you follow in Sink", Color(0xFF515B66), Icons.Default.Group, x = menu) {} else Tile("Couldn't load your friends", "${s.error} Select to try again", Color(0xFFB4541A), Icons.Default.CloudOff, x = menu) { social.open(true) })
        if (friends != null) add(Tile("Latest", "What your friends posted, played and earned", Color(0xFF3B4A5A), Icons.Default.DynamicFeed, x = menu) { a.nav.open(FeedPage) })
        friends?.forEach { p -> val n = s.playing[p.handle]; val l = s.listening[p.handle]; val hears = l?.let { "Listening to ${it.title}${it.from}" }
            add(Tile(p.title, n?.let { "Playing ${it.title}" } ?: hears ?: about(p), colorOf(p), Icons.Default.Person, p.picture, more = if (n != null) listOfNotNull(n.detail, hears).joinToString(" · ") else l?.let { "in ${social.title(it.app)}" } ?: p.bio, x = { personMenu(a, p) }) { a.nav.open(PersonPage(p.handle)) }) }
        add(Tile("Find people", if (friends?.isEmpty() == true) "You don't follow anyone yet" else "By name or user name", Color(0xFF5B9A10), Icons.Default.PersonSearch, x = menu) { findPeople(a) })
    }
}

/** Before the first post with pictures of achievements. It waits for the answer. */
fun askForPictures(a: MainActivity) = Choose("Add screenshots to your achievements?", "Simu takes one whenever you earn an achievement. When you stop playing, all of them go into one picture, in the post on your feed that everyone can see. You can change this in Settings, Connections, Sink account.", Icons.Default.PhotoCamera, listOf(
    Item("Add them") { a.app.wins.choose(true); a.app.share() }, Item("Post without pictures") { a.app.wins.choose(false); a.app.share() },
))

/** Once. Who closes it without an answer is asked again another time. */
private fun askToShare(a: MainActivity) {
    a.nav.ask = Choose("Show what you play?", "While a game runs, everyone who opens your profile in Simu or another Sink app can see its name. You can change this in Settings, Sink account.", Icons.Default.Group, listOf(
        Item("Show it") { a.app.playing.share(true); askToPost(a) }, Item("Don't show it") { a.app.playing.share(false); askToPost(a) },
    ))
}

private fun askToPost(a: MainActivity) {
    if (!a.app.posts.asked) a.nav.ask = Choose("Post what you play and earn?", "From now on, the games you play for 5 minutes or more, your achievements and your trophies go to your feed. Everyone can read it, in Simu and in Sink. You can change this in Settings, Sink account.", Icons.Default.Group, listOf(
        Item("Post them") { a.app.posts.share(true) }, Item("Don't post") { a.app.posts.share(false) },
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
    val who by produceState<Result<Pair<Person?, Away?>>?>(null, p.handle, turn) { value = withContext(Dispatchers.IO) { runCatching { social.person(p.handle).let { it to if (it == null) social.away(p.handle) else null } } } }
    val feed by produceState<Result<List<Post>>?>(null, p.handle, turn) { value = null; value = withContext(Dispatchers.IO) { runCatching { social.feed(p.handle) } } }
    val playing by produceState<Now?>(null, p.handle, turn) { value = withContext(Dispatchers.IO) { social.playing(p.handle) } }
    val hears by produceState<Listen?>(null, p.handle, turn) { value = withContext(Dispatchers.IO) { social.listening(p.handle) } }
    val x = who?.getOrNull()?.first
    val away = who?.getOrNull()?.second
    val mine = a.app.account.state.collectAsStateWithLifecycle().value.me
    val hidden = hidden(a)
    val items = buildList {
        val retry = { turn++; Unit }
        // Unfollowing is in the options: not something for one press on the first line.
        if (x != null && mine?.complete == true && mine.handle != x.handle && s.friends != null && !social.follows(x)) add(follow(a, x))
        playing?.let { add(Item("Playing ${it.title}", "${it.detail} · started ${ago(it.at)}")) }
        hears?.let { add(Item("Listening to ${it.title}", listOf(it.artist, "in ${social.title(it.app)}").filter(String::isNotEmpty).joinToString(" · "))) }
        val posts = feed?.getOrNull()
        when {
            who?.isFailure == true || feed?.isFailure == true -> add(Item("Couldn't load this page", "Are you online? Select to try again", onClick = retry))
            who?.isSuccess == true && x == null -> add(if (away != null) Item(away.title, away.text) else Item("This person isn't in Sink any more"))
            posts == null -> add(Item("Loading"))
            posts.isEmpty() -> add(Item("Nothing posted yet"))
            else -> { add(head("Feed")); posts.forEach { t ->
                val name = x?.title ?: "@${p.handle}"
                val seen = t.pictures - hidden
                if (t.heard != null) add(listenItem(a, t, name, ""))
                else if (t.text.isNotEmpty() || seen.isNotEmpty()) add(Item(t.text.ifEmpty { "A picture" }, "${ago(t.at)} · ${if (t.on.isEmpty()) "" else "${t.on} · "}from ${social.title(t.from)}", shots = seen) { if (seen.isNotEmpty()) a.nav.open(PostPage(t, name)) else showPost(a, name, t, mine?.handle == t.user && t.from == "simu") { turn++ } })
            } }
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

/** One post, whole. Simu can only delete its own. */
private fun showPost(a: MainActivity, who: String, t: Post, mine: Boolean, changed: () -> Unit) {
    a.nav.ask = Choose(who, t.text, Icons.Default.Person, listOfNotNull(Item("OK", "${day(t.at)} · from ${a.app.social.title(t.from)}") {},
        if (mine) Item("Delete this post", "From your feed, in every app") { a.app.store.scope.launch { remove(a.app, t); changed() } } else null))
}
/** Its pictures are deleted once everyone knows that the post is gone. */
private suspend fun remove(app: App, t: Post) { app.pictures.drop(t.id, t.pictures); app.posts.delete(t.id).join(); app.share() }

/** Pictures the person reported. */
@Composable private fun hidden(a: MainActivity): Set<String> { a.app.store.settings.all.collectAsStateWithLifecycle().value; return a.app.pictures.hidden() }

@Composable fun PostView(a: MainActivity, p: PostPage) {
    val app = a.app
    val t = p.post
    val look = LocalLook.current
    val sel = a.nav.spot(p.key)
    val all = t.pictures - hidden(a)
    val me = app.account.state.collectAsStateWithLifecycle().value.me
    val at = all.getOrNull(minOf(sel.intValue, all.lastIndex))
    LaunchedEffect(all.size) { if (all.isEmpty()) a.nav.back() }
    fun menu() {
        val mine = me?.handle == t.user
        a.nav.ask = Choose(p.who, t.text, Icons.Default.Person, listOfNotNull(
            Item("Their page", "@${t.user}") { a.nav.open(PersonPage(t.user)) },
            if (mine && t.from == "simu") Item("Delete this post", "From your feed, in every app, with its pictures") { app.store.scope.launch { remove(app, t); a.runOnUiThread { if (a.nav.pages.lastOrNull() == p) a.nav.back() } } } else null,
            if (!mine && at != null) Item("Report this picture", "You won't see it any more, and those who look after Sink are told") { report(a, at) } else null,
        ))
    }
    OnPad { b ->
        when (b) {
            Pad.LEFT -> sel.intValue = maxOf(0, sel.intValue - 1)
            Pad.RIGHT -> sel.intValue = (sel.intValue + 1).coerceIn(0, maxOf(0, all.lastIndex))
            Pad.START -> menu()
            Pad.B -> a.nav.back()
            else -> Unit
        }
        true
    }
    Column(Modifier.fillMaxSize()) {
        Title(p.who, if (all.size > 1) "${minOf(sel.intValue, all.lastIndex) + 1} of ${all.size}" else "")
        if (t.text.isNotEmpty()) T(t.text, 14.sp, lines = 3)
        T("${ago(t.at)} · from ${app.social.title(t.from)}", 12.sp, look.dim)
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black), Alignment.Center) { if (at != null) LoadingPicture(at, Modifier.fillMaxSize()) }
        Hints(Pad.B to "Back", Pad.START to "Options")
    }
}

private fun report(a: MainActivity, url: String) {
    fun send(why: String) { a.app.pictures.report(url, why); a.app.share(); a.app.store.say("Thanks. The picture is hidden for you.") }
    a.nav.ask = Choose("What is wrong with it?", "", Icons.Default.Warning, listOf("Nudity or sex", "Violence or hate", "A private picture of someone", "Advertising or a scam").map { Item(it) { send(it) } } + Item("Something else") { a.nav.ask = Type("What is wrong with it?") { if (it.isNotBlank()) send(it.trim()) } })
}

@Composable fun FeedView(a: MainActivity, p: Page) {
    val social = a.app.social
    val s by social.state.collectAsStateWithLifecycle()
    var turn by remember { mutableIntStateOf(0) }
    val found by produceState<Result<List<Post>>?>(null, turn) { value = null; value = withContext(Dispatchers.IO) { runCatching { social.latest() } } }
    val all = found?.getOrNull()
    val people = s.friends.orEmpty().associateBy { it.handle }
    val me = a.app.account.state.collectAsStateWithLifecycle().value.me
    val hidden = hidden(a)
    Listing(a, p, "Latest", "", when {
        found == null -> listOf(Item("Loading"))
        all == null -> listOf(Item("Couldn't load the feed", "Are you online? Select to try again") { turn++ })
        all.isEmpty() -> listOf(Item("Nothing yet", "What you and the people you follow post, play and earn comes here, and what they listen to"))
        else -> all.filter { it.text.isNotEmpty() || (it.pictures - hidden).isNotEmpty() }.map { t -> if (t.heard != null) (people[t.user]?.title ?: if (t.user == me?.handle) "You" else "@${t.user}").let { listenItem(a, t, it, it) } else Item(t.text.ifEmpty { "A picture" }, "${people[t.user]?.title ?: if (t.user == me?.handle) "You" else "@${t.user}"} · ${ago(t.at)} · ${if (t.on.isEmpty()) "" else "${t.on} · "}from ${social.title(t.from)}", image = people[t.user]?.picture, shots = t.pictures - hidden) { a.nav.open(if ((t.pictures - hidden).isNotEmpty()) PostPage(t, people[t.user]?.title ?: if (t.user == me?.handle) "You" else "@${t.user}") else PersonPage(t.user)) } }
    }, "Refresh" to { turn++; Unit })
}
