package com.abhinavxt.novelforge.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.BuildConfig
import com.abhinavxt.novelforge.NovelReaderApplication
import com.abhinavxt.novelforge.data.database.AppDatabase
import com.abhinavxt.novelforge.data.sync.E2eResult
import com.abhinavxt.novelforge.data.sync.E2eState
import com.abhinavxt.novelforge.data.sync.HybridClock
import com.abhinavxt.novelforge.data.sync.KeystoreSecretStore
import com.abhinavxt.novelforge.data.LibraryRemover
import com.abhinavxt.novelforge.data.sync.RoomSyncStore
import com.abhinavxt.novelforge.data.sync.SyncCrypto
import com.abhinavxt.novelforge.data.sync.SyncE2e
import com.abhinavxt.novelforge.data.sync.WebDavClient
import com.abhinavxt.novelforge.data.sync.ServerUrlResult
import com.abhinavxt.novelforge.data.sync.SyncEngine
import com.abhinavxt.novelforge.data.sync.SyncHttp
import com.abhinavxt.novelforge.data.sync.SyncOutcome
import com.abhinavxt.novelforge.data.sync.SyncSettings
import com.abhinavxt.novelforge.data.sync.SyncTrigger
import com.abhinavxt.novelforge.data.sync.validateServerUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** Runs one sync. The default calls the engine directly; the lead wires [onSettingsChanged] to the scheduler. */
interface SyncRunner {
    suspend fun syncNow(
        allowRemoteDeletions: Boolean = false,
        allowLocalDeletions: Boolean = false,
        keepLocalBooks: Boolean = false,
    ): SyncOutcome
    fun onSettingsChanged()

    /** The encryption flows. They wipe the arrays they are given. The defaults do nothing, for runners that do not encrypt. */
    suspend fun enableEncryption(pass: CharArray): E2eResult = E2eResult.Stopped(SyncOutcome.NotConfigured)
    suspend fun joinEncryption(pass: CharArray): E2eResult = E2eResult.Stopped(SyncOutcome.NotConfigured)
    suspend fun changePassphrase(pass: CharArray): E2eResult = E2eResult.Stopped(SyncOutcome.NotConfigured)
    suspend fun resetKey(pass: CharArray): E2eResult = E2eResult.Stopped(SyncOutcome.NotConfigured)
    suspend fun turnOffEncryption(): E2eResult = E2eResult.Stopped(SyncOutcome.NotConfigured)
    suspend fun dropKey(): E2eResult = E2eResult.Stopped(SyncOutcome.NotConfigured)
}

class DefaultSyncRunner(private val context: Context) : SyncRunner {
    override suspend fun syncNow(
        allowRemoteDeletions: Boolean,
        allowLocalDeletions: Boolean,
        keepLocalBooks: Boolean,
    ): SyncOutcome = withContext(Dispatchers.IO) {
        SyncEngine.create(context)?.sync(SyncTrigger.Manual, allowRemoteDeletions, allowLocalDeletions, keepLocalBooks) ?: SyncOutcome.NotConfigured
    }

    override fun onSettingsChanged() =
        com.abhinavxt.novelforge.worker.SyncScheduler.onSettingsChanged(context)

    private suspend fun e2e(call: suspend (SyncE2e) -> E2eResult): E2eResult = withContext(Dispatchers.IO) {
        val e = buildE2e() ?: return@withContext E2eResult.Stopped(SyncOutcome.NotConfigured)
        call(e)
    }

    // Same wiring as SyncEngine.create, plus the client the flows need.
    private fun buildE2e(): SyncE2e? {
        val app = context.applicationContext
        val settings = SyncSettings(app, KeystoreSecretStore(app))
        if (!settings.isConfigured) return null
        val base = settings.baseUrl() ?: return null
        val repository = (app as NovelReaderApplication).repository
        val store = RoomSyncStore(AppDatabase.getDatabase(app), LibraryRemover(repository, app))
        val dav = WebDavClient(base, SyncHttp.build(settings))
        val clock = HybridClock(System::currentTimeMillis) { dav.serverDateOffsetMs ?: 0L }
        return SyncE2e(SyncEngine(store, dav, clock, settings), dav, settings)
    }

