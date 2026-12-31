package com.simu.app

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.io.File

/** RetroArch's gamepad: 16 buttons, then both ways of each axis of the sticks. The place in these lists is RetroArch's own number for each. */
object RetroPad {
    val KEYS = "b y select start up down left right a x l r l2 r2 l3 r3 l_x+ l_x- l_y+ l_y- r_x+ r_x- r_y+ r_y-".split(' ')
    const val STICKS = 16
    /** A button that does nothing. */
    const val NONE = -1
    private val STICK = listOf("Left", "Right").flatMap { s -> listOf("right", "left", "down", "up").map { "$s stick $it" } }
    private val CROSS = listOf("D-pad up", "D-pad down", "D-pad left", "D-pad right")

    /** The buttons of the gamepad in the hand, where RetroArch's file for it doesn't name them. */
    val PLAIN = listOf("A", "X", "Select", "Start") + CROSS + listOf("B", "Y", "LB", "RB", "LT", "RT", "Left stick press", "Right stick press") + STICK

    /** The buttons of a console, "" for those it doesn't have. Only until a game ran once: then the core's own names are known. */
    fun names(system: String): List<String> {
        fun of(b: String = "", y: String = "", select: String = "Select", start: String = "Start", a: String = "", x: String = "", l: String = "", r: String = "", l2: String = "", r2: String = "", l3: String = "", r3: String = "", sticks: Int = 0) =
            listOf(b, y, select, start) + CROSS + listOf(a, x, l, r, l2, r2, l3, r3) + STICK.mapIndexed { i, s -> if (i < sticks * 4) s else "" }
        return when (system) {
            "nes", "fds", "gb", "gbc" -> of("B", a = "A")
            "snes" -> of("B", "Y", a = "A", x = "X", l = "L", r = "R")
            "gba" -> of("B", a = "A", l = "L", r = "R")
            "nds" -> of("B", "Y", a = "A", x = "X", l = "L", r = "R")
            "sms", "gg", "sg1000" -> of("Button 1", a = "Button 2", select = "")
            "genesis", "segacd", "32x" -> of("B", "A", "Mode", a = "C", x = "Y", l = "X", r = "Z")
            "psx", "ps2" -> of("Cross", "Square", a = "Circle", x = "Triangle", l = "L1", r = "R1", l2 = "L2", r2 = "R2", l3 = "L3", r3 = "R3", sticks = 2)
            "psp" -> of("Cross", "Square", a = "Circle", x = "Triangle", l = "L", r = "R", sticks = 1)
            else -> of("B", "Y", a = "A", x = "X", l = "L", r = "R", l2 = "L2", r2 = "R2", l3 = "L3", r3 = "R3", sticks = 2)
        }
    }

    /** What a core calls its buttons. It has one name for a stick's axis, where RetroArch has one button for each way. */
    fun tidy(core: List<String>): List<String>? {
        if (core.size != KEYS.size || core.all(String::isBlank)) return null
        return core.mapIndexed { i, s -> s.trim().let { if (i >= STICKS && it.isNotEmpty() && core[i xor 1].trim() == it) "$it ${listOf("right", "left", "down", "up")[(i - STICKS) % 4]}" else it } }
    }
}

/** What each button of the gamepad does: map[button] is the console's button it presses. stick: which stick works as the D-pad, null when that was never chosen. */
class ButtonSetup(val map: List<Int> = RetroPad.KEYS.indices.toList(), val stick: Int? = null) {
    /** Gamepad buttons that press this one of the console. */
    fun of(target: Int) = map.indices.filter { map[it] == target }

    /** button now presses target. What it did before goes to the button that pressed target until now, so nothing gets lost. */
    fun assign(button: Int, target: Int): ButtonSetup {
        if (map[button] == target) return this
        val old = map.indexOf(target)
        return ButtonSetup(map.toMutableList().also { if (old >= 0) it[old] = it[button]; it[button] = target }, stick)
    }
    fun clear(target: Int) = ButtonSetup(map.map { if (it == target) RetroPad.NONE else it }, stick)
    fun stick(n: Int) = ButtonSetup(map, n)

    /** In the form of RetroArch's own remap files, for every player. What else is in old stays, such as the kind of controller. */
    fun lines(old: List<String> = emptyList()): List<String> {
        val own = Regex("input_player[1-$PLAYERS]_((btn|stk)_.+|analog_dpad_mode)")
        return old.filter { it.isNotBlank() && !(own.matches(it.substringBefore('=').trim()) && (stick != null || !it.contains("analog_dpad_mode"))) } + (1..PLAYERS).flatMap { p ->
            map.mapIndexedNotNull { i, t -> if (t == i) null else "${key(p, i)} = \"$t\"" } + listOfNotNull(stick?.let { "input_player${p}_analog_dpad_mode = \"$it\"" })
        }
    }

