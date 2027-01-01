package com.simu.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.input.InputManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Percentages; null where there is none or it doesn't say. locked: headphones are connected, but Simu may not ask Bluetooth about them. */
data class Power(val device: Int? = null, val charging: Boolean = false, val pad: Int? = null, val phones: Int? = null, val locked: Boolean = false)

/** The batteries of the device, a wireless gamepad and Bluetooth headphones, while Simu is on screen. */
class Batteries(private val ctx: Context, private val scope: CoroutineScope) {
    val state = MutableStateFlow(Power())
    private val main = Handler(Looper.getMainLooper())
    private val poke = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private val input = ctx.getSystemService(InputManager::class.java)
    private val profiles = HashMap<Int, BluetoothProfile>()
    private var asked = false

    private val battery = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { poke.trySend(Unit) } }
    private val sounds = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(d: Array<out AudioDeviceInfo>?) { poke.trySend(Unit) }
        override fun onAudioDevicesRemoved(d: Array<out AudioDeviceInfo>?) { poke.trySend(Unit) }
    }
    private val pads = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(id: Int) { poke.trySend(Unit) }
        override fun onInputDeviceRemoved(id: Int) { poke.trySend(Unit) }
        override fun onInputDeviceChanged(id: Int) { poke.trySend(Unit) }
    }

    fun start() {
        if (job != null) return
        ctx.registerReceiver(battery, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        audio.registerAudioDeviceCallback(sounds, main)
        input.registerInputDeviceListener(pads, main)
        job = scope.launch {
            while (true) {
                state.value = read()
                // Something new often doesn't know its level in the first moment.
                if (withTimeoutOrNull(30_000) { poke.receive() } != null) { state.value = read(); delay(2000) }
            }
        }
    }

    fun stop() {
        job?.cancel() ?: return
        job = null
        ctx.unregisterReceiver(battery)
        audio.unregisterAudioDeviceCallback(sounds)
        input.unregisterInputDeviceListener(pads)
    }

    fun again() { poke.trySend(Unit) }

    private fun read(): Power {
        val b = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val phones = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET) }
        return Power(
            b?.let { percent(it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1), it.getIntExtra(BatteryManager.EXTRA_SCALE, 100)) },
            (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
            runCatching { pad() }.getOrNull(),
            if (phones && allowed(ctx)) runCatching { headphones() }.getOrNull() else null,
            phones && !allowed(ctx),
        )
    }

    /** Android tells since version 12. */
    private fun pad(): Int? {
        if (Build.VERSION.SDK_INT < 31) return null
        return InputDevice.getDeviceIds().asSequence().mapNotNull(InputDevice::getDevice)
            .filter { it.isExternal && it.supportsSource(InputDevice.SOURCE_GAMEPAD) }
            .map { it.batteryState }.firstOrNull { it.isPresent && !it.capacity.isNaN() }?.let { percent((it.capacity * 100).toInt(), 100) }
    }

    /** Android has no public call for a headset's level. This one has been there since version 8; without it there is just nothing to show. */
    @SuppressLint("MissingPermission")
    private fun headphones(): Int? {
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        if (!asked) {
            asked = true
            for (p in listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) adapter.getProfileProxy(ctx, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { synchronized(profiles) { profiles[profile] = proxy }; poke.trySend(Unit) }
                override fun onServiceDisconnected(profile: Int) { synchronized(profiles) { profiles.remove(profile) }; asked = false }
            }, p)
        }
        val connected = synchronized(profiles) { profiles.values.toList() }.flatMap { it.connectedDevices }.distinctBy { it.address }
        return connected.firstNotNullOfOrNull { (BluetoothDevice::class.java.getMethod("getBatteryLevel").invoke(it) as Int).takeIf { n -> n in 0..100 } }
    }

    companion object {
        fun percent(level: Int, scale: Int): Int? = if (level < 0 || scale <= 0) null else (level * 100 / scale).coerceIn(0, 100)
        fun allowed(ctx: Context) = Build.VERSION.SDK_INT < 31 || ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    }
}

/** The way to the internet. NONE also stands for a Wi-Fi without any. */
enum class Link(val title: String, val icon: ImageVector) { NONE("No internet", Icons.Default.WifiOff), WIFI("Wi-Fi", Icons.Default.Wifi), MOBILE("Mobile data", Icons.Default.SignalCellularAlt), CABLE("Network cable", Icons.Default.Lan) }

/** Follows the connection. back hears when there is internet again. */
class Online(ctx: Context, private val back: () -> Unit) {
    val state = MutableStateFlow(Link.NONE)
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    /** Bytes cost something, or may. */
    val metered get() = runCatching { cm.isActiveNetworkMetered }.getOrDefault(true)

    init {
        runCatching { cm.getNetworkCapabilities(cm.activeNetwork)?.let { state.value = of(it) } }
        runCatching { cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = back()
            override fun onCapabilitiesChanged(network: Network, c: NetworkCapabilities) { state.value = of(c) }
            override fun onLost(network: Network) { state.value = Link.NONE }
        }) }
    }

    companion object {
        fun of(c: NetworkCapabilities) = when {
            !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> Link.NONE
            c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Link.WIFI
            c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Link.CABLE
            c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Link.MOBILE
            else -> Link.WIFI
        }
    }
}

/** In the top right corner of every screen: headphones, gamepad, the connection and, outermost, the device. */
@Composable fun PowerView(b: Batteries, net: Online, modifier: Modifier) {
    val link by net.state.collectAsStateWithLifecycle()
    val p by b.state.collectAsStateWithLifecycle()
    val look = LocalLook.current
    Row(modifier.testTag("power"), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        for ((name, icon, n) in listOf(Triple("Headphones", Icons.Default.Headphones, p.phones), Triple("Gamepad", Icons.Default.SportsEsports, p.pad), Triple("Battery", if (p.charging) Icons.Default.BatteryChargingFull else Icons.Default.BatteryFull, p.device))) {
            if (name == "Battery") Icon(link.icon, link.title, Modifier.size(16.dp), if (link == Link.NONE) LOW else look.text)
            if (n == null) continue
            val low = n <= 15 && !(name == "Battery" && p.charging)
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, name, Modifier.size(15.dp), if (low) LOW else look.text)
                T("$n%", 12.sp, if (low) LOW else look.text, FontWeight.Medium)
            }
        }
    }
}
private val LOW = Color(0xFFD0342C)