    override suspend fun enableEncryption(pass: CharArray) = e2e { it.enable(pass) }
    override suspend fun joinEncryption(pass: CharArray) = e2e { it.join(pass) }
    override suspend fun changePassphrase(pass: CharArray) = e2e { it.changePassphrase(pass) }
    override suspend fun resetKey(pass: CharArray) = e2e { it.resetKey(pass) }
    override suspend fun turnOffEncryption() = e2e { it.turnOff() }
    override suspend fun dropKey() = e2e { it.dropKey() }
}

sealed class ProbeResult {
    object Ok : ProbeResult()
    object BadLogin : ProbeResult()
    object NotWebDav : ProbeResult()
    object Unreachable : ProbeResult()
    object CertNotTrusted : ProbeResult()
    data class ServerError(val status: Int) : ProbeResult()
}

/** One harmless request with the entered credentials. Nothing is stored. */
interface ConnectionProber {
    suspend fun probe(url: String, user: String, password: String, pinSha256: String?): ProbeResult
    suspend fun fetchCertificate(url: String): String?
}

class WebDavProber : ConnectionProber {
    override suspend fun probe(url: String, user: String, password: String, pinSha256: String?): ProbeResult =
        withContext(Dispatchers.IO) {
            val base = url.toHttpUrl()
            val builder = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    val req = chain.request()
                    val auth = SyncHttp.authHeaderFor(req.url, base, user, password)
                    chain.proceed(if (auth != null) req.newBuilder().header("Authorization", auth).build() else req)
                }
            val pin = pinSha256?.let(SyncHttp::normalizeFingerprint)
            if (pin != null) {
                val tm = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
                        throw CertificateException("client certificates not supported")

                    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                        val leaf = chain.firstOrNull() ?: throw CertificateException("empty chain")
                        if (!SyncHttp.pinMatches(pin, SyncHttp.fingerprintOf(leaf))) {
                            throw CertificateException("certificate does not match")
                        }
                    }

                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                }
                val ctx = SSLContext.getInstance("TLS")
                ctx.init(null, arrayOf<TrustManager>(tm), SecureRandom())
                builder.sslSocketFactory(ctx.socketFactory, tm)
                builder.hostnameVerifier(HostnameVerifier { host, _ -> host == base.host })
            }
            val body = "<?xml version=\"1.0\"?><propfind xmlns=\"DAV:\"><prop><resourcetype/></prop></propfind>"
                .toRequestBody("application/xml".toMediaType())
            val req = Request.Builder().url(base).method("PROPFIND", body).header("Depth", "0").build()
            try {
                builder.build().newCall(req).execute().use { resp ->
                    when (resp.code) {
                        207 -> ProbeResult.Ok
                        401, 403 -> ProbeResult.BadLogin
                        200, 301, 302, 303, 307, 308, 404, 405, 501 -> ProbeResult.NotWebDav
                        else -> ProbeResult.ServerError(resp.code)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (isCertificateProblem(e)) ProbeResult.CertNotTrusted else ProbeResult.Unreachable
            }
        }

    override suspend fun fetchCertificate(url: String): String? =
        withContext(Dispatchers.IO) { SyncHttp.fetchCertificateSha256(url.toHttpUrl()) }

    private fun isCertificateProblem(e: Throwable): Boolean {
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth < 6) {
            if (t is SSLHandshakeException || t is SSLPeerUnverifiedException || t is CertificateException) return true
            t = t.cause
            depth++
        }
        return false
    }
}

data class SyncMessage(val text: String, val isError: Boolean)

