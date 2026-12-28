package com.scott.walkie

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

data class UiState(
    val stage: Stage = Stage.BOOTING,
    val serverUrl: String = "",
    val config: ServerConfig? = null,
    val token: String? = null,
    val user: User? = null,
    val authMode: AuthMode = AuthMode.LOGIN,
    val authLoading: Boolean = false,
    val authError: String? = null,
    val verifySending: Boolean = false,
    val verifyInfo: String? = null,
    val devVerifyToken: String? = null,
    val pendingGoogleToken: String? = null,
    val pendingGoogleProfile: PendingGoogleProfile? = null,
    val screen: AppScreen = AppScreen.MAIN,
    val friends: List<Peer> = emptyList(),
    val recent: List<Peer> = emptyList(),
    val blocks: List<Peer> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<Peer> = emptyList(),
    val searching: Boolean = false,
    val selected: Peer? = null,
    val wsConnected: Boolean = false,
    val ptt: PttState = PttState.Idle,
    val profileBusy: Boolean = false,
    val profileError: String? = null,
    val profileMessage: String? = null,
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val prefs = appContext.getSharedPreferences("walkie_prefs", Context.MODE_PRIVATE)
    private val audio = AudioEngine(appContext)

    private val _state = MutableStateFlow(
        UiState(
            serverUrl = prefs.getString("server_url", null) ?: BuildConfig.DEFAULT_SERVER_URL,
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()
    val events = MutableSharedFlow<String?>(extraBufferCapacity = 16)

    private var api: ApiClient? = null
    private var socket: SocketClient? = null
    private var foreground = true
    private var socketWanted = false
    private var sessionRefreshInProgress = false
    private var pttPressHeld = false
    private var reconnectJob: Job? = null
    private var searchJob: Job? = null

    init {
        boot()
    }

    private fun boot() {
        viewModelScope.launch {
            val url = _state.value.serverUrl
            api = ApiClient(url)
            try {
                val config = api!!.config()
                _state.update { it.copy(config = config) }
            } catch (error: ApiException) {
                _state.update { it.copy(authError = error.message) }
            }
            val savedToken = prefs.getString("token", null)
            if (savedToken == null) {
                _state.update { it.copy(stage = Stage.AUTH) }
                return@launch
            }
            try {
                val user = api!!.me(savedToken)
                _state.update { it.copy(token = savedToken, user = user) }
                if (user.emailVerified) enterMain()
                else _state.update { it.copy(stage = Stage.VERIFY, verifyInfo = "Confirm your email to finish setting up your account.") }
            } catch (error: ApiException) {
                if (error.status == 401) prefs.edit().remove("token").apply()
                _state.update { it.copy(stage = Stage.AUTH, authError = error.message) }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Authentication
    // -------------------------------------------------------------------------

    fun setAuthError(message: String?) {
        _state.update { it.copy(authError = message, authLoading = false) }
    }

    fun showMessage(message: String) {
        events.tryEmit(message)
    }

    fun switchAuthMode(mode: AuthMode) {
        _state.update {
            it.copy(
                authMode = mode,
                authError = null,
                authLoading = false,
                pendingGoogleToken = if (mode == AuthMode.GOOGLE_USERNAME) it.pendingGoogleToken else null,
                pendingGoogleProfile = if (mode == AuthMode.GOOGLE_USERNAME) it.pendingGoogleProfile else null,
            )
        }
    }

    fun signUp(
        name: String,
        email: String,
        phone: String,
        username: String,
        password: String,
        confirmPassword: String,
    ) {
        if (_state.value.authLoading) return
        if (password != confirmPassword) {
            _state.update { it.copy(authError = "Passwords do not match.") }
            return
        }
        _state.update { it.copy(authLoading = true, authError = null) }
        viewModelScope.launch {
            try {
                val result = api!!.signUp(name, email, phone, username, password, confirmPassword)
                onAuthResult(result)
            } catch (error: ApiException) {
                _state.update { it.copy(authLoading = false, authError = error.message) }
            }
        }
    }

    fun login(email: String, password: String) {
        if (_state.value.authLoading) return
        if (email.isBlank() || password.isBlank()) {
            _state.update { it.copy(authError = "Enter your email and password.") }
            return
        }
        _state.update { it.copy(authLoading = true, authError = null) }
        viewModelScope.launch {
            try {
                onAuthResult(api!!.login(email.trim(), password))
            } catch (error: ApiException) {
                _state.update { it.copy(authLoading = false, authError = error.message) }
            }
        }
    }

    fun signInWithGoogle(idToken: String, phoneNumber: String? = null) {
        if (_state.value.authLoading) return
        _state.update { it.copy(authLoading = true, authError = null) }
        viewModelScope.launch {
            try {
                val result = api!!.googleAuth(idToken, phoneNumber = phoneNumber, username = null)
                if (result.needsUsername) {
                    _state.update {
                        it.copy(
                            authLoading = false,
                            authError = null,
                            authMode = AuthMode.GOOGLE_USERNAME,
                            pendingGoogleToken = result.pendingToken,
                            pendingGoogleProfile = result.profile,
                        )
                    }
                } else {
                    onAuthResult(result)
                }
            } catch (error: ApiException) {
                _state.update { it.copy(authLoading = false, authError = error.message) }
            }
        }
    }

    fun completeGoogleUsername(username: String) {
        if (_state.value.authLoading) return
        val pending = _state.value.pendingGoogleToken ?: return
        _state.update { it.copy(authLoading = true, authError = null) }
        viewModelScope.launch {
            try {
                onAuthResult(api!!.googleComplete(pending, username))
            } catch (error: ApiException) {
                _state.update { it.copy(authLoading = false, authError = error.message) }
            }
        }
    }

    private fun onAuthResult(result: AuthResult) {
        val token = result.token
        val user = result.user
        if (token == null || user == null) {
            _state.update {
                it.copy(authLoading = false, authError = "The server sent an unexpected reply. Try again.")
            }
            return
        }
        prefs.edit().putString("token", token).apply()
        _state.update {
            it.copy(
                token = token,
                user = user,
                authLoading = false,
                authError = null,
                pendingGoogleToken = null,
                pendingGoogleProfile = null,
                authMode = AuthMode.LOGIN,
            )
        }
        if (user.emailVerified) {
            enterMain()
        } else {
            val info = when {
                result.emailSent -> "We sent a confirmation link to ${user.email}. Open it, then tap I confirmed my email."
                result.devVerificationToken != null -> "Email sending is not set up on the server yet. Tap Confirm email now below."
                else -> "We could not send the confirmation email. Tap Resend email to try again."
            }
            _state.update {
                it.copy(stage = Stage.VERIFY, verifyInfo = info, devVerifyToken = result.devVerificationToken)
            }
        }
    }

    fun resendVerification() {
        if (_state.value.verifySending) return
        val token = _state.value.token ?: return
        _state.update { it.copy(verifySending = true) }
        viewModelScope.launch {
            try {
                val result = api!!.resendVerification(token)
                _state.update {
                    it.copy(
                        verifySending = false,
                        devVerifyToken = result.devVerificationToken,
                        verifyInfo = when {
                            result.emailSent -> "A new confirmation email was sent to ${it.user?.email.orEmpty()}."
                            result.devVerificationToken != null -> "Email sending is not set up on the server yet. Tap Confirm email now below."
                            else -> "The confirmation email could not be sent. Try again later."
                        },
                    )
                }
            } catch (error: ApiException) {
                _state.update { it.copy(verifySending = false) }
                events.tryEmit(error.message)
            }
        }
    }

    fun confirmEmailWithDevToken() {
        val token = _state.value.token ?: return
        val devToken = _state.value.devVerifyToken ?: return
        viewModelScope.launch {
            try {
                api!!.verifyEmail(devToken)
                val fresh = api!!.me(token)
                _state.update { it.copy(user = fresh, devVerifyToken = null) }
                events.tryEmit("Email confirmed.")
                enterMain()
            } catch (error: ApiException) {
                events.tryEmit(error.message)
            }
        }
    }

    fun checkEmailConfirmed() {
        val token = _state.value.token ?: return
        _state.update { it.copy(verifySending = true) }
        viewModelScope.launch {
            try {
                val fresh = api!!.me(token)
                _state.update { it.copy(user = fresh, verifySending = false) }
                if (fresh.emailVerified) enterMain()
                else events.tryEmit("Not confirmed yet. Open the link in your email first.")
            } catch (error: ApiException) {
                _state.update { it.copy(verifySending = false) }
                events.tryEmit(error.message)
            }
        }
    }

    private fun normalizeServerUrl(raw: String): String {
        var value = raw.trim().trimEnd('/')
        if (value.isBlank()) throw IllegalArgumentException("Enter a server address.")
        if (!value.startsWith("http://", ignoreCase = true) && !value.startsWith("https://", ignoreCase = true)) {
            value = "https://$value"
        }
        val parsed = value.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Enter a valid server address, for example https://walkie-server.onrender.com.")
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty() || parsed.query != null ||
            parsed.fragment != null || parsed.encodedPath != "/"
        ) {
            throw IllegalArgumentException("Enter only the server address, for example https://walkie-server.onrender.com.")
        }
        if (parsed.scheme == "http" && !isLocalHost(parsed.host)) {
            throw IllegalArgumentException("Use an https:// address. Plain http:// is only for local testing.")
        }
        return parsed.toString().trimEnd('/')
    }

    private fun isLocalHost(host: String): Boolean {
        if (host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2" || host == "::1") return true
        if (host.startsWith("10.") || host.startsWith("192.168.")) return true
        return Regex("^172\\.(1[6-9]|2[0-9]|3[01])\\.").containsMatchIn(host)
    }

    fun saveServerUrl(raw: String) {
        val url = try {
            normalizeServerUrl(raw)
        } catch (error: IllegalArgumentException) {
            _state.update { it.copy(authError = error.message ?: "Enter a valid server address.") }
            return
        }
        prefs.edit().putString("server_url", url).remove("token").apply()
        socketWanted = false
        sessionRefreshInProgress = false
        pttPressHeld = false
        reconnectJob?.cancel()
        socket?.disconnect()
        audio.stopAll()
        api = ApiClient(url)
        _state.update {
            UiState(serverUrl = url, stage = Stage.AUTH, authMode = AuthMode.LOGIN)
        }
        viewModelScope.launch {
            try {
                val config = api!!.config()
                _state.update { it.copy(config = config) }
            } catch (error: ApiException) {
                _state.update { it.copy(authError = error.message) }
            }
        }
    }

    fun signOut() {
        signOutInternal()
    }

    private fun signOutWithMessage(message: String?) {
        signOutInternal()
        events.tryEmit(message ?: "Your session has ended. Sign in again.")
    }

    private fun signOutInternal() {
        val current = _state.value
        socketWanted = false
        sessionRefreshInProgress = false
        reconnectJob?.cancel()
        searchJob?.cancel()
        socket?.disconnect()
        audio.stopAll()
        pttPressHeld = false
        prefs.edit().remove("token").apply()
        _state.value = UiState(
            serverUrl = current.serverUrl,
            config = current.config,
            stage = Stage.AUTH,
            authMode = AuthMode.LOGIN,
        )
    }

    private fun enterMain() {
        _state.update {
            it.copy(
                stage = Stage.MAIN,
                screen = AppScreen.MAIN,
                authLoading = false,
                authError = null,
                authMode = AuthMode.LOGIN,
                pendingGoogleToken = null,
                pendingGoogleProfile = null,
                verifyInfo = null,
                devVerifyToken = null,
                searchQuery = "",
                searchResults = emptyList(),
                searching = false,
                selected = null,
                ptt = PttState.Idle,
            )
        }
        loadContacts(silent = true)
        loadBlocks(silent = true)
        connectSocket()
    }

    // -------------------------------------------------------------------------
    // Lifecycle and WebSocket
    // -------------------------------------------------------------------------

    fun onForeground(value: Boolean) {
        foreground = value
        if (value) {
            if (_state.value.stage == Stage.MAIN && _state.value.token != null) connectSocket()
        } else {
            stopPttLocally()
            socketWanted = false
            reconnectJob?.cancel()
            socket?.disconnect()
            _state.update { it.copy(wsConnected = false) }
        }
    }

    private fun connectSocket() {
        if (!foreground) return
        val token = _state.value.token ?: return
        val url = _state.value.serverUrl
        if (socket == null) {
            socket = SocketClient(
                onJson = { json -> viewModelScope.launch { handleSocketJson(json) } },
                onAudio = { bytes -> if (_state.value.ptt is PttState.Listening) audio.playFrame(bytes) },
                onClosed = { viewModelScope.launch { handleSocketClosed() } },
            )
        }
        socketWanted = true
        reconnectJob?.cancel()
        if (socket?.connect(url, token) != true) handleSocketClosed()
    }

    private fun handleSocketClosed() {
        _state.update { it.copy(wsConnected = false) }
        val ptt = _state.value.ptt
        if (ptt !is PttState.Idle) {
            audio.stopAll()
            _state.update { it.copy(ptt = PttState.Idle) }
        }
        if (!socketWanted || !foreground || _state.value.stage != Stage.MAIN || sessionRefreshInProgress) return
        reconnectJob?.cancel()
        reconnectJob = viewModelScope.launch {
            delay(1500)
            if (socketWanted && foreground && _state.value.stage == Stage.MAIN && !sessionRefreshInProgress) {
                val token = _state.value.token ?: return@launch
                if (socket?.connect(_state.value.serverUrl, token) != true) handleSocketClosed()
            }
        }
    }

    private suspend fun handleSocketJson(json: JSONObject) {
        when (json.str("type")) {
            "auth_ok" -> {
                _state.update { it.copy(wsConnected = true) }
                loadContacts(silent = true)
            }
            "auth_error" -> {
                socketWanted = false
                signOutWithMessage(json.str("message").ifBlank { "Your session has ended. Sign in again." })
            }
            "presence" -> updatePeerOnline(json.str("userId"), json.optBoolean("online", false))
            "directory_changed" -> {
                loadContacts(silent = true)
                if (_state.value.screen == AppScreen.BLOCKED) loadBlocks(silent = true)
                val query = _state.value.searchQuery.trim()
                if (query.length >= 2) runSearch(query, silent = true)
            }
            "ptt_started" -> handlePttStarted(json)
            "incoming_ptt" -> handleIncomingPtt(json)
            "ptt_denied" -> handlePttDenied(json)
            "ptt_ended" -> handlePttEnded(json)
            else -> Unit
        }
    }

    private fun findPeer(id: String): Peer? {
        val current = _state.value
        return current.friends.firstOrNull { it.id == id }
            ?: current.recent.firstOrNull { it.id == id }
            ?: current.selected?.takeIf { it.id == id }
            ?: current.searchResults.firstOrNull { it.id == id }
    }

    private fun handlePttStarted(json: JSONObject) {
        val callId = json.str("callId")
        val peerId = json.str("to")
        if (!pttPressHeld) {
            // The finger lifted before the server confirmed the call. Release at once.
            socket?.sendJson(JSONObject().put("type", "ptt_stop").put("callId", callId))
            return
        }
        val currentPeer = findPeer(peerId)
        val eventPeer = json.optJSONObject("peer")?.let {
            Peer(
                id = it.str("id"),
                username = it.str("username"),
                name = it.str("name"),
                online = true,
                isFriend = currentPeer?.isFriend ?: false,
            )
        }
        val peer = (currentPeer ?: eventPeer)?.copy(online = true)
        _state.update {
            it.copy(
                selected = if (peer != null) peer else it.selected,
                ptt = PttState.Transmitting(callId, peerId),
            )
        }
        val started = audio.startCapture { frame ->
            if (_state.value.ptt is PttState.Transmitting) socket?.sendAudio(frame)
        }
        if (!started) {
            socket?.sendJson(JSONObject().put("type", "ptt_stop").put("callId", callId))
            audio.stopCapture()
            _state.update { it.copy(ptt = PttState.Idle) }
            events.tryEmit("Microphone is not available. Check the permission and try again.")
        }
    }

    private fun handleIncomingPtt(json: JSONObject) {
        val callId = json.str("callId")
        val from = json.optJSONObject("from") ?: return
        val peerId = from.str("id")
        val existing = findPeer(peerId)
        val caller = (existing ?: Peer(
            id = peerId,
            username = from.str("username"),
            name = from.str("name"),
            online = true,
            isFriend = _state.value.friends.any { it.id == peerId },
        )).copy(online = true)
        audio.stopCapture()
        _state.update { it.copy(selected = caller, ptt = PttState.Listening(callId, peerId)) }
        if (_state.value.screen != AppScreen.MAIN) {
            events.tryEmit("@${caller.username} is talking on push-to-talk.")
        }
        if (!audio.startPlayback()) {
            events.tryEmit("Audio playback is not available on this phone.")
        }
    }

    private fun handlePttDenied(json: JSONObject) {
        val reason = json.str("reason")
        val message = json.str("message").ifBlank { "Cannot talk right now." }
        val peerId = json.str("to").ifBlank { _state.value.selected?.id.orEmpty() }
        if (reason == "offline" && peerId.isNotBlank()) updatePeerOnline(peerId, false)
        if (reason == "unverified") {
            checkEmailConfirmed()
            return
        }
        events.tryEmit(message)
    }

    private fun handlePttEnded(json: JSONObject) {
        val callId = json.str("callId")
        when (val ptt = _state.value.ptt) {
            is PttState.Transmitting -> if (ptt.callId == callId) {
                audio.stopCapture()
                _state.update { it.copy(ptt = PttState.Idle) }
            }
            is PttState.Listening -> if (ptt.callId == callId) {
                audio.stopPlayback()
                _state.update { it.copy(ptt = PttState.Idle) }
            }
            PttState.Idle -> Unit
        }
    }

    private fun stopPttLocally() {
        pttPressHeld = false
        when (val ptt = _state.value.ptt) {
            is PttState.Transmitting -> {
                socket?.sendJson(JSONObject().put("type", "ptt_stop").put("callId", ptt.callId))
            }
            is PttState.Listening -> Unit
            PttState.Idle -> Unit
        }
        audio.stopAll()
        _state.update { it.copy(ptt = PttState.Idle) }
    }

    // -------------------------------------------------------------------------
    // Search, friends, blocks
    // -------------------------------------------------------------------------

    fun onSearchQueryChange(value: String) {
        _state.update { it.copy(searchQuery = value) }
        searchJob?.cancel()
        val query = value.trim()
        if (query.length < 2) {
            _state.update { it.copy(searchResults = emptyList(), searching = false) }
            return
        }
        searchJob = viewModelScope.launch {
            delay(300)
            runSearch(query, silent = false)
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        _state.update { it.copy(searchQuery = "", searchResults = emptyList(), searching = false) }
    }

    private suspend fun runSearch(query: String, silent: Boolean) {
        val token = _state.value.token ?: return
        if (!silent) _state.update { it.copy(searching = true) }
        try {
            val results = api!!.search(token, query)
            if (_state.value.token != token) return
            if (silent && _state.value.searchQuery.trim() != query) return
            _state.update { it.copy(searchResults = results, searching = false) }
        } catch (error: ApiException) {
            _state.update { it.copy(searching = false) }
            if (error.status == 401) signOutWithMessage(error.message) else if (!silent) events.tryEmit(error.message)
        }
    }

    fun chatWith(peer: Peer) {
        if (_state.value.ptt !is PttState.Idle) {
            events.tryEmit("Finish the current call first.")
            return
        }
        searchJob?.cancel()
        _state.update {
            it.copy(
                selected = peer,
                searchQuery = "",
                searchResults = emptyList(),
                searching = false,
                screen = AppScreen.MAIN,
                profileError = null,
                profileMessage = null,
            )
        }
    }

    fun selectPeer(peer: Peer) {
        if (_state.value.ptt !is PttState.Idle) {
            events.tryEmit("Finish the current call first.")
            return
        }
        _state.update { it.copy(selected = peer) }
    }

    private suspend fun removeFriendRequest(token: String, peer: Peer) {
        api!!.removeFriend(token, peer.id)
        _state.update { s ->
            s.copy(
                friends = s.friends.filterNot { it.id == peer.id },
                searchResults = s.searchResults.map { if (it.id == peer.id) it.copy(isFriend = false) else it },
                selected = s.selected?.let { if (it.id == peer.id) it.copy(isFriend = false) else it },
            )
        }
        events.tryEmit("Friend removed")
        loadContacts(silent = true)
    }

    fun toggleFriend(peer: Peer) {
        val token = _state.value.token ?: return
        viewModelScope.launch {
            try {
                if (peer.isFriend) {
                    removeFriendRequest(token, peer)
                } else {
                    val friend = api!!.addFriend(token, peer.id)
                    _state.update { s ->
                        s.copy(
                            friends = (s.friends.filterNot { it.id == friend.id } + friend)
                                .sortedWith(compareByDescending<Peer> { it.online }.thenBy { it.username.lowercase() }),
                            recent = s.recent.filterNot { it.id == peer.id },
                            searchResults = s.searchResults.map { if (it.id == peer.id) it.copy(isFriend = true, online = friend.online) else it },
                            selected = s.selected?.let { if (it.id == peer.id) it.copy(isFriend = true) else it },
                        )
                    }
                    events.tryEmit("Friends added")
                    loadContacts(silent = true)
                }
            } catch (error: ApiException) {
                if (error.status == 401) signOutWithMessage(error.message) else events.tryEmit(error.message)
            }
        }
    }

    fun removeFriend(peer: Peer) {
        val token = _state.value.token ?: return
        viewModelScope.launch {
            try {
                removeFriendRequest(token, peer)
            } catch (error: ApiException) {
                if (error.status == 401) signOutWithMessage(error.message) else events.tryEmit(error.message)
            }
        }
    }

    fun blockUser(peer: Peer) {
        val token = _state.value.token ?: return
        viewModelScope.launch {
            try {
                api!!.block(token, peer.id)
                _state.update { s ->
                    s.copy(
                        friends = s.friends.filterNot { it.id == peer.id },
                        recent = s.recent.filterNot { it.id == peer.id },
                        searchResults = s.searchResults.filterNot { it.id == peer.id },
                        blocks = (s.blocks.filterNot { it.id == peer.id } + peer.copy(isFriend = false)),
                        selected = if (s.selected?.id == peer.id) null else s.selected,
                    )
                }
                events.tryEmit("User blocked")
                loadContacts(silent = true)
                loadBlocks(silent = true)
            } catch (error: ApiException) {
                if (error.status == 401) signOutWithMessage(error.message) else events.tryEmit(error.message)
            }
        }
    }

    fun unblockUser(peer: Peer) {
        val token = _state.value.token ?: return
        viewModelScope.launch {
            try {
                api!!.unblock(token, peer.id)
                _state.update { s -> s.copy(blocks = s.blocks.filterNot { it.id == peer.id }) }
                events.tryEmit("User unblocked")
                loadBlocks(silent = true)
            } catch (error: ApiException) {
                if (error.status == 401) signOutWithMessage(error.message) else events.tryEmit(error.message)
            }
        }
    }

    private fun loadContacts(silent: Boolean = false) {
        val token = _state.value.token ?: return
        if (_state.value.stage != Stage.MAIN) return
        viewModelScope.launch {
            try {
                val contacts = api!!.contacts(token)
                if (_state.value.token != token || _state.value.stage != Stage.MAIN) return@launch
                val sortedFriends = contacts.friends.sortedWith(
                    compareByDescending<Peer> { it.online }.thenBy { it.username.lowercase() },
                )
                _state.update { s ->
                    val selected = s.selected?.let { sel ->
                        val fresh = sortedFriends.firstOrNull { it.id == sel.id } ?: contacts.recent.firstOrNull { it.id == sel.id }
                        if (fresh != null) sel.copy(online = fresh.online, isFriend = fresh.isFriend) else sel
                    }
                    s.copy(friends = sortedFriends, recent = contacts.recent, selected = selected)
                }
            } catch (error: ApiException) {
                if (error.status == 401) signOutWithMessage(error.message) else if (!silent) events.tryEmit(error.message)
            }
        }
    }

    private fun loadBlocks(silent: Boolean = false) {
        val token = _state.value.token ?: return
        if (_state.value.stage != Stage.MAIN) return
        viewModelScope.launch {
            try {
                val blocks = api!!.blocks(token)
                if (_state.value.token != token || _state.value.stage != Stage.MAIN) return@launch
                _state.update { it.copy(blocks = blocks) }
            } catch (error: ApiException) {
                if (error.status == 401) signOutWithMessage(error.message) else if (!silent) events.tryEmit(error.message)
            }
        }
    }

    private fun updatePeerOnline(id: String, online: Boolean) {
        if (id.isBlank()) return
        _state.update { s ->
            val friends = s.friends.map { if (it.id == id) it.copy(online = online) else it }
                .sortedWith(compareByDescending<Peer> { it.online }.thenBy { it.username.lowercase() })
            val recent = s.recent.map { if (it.id == id) it.copy(online = online) else it }
            val results = s.searchResults.map { if (it.id == id) it.copy(online = online) else it }
            val selected = s.selected?.let { if (it.id == id) it.copy(online = online) else it }
            s.copy(friends = friends, recent = recent, searchResults = results, selected = selected)
        }
    }

    fun refreshLists() {
        loadContacts(silent = false)
        loadBlocks(silent = false)
        events.tryEmit("Lists refreshed")
    }

    // -------------------------------------------------------------------------
    // Navigation and profile
    // -------------------------------------------------------------------------

    fun openScreen(screen: AppScreen) {
        _state.update { it.copy(screen = screen, profileError = null, profileMessage = null) }
        when (screen) {
            AppScreen.PROFILE -> refreshProfile(showError = false)
            AppScreen.FRIENDS -> loadContacts(silent = true)
            AppScreen.BLOCKED -> loadBlocks(silent = true)
            AppScreen.MAIN -> Unit
        }
    }

    fun refreshProfile(showError: Boolean = true) {
        val token = _state.value.token ?: return
        viewModelScope.launch {
            try {
                val user = api!!.me(token)
                _state.update { it.copy(user = user) }
            } catch (error: ApiException) {
                if (error.status == 401) signOutWithMessage(error.message) else if (showError) events.tryEmit(error.message)
            }
        }
    }

    fun requestEmailChange(newEmail: String, password: String) {
        if (_state.value.profileBusy) return
        val token = _state.value.token ?: return
        _state.update { it.copy(profileBusy = true, profileError = null, profileMessage = null) }
        viewModelScope.launch {
            try {
                val result = api!!.requestEmailChange(token, newEmail.trim(), password)
                if (result.devVerificationToken != null) {
                    api!!.verifyEmail(result.devVerificationToken)
                    val fresh = api!!.me(token)
                    if (_state.value.token != token) return@launch
                    _state.update {
                        it.copy(
                            user = fresh,
                            profileBusy = false,
                            profileMessage = "Email updated to ${fresh.email}. Email sending is not set up yet, so the change was confirmed inside the app.",
                        )
                    }
                } else {
                    _state.update {
                        it.copy(
                            profileBusy = false,
                            profileMessage = if (result.emailSent) {
                                "Confirmation email sent to ${result.pendingEmail}. Open the link, then tap Refresh profile."
                            } else {
                                "The confirmation email could not be sent. Check the server mail settings and try again."
                            },
                        )
                    }
                }
            } catch (error: ApiException) {
                if (error.status == 401) {
                    signOutWithMessage(error.message)
                } else {
                    _state.update { it.copy(profileBusy = false, profileError = error.message) }
                }
            }
        }
    }

    fun changePassword(currentPassword: String, newPassword: String, confirmPassword: String) {
        if (_state.value.profileBusy) return
        val token = _state.value.token ?: return
        if (newPassword != confirmPassword) {
            _state.update { it.copy(profileError = "New passwords do not match.", profileMessage = null) }
            return
        }
        sessionRefreshInProgress = true
        _state.update { it.copy(profileBusy = true, profileError = null, profileMessage = null) }
        viewModelScope.launch {
            try {
                val result = api!!.changePassword(token, currentPassword, newPassword, confirmPassword)
                prefs.edit().putString("token", result.token).apply()
                sessionRefreshInProgress = false
                _state.update {
                    it.copy(
                        token = result.token,
                        user = result.user,
                        profileBusy = false,
                        profileMessage = if (result.noticeEmailSent) {
                            "Password changed. A notice email was sent to ${result.user.email}."
                        } else {
                            "Password changed. Email sending is not set up, so no notice email was sent."
                        },
                    )
                }
                // The server closed the old socket. Connect again with the new token.
                if (_state.value.stage == Stage.MAIN) connectSocket()
            } catch (error: ApiException) {
                sessionRefreshInProgress = false
                if (error.status == 401) {
                    signOutWithMessage(error.message)
                } else {
                    _state.update { it.copy(profileBusy = false, profileError = error.message) }
                    // If the server closed the old socket before the reply was lost,
                    // reconnecting with the old token will sign this device out.
                    if (_state.value.stage == Stage.MAIN && !_state.value.wsConnected) connectSocket()
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Push-to-talk
    // -------------------------------------------------------------------------

    fun startPtt() {
        val current = _state.value
        pttPressHeld = true
        if (current.stage != Stage.MAIN) return
        when (current.ptt) {
            is PttState.Transmitting -> return
            is PttState.Listening -> {
                val caller = current.selected?.username?.let { "@$it" } ?: "the other person"
                events.tryEmit("Wait for $caller to finish talking.")
                return
            }
            PttState.Idle -> Unit
        }
        if (!current.wsConnected) {
            events.tryEmit("Still connecting. Try again in a moment.")
            return
        }
        val peer = current.selected
        if (peer == null) {
            events.tryEmit("Pick a friend or search for a user first.")
            return
        }
        if (!peer.online) {
            events.tryEmit("User is offline")
            return
        }
        if (ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            events.tryEmit("Allow microphone access to talk.")
            return
        }
        socket?.sendJson(JSONObject().put("type", "ptt_start").put("to", peer.id))
    }

    fun stopPtt() {
        pttPressHeld = false
        val ptt = _state.value.ptt
        if (ptt is PttState.Transmitting) {
            socket?.sendJson(JSONObject().put("type", "ptt_stop").put("callId", ptt.callId))
            audio.stopCapture()
            _state.update { it.copy(ptt = PttState.Idle) }
        }
        // Releasing while listening does nothing: the receiver must wait for ptt_ended.
    }
}