    companion object {
        private const val PLAYERS = 4
        private fun key(player: Int, i: Int) = "input_player${player}_${if (i < RetroPad.STICKS) "btn" else "stk"}_${RetroPad.KEYS[i]}"
        fun of(lines: List<String>) = ButtonSetup(
            RetroPad.KEYS.indices.map { i -> RetroFiles.read(lines, key(1, i)).toIntOrNull()?.let { if (it in RetroPad.KEYS.indices) it else RetroPad.NONE } ?: i },
            RetroFiles.read(lines, "input_player1_analog_dpad_mode").toIntOrNull(),
        )
    }
}

/** The setups of games and consoles, one file each. RetroArch loads them (simu_remap in simu.c), a game's own before its console's, and saves there what is changed in its menu. */
class ButtonSetups(ctx: Context) {
    private val dir = File(ctx.filesDir, "buttons")
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    /** id: a game's, or console(system). */
    fun file(id: String) = File(dir, sha1(id) + ".rmp")
    fun console(system: String) = "console:$system"
    fun has(id: String) = file(id).exists()
    fun read(id: String): ButtonSetup? = file(id).takeIf { it.exists() }?.let { runCatching { ButtonSetup.of(it.readLines()) }.getOrNull() }
    /** The one that counts for a game. */
    fun now(system: String, game: Game?): ButtonSetup = game?.let { read(it.id) } ?: read(console(system)) ?: ButtonSetup()

    /** from: whose other lines go along when this setup is new. */
    @Synchronized fun save(id: String, s: ButtonSetup, from: String? = null) {
        val f = file(id)
        val old = (f.takeIf { it.exists() } ?: from?.let(::file)?.takeIf { it.exists() })?.readLines().orEmpty()
        dir.mkdirs()
        val part = File(f.path + ".part")
        part.writeText(s.lines(old).joinToString("\n", postfix = "\n"))
        part.replace(f)
        _version.update { it + 1 }
    }
    fun remove(id: String) { file(id).delete(); _version.update { it + 1 } }
    fun copy(from: String, to: String) { if (has(from) && !has(to)) { file(from).copyTo(file(to)); _version.update { it + 1 } } }

    /** What a core calls the buttons of a console; written while a game of it runs. */
    fun namesFile(core: String, system: String) = File(dir, "names-$core-$system.txt")
    fun names(core: String, system: String): List<String> = runCatching { RetroPad.tidy(namesFile(core, system).readText().split('\n')) }.getOrNull() ?: RetroPad.names(system)
}

/** Which key or axis of a gamepad is which button for RetroArch, as RetroArch itself finds out: what the person bound there, else its file for this gamepad, else the usual. */
class PadMap(private val keys: Map<Int, Int>, private val axes: Map<Pair<Int, Boolean>, Int>, val names: List<String>) {
    fun key(code: Int): Int? = keys[code]
    /** Every button held down by a stick, trigger or hat, with how far. */
    fun held(value: (Int) -> Float): Map<Int, Float> {
        val out = HashMap<Int, Float>()
        fun put(id: Int, v: Float) { if (v > (out[id] ?: 0f)) out[id] = v }
        for ((k, id) in axes) put(id, value(AXES.getValue(k.first)) * if (k.second) 1 else -1)
        val x = value(MotionEvent.AXIS_HAT_X); val y = value(MotionEvent.AXIS_HAT_Y)
        put(4, -y); put(5, y); put(6, -x); put(7, x)
        return out
    }

    companion object {
        /** RetroArch's numbers for the axes (engine_handle_dpad_getaxisvalue). */
        private val AXES = mapOf(0 to MotionEvent.AXIS_X, 1 to MotionEvent.AXIS_Y, 2 to MotionEvent.AXIS_Z, 3 to MotionEvent.AXIS_RZ, 6 to MotionEvent.AXIS_LTRIGGER, 7 to MotionEvent.AXIS_RTRIGGER, 8 to MotionEvent.AXIS_BRAKE, 9 to MotionEvent.AXIS_GAS)
        private val KEYS = listOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR)
        private fun name(i: Int) = RetroPad.KEYS[i].replace("+", "_plus").replace("-", "_minus")