data class SyncUiState(
    val serverUrl: String = "",
    val username: String = "",
    /** What the person is typing now. Cleared after a save; the stored password is never put here. */
    val passwordInput: String = "",
    val passwordSaved: Boolean = false,
    val deviceName: String = "",
    val enabled: Boolean = false,
    /** SHA-256 of the trusted server certificate, colon-separated, or null. */
    val pinnedFingerprint: String? = null,
    val lastSyncTime: Long = 0L,
    val lastResult: String = "",
    val skewWarning: Boolean = false,
    val skippedDevices: List<String> = emptyList(),
    val busy: Boolean = false,
    val urlError: String? = null,
    val message: SyncMessage? = null,
    /** Set while the person is asked whether to trust this certificate fingerprint. */
    val certificatePrompt: String? = null,
    /** Sync is paused: other devices removed this many books (0 = no such pause). Stored, so it survives restarts. */
    val pendingRemoteRemovals: Int = 0,
    /** Sync is paused: this device no longer has this many synced books (0 = no such pause). */
    val pendingLocalRemovals: Int = 0,
    /** True once settings are saved on this device (a server, a user and a password exist). */
    val connected: Boolean = false,
    /** End-to-end encryption state of this device. */
    val e2e: E2eState = E2eState.OFF,
    /** What encryption needs from the person: PassphraseNeeded, EncryptionTurnedOffElsewhere, EncryptionChangeInterrupted, or null. */
    val e2eNeed: SyncOutcome? = null,
    /** Shown inside the passphrase dialogs (weak, mismatch, wrong passphrase). */
    val e2eError: String? = null,
    /** Bumped when an encryption action finished without an error, so the open dialog can close. */
    val e2eDoneTick: Int = 0,
)

