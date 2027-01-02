package com.simu.app

import android.app.Activity
import android.content.Context
import android.util.AtomicFile
import android.util.Log
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** me without a handle: signed in with Google, but still has to choose a user name. */
data class AccountState(val me: Identity? = null, val busy: Boolean = false, val error: String? = null, val synced: Long = 0, /** New here, and there is no room for new accounts now. */ val full: Boolean = false)

/** Google's account picker; null when the person closes it. */
suspend fun googleToken(activity: Activity): String? = try {
    val option = GetSignInWithGoogleOption.Builder(BuildConfig.GOOGLE_CLIENT).build()
    val r = CredentialManager.create(activity).getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build())
    GoogleIdTokenCredential.createFrom(r.credential.data).idToken
} catch (_: GetCredentialCancellationException) {
    null
}

/** The Sink account on this device: signs in, and keeps the play history and the shared level in step with it. */
class AccountStore(ctx: Context, private val store: Store, accounts: Firebase, own: Firebase) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    /** Not part of Android's backups: the key must stay on the device. */
    private val file = AtomicFile(File(ctx.noBackupFilesDir, "account.json"))
    private val trophies = ctx.assets.open("sink-trophies.json").bufferedReader().use { JSONObject(it.readText()) }.let { o -> o.keys().asSequence().associateWith(o::getInt) }
    private val cloud = SinkAccount(accounts, own, trophies, ::keep)
    private val _state = MutableStateFlow(AccountState(runCatching { Identity.fromJson(file.readFully().decodeToString()) }.getOrNull()))
    val state: StateFlow<AccountState> = _state

    init { _state.value.me?.let { store.elsewhere.value = it.elsewhere } }

    private fun keep(me: Identity) {
        val out = file.startWrite()
        try {
            out.write(me.toJson().encodeToByteArray())
            file.finishWrite(out)
        } catch (e: IOException) {
            file.failWrite(out)
            throw e
        }
        _state.update { it.copy(me = me) }
        store.elsewhere.value = me.elsewhere
    }

    fun signIn(token: suspend () -> String?): Job = work { token()?.let { cloud.signIn(it) }?.let { if (it.complete) settle(it) else look(it) } }
    private fun look(me: Identity) { val room = cloud.room(me); _state.update { it.copy(full = !room) } }
    /** Is there room by now? */
    fun again(): Job = work { _state.value.me?.takeIf { !it.complete }?.let(::look) }

    private var lookedFor = ""
    private var lookedAt = 0L
    /** How long one look counts, in milliseconds. */
    internal var pause = 30_000L

    /**
     * Deleted on the website or by staff while Simu is signed in here: signs out, so that nothing goes up again. True when it did.
     * Everything on the device stays, and nothing is written or deleted online. Only inside [lock].
     */
    private fun gone(me: Identity, anew: Boolean = false): Boolean {
        val t = System.currentTimeMillis()
        if (!anew && lookedFor == me.handle && t - lookedAt in 0 until pause) return false
        lookedFor = me.handle; lookedAt = t
        leave(cloud.removed(me.handle) ?: return false)
        return true
    }
    private fun leave(r: Removed) {
        forget()
        store.settings[LEFT] = if (r.self) "Your account is deleted." else "Your account was deleted."
    }

    /** Before anything is sent: is this account still there? */
    suspend fun look() { lock.withLock { _state.value.me?.takeIf { it.complete }?.let { gone(it) } } }

    fun create(handle: String): Job = work { settle(try { cloud.create(_state.value.me!!, handle) } catch (_: Full) { _state.update { it.copy(full = true) }; return@work }) }

    /** Quietly does nothing when signed out. */
    suspend fun sync() { if (_state.value.me?.complete == true) work { settle(_state.value.me!!) }.join() }

    /** With sign-ins that work now, or null when signed out. again: the last one was refused although it should still work. */
    suspend fun fresh(again: Boolean = false): Identity? = lock.withLock { _state.value.me?.takeIf { it.complete && !gone(it) }?.let { cloud.fresh(if (again) it.copy(google = it.google.copy(token = "")) else it) } }

    fun signOut(): Job = work { forget() }

    private fun forget() {
        file.delete()
        _state.update { it.copy(me = null, synced = 0, full = false) }
        store.elsewhere.value = 0
    }

    private suspend fun settle(me: Identity) {
        if (!me.complete || gone(me, anew = true)) return
        store.takeOwner(me.handle)
        val now = cloud.fresh(me)
        store.merge(cloud.syncStats(now) { store.stats.value })
        _state.update { it.copy(synced = System.currentTimeMillis()) }      // the history is safe; the level is extra
        if (gone(now)) return
        cloud.share(now, store.ownXp())
    }

    private fun work(op: suspend () -> Unit): Job = scope.launch {
        lock.withLock {
            _state.update { it.copy(busy = true, error = null) }
            val error = try {
                op()
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Removed) {
                leave(e)
                null
            } catch (e: Exception) {
                Log.w("Account", e)
                when {
                    e is NameTaken -> "That user name is taken. Try another one."
                    e is NameRefused -> "Simu's storage didn't accept this user name: someone else has it there, or it is on too many devices."
                    e is CloudError && e.reason.contains(Regex("TOKEN|USER_NOT_FOUND|USER_DISABLED")) -> "Your sign-in has run out. Sign out and in again."
                    e is CloudError -> "Your account can't be reached right now. Your play history is saved on this device. Try again later."
                    e is IOException -> "Couldn't reach your account. Your play history is saved on this device and is synced when you're back online."
                    else -> "That didn't work. Try again in a moment."
                }
            }
            _state.update { it.copy(busy = false, error = error) }
        }
    }

    /** LEFT: what to tell the person the next time Simu is on screen. */
    companion object { const val LEFT = "account.left" }
}