        /** file: RetroArch's for this gamepad, or nothing. config: retroarch.cfg. */
        fun of(file: List<String>, config: List<String>): PadMap {
            val keys = HashMap<Int, Int>(); val axes = HashMap<Pair<Int, Boolean>, Int>()
            for (i in RetroPad.KEYS.indices) {
                fun bound(kind: String) = RetroFiles.read(config, "input_player1_${name(i)}_$kind").takeIf { it.isNotEmpty() && it != "nul" } ?: RetroFiles.read(file, "input_${name(i)}_$kind")
                val b = bound("btn").toIntOrNull(); val x = AXIS.matchEntire(bound("axis"))
                if (b != null) keys.putIfAbsent(b, i) else if (file.isEmpty() && i < KEYS.size) keys.putIfAbsent(KEYS[i], i)
                if (x != null) axes.putIfAbsent(x.groupValues[2].toInt() to (x.groupValues[1] == "+"), i)
                else if (i >= RetroPad.STICKS) axes.putIfAbsent((i - RetroPad.STICKS) / 2 to (i % 2 == 0), i)
                else if (b == null && i == 12) { axes.putIfAbsent(6 to true, i); axes.putIfAbsent(8 to true, i) }
                else if (b == null && i == 13) { axes.putIfAbsent(7 to true, i); axes.putIfAbsent(9 to true, i) }
            }
            return PadMap(keys, axes, RetroPad.PLAIN.mapIndexed { i, plain -> if (i in 4..7 || i >= RetroPad.STICKS) plain else listOf("btn", "axis").firstNotNullOfOrNull { k -> RetroFiles.read(file, "input_${name(i)}_${k}_label").ifEmpty { null } } ?: plain })
        }
        private val AXIS = Regex("([+-])([0-36-9])")

        /** RetroArch's file for this gamepad: its maker and number count more than its name. */
        fun file(all: List<List<String>>, vendor: Int, product: Int, name: String): List<String> = all.map { f ->
            f to (if (vendor != 0 && RetroFiles.read(f, "input_vendor_id") == "$vendor" && RetroFiles.read(f, "input_product_id") == "$product") 3 else 0) + (if (name.isNotEmpty() && RetroFiles.read(f, "input_device") == name) 2 else 0)
        }.filter { it.second > 0 }.maxByOrNull { it.second }?.first.orEmpty()

        fun gamepad(): InputDevice? = InputDevice.getDeviceIds().asSequence().mapNotNull(InputDevice::getDevice).filter { !it.isVirtual && it.supportsSource(InputDevice.SOURCE_GAMEPAD) }.sortedBy { !it.isExternal }.firstOrNull()
        /** Tests replace this. */
        var connected: () -> Boolean = { gamepad() != null }
        /** Not on the main thread: there are some two hundred files. */
        fun load(retro: RetroFiles, d: InputDevice?): PadMap {
            val config = runCatching { retro.config.readLines() }.getOrDefault(emptyList())
            return of(if (d == null) emptyList() else file(retro.gamepads(), d.vendorId, d.productId, d.name.orEmpty()), config)
        }
    }
}

/** Turns what a gamepad sends into buttons being pressed. It goes on between two questions, so a trigger that is still held isn't the next answer. */
class PadEar {
    private val keys = HashSet<Int>(); private val sticks = HashSet<Int>()
    fun down(id: Int): Boolean = keys.add(id) && id !in sticks
    fun up(id: Int) { keys.remove(id) }
    /** The button that was just pressed, if one was: of a stick held at an angle, the way it leans to most. */
    fun moved(held: Map<Int, Float>): Int? {
        val new = held.filter { it.value > .6f && it.key !in sticks }.maxByOrNull { it.value }?.key
        for ((id, v) in held) if (v > .6f) sticks += id else if (v < .3f) sticks -= id
        return new?.takeIf { it !in keys }
    }
}

// ---- What the person sees ----

/** The controls of a game, or without one of all games of a console. */
data class ButtonsPage(val system: String, val game: Game?) : Page { override val key get() = "buttons/$system/${game?.id.orEmpty()}" }

/** For menus: opens the page, or says why there is none. */
fun buttonsItem(a: MainActivity, s: GameSystem, g: Game?): Item {
    val app = a.app
    val core = if (g != null) app.emulators.chosen(g) else app.emulators.chosen(s)
    val alone = Emulators.ALONE.firstOrNull { it.id == core }
    val value = if (g != null && app.buttons.has(g.id)) "Own" else if (app.buttons.has(app.buttons.console(s.id))) (if (g != null) "As ${s.short}" else "Changed") else "Normal"
    return Item("Controls", if (alone != null) "${alone.title} has its own settings for them" else if (g != null) "Which button does what in this game" else "Which button does what in all its games", if (alone != null) "" else value) {
        if (alone != null) app.store.say("Open ${alone.title} to change its controls.") else a.nav.open(ButtonsPage(s.id, g))
    }
}