class SyncViewModel(
    private val settings: SyncSettings,
    private val runner: SyncRunner,
    private val prober: ConnectionProber,
    private val allowLocalCleartext: Boolean = BuildConfig.DEBUG,
    private val scopeOverride: CoroutineScope? = null,
) : ViewModel() {

    private val scope: CoroutineScope get() = scopeOverride ?: viewModelScope

    private val _state = MutableStateFlow(load())
    val state: StateFlow<SyncUiState> = _state.asStateFlow()

    // A side the person already answered is not asked again; the answer is applied by the next sync.
    private fun unansweredRemote() = if (settings.remoteAnswer != SyncSettings.ANSWER_NONE) 0 else settings.pendingRemoteRemovals
    private fun unansweredLocal() = if (settings.allowLocalRemovals) 0 else settings.pendingLocalRemovals

    private fun load(): SyncUiState = SyncUiState(
        serverUrl = settings.serverUrl,
        username = settings.username,
        passwordSaved = !settings.password.isNullOrEmpty(),
        deviceName = settings.deviceName,
        enabled = settings.enabled,
        pinnedFingerprint = settings.pinnedCertSha256?.let(SyncHttp::normalizeFingerprint)
            ?.chunked(2)?.joinToString(":"),
        lastSyncTime = settings.lastSyncTime,
        lastResult = settings.lastResult,
        skewWarning = settings.lastSkewWarning,
        skippedDevices = settings.lastSkippedDevices,
        pendingRemoteRemovals = unansweredRemote(),
        pendingLocalRemovals = unansweredLocal(),
        connected = settings.isConfigured,
        e2e = settings.e2eState,
        e2eNeed = persistedNeed(),
    )

    /** What a sync, possibly a background one, left for the person; an unfinished enable or turn-off counts too. */
    private fun persistedNeed(): SyncOutcome? = settings.lastNeed
        ?: if (settings.e2eState == E2eState.ENABLING || settings.e2eState == E2eState.DISABLING)
            SyncOutcome.EncryptionChangeInterrupted else null

    /**
     * Fields that sync outcomes change, re-read from settings. Also called when the section is opened:
     * a background sync may have paused sync while nobody was looking.
     */
    fun refreshStatus() = _state.update {
        it.copy(
            lastSyncTime = settings.lastSyncTime,
            lastResult = settings.lastResult,
            skewWarning = settings.lastSkewWarning,
            skippedDevices = settings.lastSkippedDevices,
            pendingRemoteRemovals = unansweredRemote(),
            pendingLocalRemovals = unansweredLocal(),
            e2e = settings.e2eState,
            e2eNeed = persistedNeed(),
        )
    }

    fun onServerUrlChange(v: String) = _state.update { it.copy(serverUrl = v, urlError = null, message = null) }
    fun onUsernameChange(v: String) = _state.update { it.copy(username = v, message = null) }
    fun onPasswordChange(v: String) = _state.update { it.copy(passwordInput = v, message = null) }
    fun onDeviceNameChange(v: String) = _state.update { it.copy(deviceName = v) }
    fun dismissMessage() = _state.update { it.copy(message = null) }

    private fun checkedUrl(): String? {
        return when (val r = validateServerUrl(_state.value.serverUrl, allowLocalCleartext)) {
            is ServerUrlResult.Valid -> r.url
            is ServerUrlResult.Invalid -> {
                _state.update { it.copy(urlError = r.reason, message = null) }
                null
            }
        }
    }

    fun testConnection() {
        val s = _state.value
        if (s.busy) return
        val url = checkedUrl() ?: return
        val password = s.passwordInput.ifEmpty { settings.password.orEmpty() }
        if (s.username.isBlank() || password.isEmpty()) {
            _state.update { it.copy(message = SyncMessage("Enter the username and password for the server.", true)) }
            return
        }
        _state.update { it.copy(busy = true, message = null, certificatePrompt = null) }
        scope.launch {
            val result = try {
                prober.probe(url, s.username.trim(), password, _state.value.pinnedFingerprint)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ProbeResult.Unreachable
            }
            if (result is ProbeResult.CertNotTrusted && _state.value.pinnedFingerprint == null) {
                val fp = try { prober.fetchCertificate(url) } catch (e: Exception) { null }
                if (fp != null) {
                    _state.update {
                        it.copy(
                            busy = false,
                            certificatePrompt = fp,
                            message = SyncMessage(describeProbe(result, false), true),
                        )
                    }
                    return@launch
                }
            }
            val pinned = _state.value.pinnedFingerprint != null
            _state.update {
                it.copy(busy = false, message = SyncMessage(describeProbe(result, pinned), result != ProbeResult.Ok))
            }
        }
    }

    /** The person confirmed the fingerprint shown; remember it and test again. */
    fun trustCertificate() {
        val fp = _state.value.certificatePrompt ?: return
        _state.update { it.copy(pinnedFingerprint = fp, certificatePrompt = null, message = null) }
        testConnection()
    }

    fun declineCertificate() = _state.update { it.copy(certificatePrompt = null) }

    fun forgetCertificate() {
        settings.pinnedCertSha256 = null
        _state.update {
            it.copy(pinnedFingerprint = null, message = SyncMessage("This device no longer trusts that certificate.", false))
        }
    }

    fun save() {
        val s = _state.value
        if (s.busy) return
        val url = checkedUrl() ?: return
        val password = s.passwordInput.ifEmpty { settings.password.orEmpty() }
        if (s.username.isBlank() || password.isEmpty()) {
            _state.update { it.copy(message = SyncMessage("Enter the username and password for the server.", true)) }
            return
        }
        settings.serverUrl = url
        settings.username = s.username.trim()
        if (s.passwordInput.isNotEmpty()) settings.password = s.passwordInput
        settings.pinnedCertSha256 = s.pinnedFingerprint
        if (s.deviceName.isNotBlank()) settings.deviceName = s.deviceName.trim()
        settings.enabled = true
        _state.update {
            it.copy(
                serverUrl = url,
                username = s.username.trim(),
                passwordInput = "",
                passwordSaved = true,
                deviceName = settings.deviceName,
                enabled = true,
                connected = true,
                urlError = null,
            )
        }
        runner.onSettingsChanged()
        runSync()
    }

    fun syncNow() {
        if (_state.value.busy) return
        runSync()
    }

    fun setEnabled(on: Boolean) {
        if (!settings.isConfigured) return
        settings.enabled = on
        _state.update { it.copy(enabled = on) }
        runner.onSettingsChanged()
    }

    /** "Remove here": follow the other devices' removals. Answers only the remote side. */
    fun removeHere() {
        if (_state.value.pendingRemoteRemovals == 0 || _state.value.busy) return
        runSync(allowRemoteDeletions = true)
    }

    /** "Keep them": the books stay and are announced again to the other devices. */
    fun keepThem() {
        if (_state.value.pendingRemoteRemovals == 0 || _state.value.busy) return
        runSync(keepLocalBooks = true)
    }

    /** "Remove everywhere": this device's missing books are removed from the other devices too. */
    fun removeEverywhere() {
        if (_state.value.pendingLocalRemovals == 0 || _state.value.busy) return
        runSync(allowLocalDeletions = true)
    }

    fun enableEncryption(pass: CharArray, confirm: CharArray) =
        runE2e(pass, confirm, "Encryption is on. Your synced data is now encrypted.") { runner.enableEncryption(pass) }

    /** Enter the passphrase of a folder another device encrypted. */
    fun joinEncryption(pass: CharArray) =
        runE2e(pass, null, "Unlocked. Syncing is encrypted on this device.") { runner.joinEncryption(pass) }

    fun changePassphrase(pass: CharArray, confirm: CharArray) =
        runE2e(pass, confirm, "Passphrase changed. Your other devices keep working.") { runner.changePassphrase(pass) }

    fun resetKey(pass: CharArray, confirm: CharArray) =
        runE2e(pass, confirm, "Key reset. Your other devices must enter the new passphrase.") { runner.resetKey(pass) }

    fun turnOffEncryption() =
        runE2e(null, null, "Encryption is off. Your synced data is stored unencrypted again.") { runner.turnOffEncryption() }

    /** "Sync without encryption" / cancel: leave encryption on this device without touching the server. */
    fun dropEncryption() =
        runE2e(null, null, "This device syncs without encryption.") { runner.dropKey() }

    /** "Keep paused": hide the card; the next sync shows it again. */
    fun keepPaused() = _state.update { it.copy(e2eNeed = null) }

    fun clearE2eError() = _state.update { it.copy(e2eError = null) }

    private fun runE2e(pass: CharArray?, confirm: CharArray?, doneText: String, call: suspend () -> E2eResult) {
        if (_state.value.busy) { pass?.fill('\u0000'); confirm?.fill('\u0000'); return }
        if (confirm != null && !confirm.contentEquals(pass)) {
            pass?.fill('\u0000'); confirm.fill('\u0000')
            _state.update { it.copy(e2eError = "The passphrases do not match.") }
            return
        }
        confirm?.fill('\u0000')
        if (pass != null && confirm != null && !SyncCrypto.isValidPassphrase(pass)) {
            pass.fill('\u0000')
            _state.update { it.copy(e2eError = WEAK) }
            return
        }
        _state.update { it.copy(busy = true, message = null, e2eError = null) }
        scope.launch {
            val r = try {
                call()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                E2eResult.Stopped(SyncOutcome.Failed("Encryption change failed"))
            } finally {
                pass?.fill('\u0000')
            }
            val prevNeed = _state.value.e2eNeed
            refreshStatus()
            _state.update { st ->
                val base = st.copy(busy = false, e2e = settings.e2eState)
                when (r) {
                    is E2eResult.Done -> base.copy(
                        e2eNeed = null,
                        message = r.sync?.takeIf { it !is SyncOutcome.Success }?.let(::describeOutcome) ?: SyncMessage(doneText, false),
                        e2eDoneTick = st.e2eDoneTick + 1,
                    )
                    is E2eResult.Stopped -> base.copy(
                        e2eNeed = r.outcome.takeIf { it.needsPerson() } ?: prevNeed,
                        message = describeOutcome(r.outcome),
                        e2eDoneTick = st.e2eDoneTick + 1,
                    )
                    E2eResult.WeakPassphrase -> base.copy(e2eError = WEAK)
                    E2eResult.WrongPassphrase -> base.copy(e2eError = "Wrong passphrase")
                    E2eResult.AlreadyEncrypted -> base.copy(
                        e2eNeed = SyncOutcome.PassphraseNeeded(),
                        message = SyncMessage("Another device already encrypted this sync folder. Enter its passphrase.", true),
                        e2eDoneTick = st.e2eDoneTick + 1,
                    )
                    E2eResult.NotEncrypted -> base.copy(
                        e2eNeed = null,
                        message = SyncMessage("This sync folder is not encrypted.", true),
                        e2eDoneTick = st.e2eDoneTick + 1,
                    )
                }
            }
        }
    }

    fun disconnect() {
        scope.launch {
            // clear() touches the Keystore and commits preferences: not on the main thread.
            withContext(Dispatchers.IO) {
                settings.enabled = false
                settings.clear()
            }
            _state.value = load().copy(
                message = SyncMessage(
                    "Sync is off and the saved login is removed from this device. Nothing was deleted on the server or on your other devices.",
                    false,
                ),
            )
            runner.onSettingsChanged()
        }
    }

    private fun runSync(
        allowRemoteDeletions: Boolean = false,
        allowLocalDeletions: Boolean = false,
        keepLocalBooks: Boolean = false,
    ) {
        _state.update { it.copy(busy = true, message = null) }
        scope.launch {
            val outcome = try {
                runner.syncNow(allowRemoteDeletions, allowLocalDeletions, keepLocalBooks)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SyncOutcome.Failed("Sync failed")
            }
            refreshStatus()
            _state.update {
                it.copy(
                    busy = false,
                    message = describeOutcome(outcome),
                    // The engine stores the counts; this only covers a runner that did not.
                    pendingRemoteRemovals = if (outcome is SyncOutcome.GuardTripped && outcome.fromRemote && it.pendingRemoteRemovals == 0)
                        outcome.count else it.pendingRemoteRemovals,
                    pendingLocalRemovals = if (outcome is SyncOutcome.GuardTripped && !outcome.fromRemote && it.pendingLocalRemovals == 0)
                        outcome.count else it.pendingLocalRemovals,
                    e2e = settings.e2eState,
                    e2eNeed = if (outcome.needsPerson()) outcome else if (outcome is SyncOutcome.Success) null else it.e2eNeed,
                    skewWarning = (outcome as? SyncOutcome.Success)?.skewWarning ?: it.skewWarning,
                    skippedDevices = (outcome as? SyncOutcome.Success)?.skippedDevices ?: it.skippedDevices,
                )
            }
        }
    }

    class Factory(context: Context) : ViewModelProvider.Factory {
        private val app = context.applicationContext

        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            SyncViewModel(SyncSettings(app, KeystoreSecretStore(app)), DefaultSyncRunner(app), WebDavProber()) as T
    }

    companion object {
        private const val WEAK = "Use at least 12 characters. 4 or more random words work well."

        private fun SyncOutcome.needsPerson() = this is SyncOutcome.PassphraseNeeded ||
            this === SyncOutcome.EncryptionTurnedOffElsewhere || this === SyncOutcome.EncryptionChangeInterrupted

        fun describeProbe(r: ProbeResult, pinned: Boolean): String = when (r) {
            ProbeResult.Ok -> "Connected. The server accepted the login."
            ProbeResult.BadLogin -> "The server rejected the username or password."
            ProbeResult.NotWebDav ->
                "That address is not a WebDAV folder. Check the path; for Nextcloud it ends in remote.php/dav/files/YOUR-NAME/."
            ProbeResult.Unreachable -> "Could not reach the server. Check the address and your connection."
            ProbeResult.CertNotTrusted ->
                if (pinned) "The server's certificate is not the one you trusted. It may have been renewed."
                else "This phone does not trust the server's certificate."
            is ProbeResult.ServerError -> "The server answered with an error (${r.status})."
        }

        fun describeOutcome(o: SyncOutcome): SyncMessage = when (o) {
            is SyncOutcome.Success -> SyncMessage(
                if (o.applied == 0) "Synced. Nothing new from your other devices."
                else "Synced. ${o.applied} ${if (o.applied == 1) "change" else "changes"} from your other devices.",
                false,
            )
            SyncOutcome.NotConfigured -> SyncMessage("Sync is not set up on this device.", true)
            SyncOutcome.AuthFailed -> SyncMessage("The server rejected the username or password.", true)
            is SyncOutcome.ServerUnreachable ->
                SyncMessage("Could not reach the server. Check the address and your connection.", true)
            is SyncOutcome.ServerError -> SyncMessage("The server answered with an error (${o.status}).", true)
            is SyncOutcome.GuardTripped -> SyncMessage("Sync is paused. Nothing was changed.", true)
            is SyncOutcome.ServerFormatTooNew ->
                SyncMessage("This server folder was written by a newer NovelForge. Update NovelForge to sync.", true)
            is SyncOutcome.PassphraseNeeded -> SyncMessage(
                if (o.keyChanged) "The encryption key was changed on another device. Enter the current passphrase."
                else "This sync folder is encrypted. Enter your current passphrase to confirm and keep syncing on this device.",
                true,
            )
            SyncOutcome.EncryptionTurnedOffElsewhere ->
                SyncMessage("Encryption was turned off on another device. Sync is paused.", true)
            SyncOutcome.EncryptionChangeInterrupted ->
                SyncMessage("Turning encryption on or off did not finish. Open Sync settings to finish it.", true)
            SyncOutcome.Busy -> SyncMessage("Another sync is already running.", false)
            is SyncOutcome.Failed -> SyncMessage(o.message, true)
        }
    }
}