@Composable fun ButtonsView(a: MainActivity, p: ButtonsPage) {
    val app = a.app; val all = app.buttons
    val s = Systems[p.system]!!
    val g = p.game
    val version by all.version.collectAsStateWithLifecycle()
    val pad by a.pad.collectAsStateWithLifecycle()
    val core = if (g != null) app.emulators.chosen(g) else app.emulators.chosen(s)
    val id = g?.id ?: all.console(s.id)
    val names = remember(version, core) { all.names(core, s.id) }
    val setup = remember(version, id) { all.now(s.id, g) }
    val own = remember(version, id) { all.has(id) }
    val global by produceState(0) { value = withContext(Dispatchers.IO) { runCatching { RetroFiles.read(app.emulators.retro.config.readLines(), "input_player1_analog_dpad_mode").toIntOrNull() }.getOrNull() ?: 0 } }
    if (g != null) Over(a.nav, g)

    fun change(op: (ButtonSetup) -> ButtonSetup) {
        // An open game writes its setup when it closes, over this one.
        app.emulators.running()?.let { app.store.say("Close ${it.ifEmpty { "RetroArch" }} first. While it is open, its own menu has Controls."); return }
        all.save(id, op(all.now(s.id, g)), from = all.console(s.id).takeIf { it != id })
    }
    fun pressed(button: Int, target: Int) { change { it.assign(button, target) } }
    fun list(t: Int) { a.nav.ask = Choose("Button for ${names[t]}", if (!PadMap.connected()) "Connect a gamepad to press the button instead." else "", Icons.Default.SportsEsports, pad.names.mapIndexed { i, n -> Item(n, value = if (i in setup.of(t)) "✓" else "") { pressed(i, t) } }) }
    fun press(t: Int) { if (!PadMap.connected()) list(t) else a.nav.ask = Press("Press the button for ${names[t]}", "On your gamepad.") { pressed(it, t) } }
    val targets = names.indices.filter { names[it].isNotEmpty() }
    /** One after another. Skipping one leaves it as it is. */
    fun each(n: Int) {
        val t = targets.getOrNull(n) ?: return app.store.say("All buttons are set.")
        a.nav.ask = Press("Press the button for ${names[t]}", "${n + 1} of ${targets.size}", skip = { each(n + 1) }) { pressed(it, t); each(n + 1) }
    }
    fun more(t: Int) { a.nav.ask = Choose(names[t], "", Icons.Default.SportsEsports, listOf(Item("Press a button") { press(t) }, Item("Choose from a list") { list(t) }, Item("No button", "Nothing presses it") { change { it.clear(t) } }, Item("As normal", pad.names[t]) { pressed(t, t) })) }

    val sticks = listOf("Off", "Left stick", "Right stick")
    val top = listOfNotNull(
        Item("Set all buttons", "Press them one after another") { if (!PadMap.connected()) app.store.say("Connect a gamepad first.") else if (app.emulators.running() != null) change { it } else each(0) },
        Item("Stick as D-pad", "For games that only know the D-pad", when (setup.stick ?: global) { 1, 3 -> sticks[1]; 2, 4 -> sticks[2]; else -> sticks[0] }) {
            a.nav.ask = Choose("Stick as D-pad", items = sticks.mapIndexed { i, t -> Item(t) { change { it.stick(i) } } })
        },
        if (own) Item(if (g != null) "Use the controls of ${s.name}" else "Back to normal", if (g != null) "Removes the controls of this game" else "Removes these controls. Games with their own keep them") {
            a.nav.ask = Choose("Remove these controls?", items = listOf(Item("Cancel") {}, Item("Remove") { if (app.emulators.running() != null) change { it } else all.remove(id) }))
        } else null,
        Item(if (g == null) "${s.short} button · your button" else if (own) "${s.short} button · your button, only for this game" else "${s.short} button · your button. Changes are only for this game", head = true),
    )
    val items = top + targets.map { t ->
        val by = setup.of(t)
        Item(names[t], if (by == listOf(t)) "" else "Normally ${pad.names[t]}", by.joinToString(", ") { pad.names[it] }.ifEmpty { "No button" }) { press(t) }
    }
    val spot = a.nav.spot(p.key)
    fun options(i: Int) { targets.getOrNull(i - top.size)?.let(::more) }
    Column(Modifier.fillMaxSize()) {
        Title("Controls", g?.title ?: s.name)
        Menu(items, spot, Modifier.weight(1f).fillMaxWidth(), hold = ::options) { if (it == Pad.B) a.nav.back() else if (it == Pad.START || it == Pad.X) options(spot.intValue); true }
        Hints(Pad.A to "Change", Pad.B to "Back", Pad.START to "Options")
    }
}
