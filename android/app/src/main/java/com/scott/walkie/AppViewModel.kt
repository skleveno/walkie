package com.scott.walkie

import android.app.Application
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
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
    val groups: List<Group> = emptyList(),
    val selectedGroup: Group? = null,
    val groupBusy: Boolean = false,
    val room: Room? = null,
    val roomBusy: Boolean = false,
    val searchQuery: String = "",
    val searchResults: List<Peer> = emptyList(),
    val searching: Boolean = false,
    val selected: Peer? = null,
    val wsConnected: Boolean = false,
    val ptt: PttState = PttState.Idle,
    val profileBusy: Boolean = false,
    val profileError: String? = null,
    val profileMessage: String? = null,
    val status: String = "available",
    val listenInBackground: Boolean = true,
    val floatingButton: Boolean = false,
    val floatingPopup: Boolean = true,
    val appVisible: Boolean = false,
    val resumeTick: Int = 0,
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val prefs = appContext.getSharedPreferences("walkie_prefs", Context.MODE_PRIVATE)
    private val audio = AudioEngine(appContext)

    private var listenInBackground = prefs.getBoolean("listen_bg", true)

    private val _state = MutableStateFlow(
        UiState(
            serverUrl = prefs.getString("server_url", null) ?: BuildConfig.DEFAULT_SERVER_URL,
            status = if (prefs.getString("my_status", "available") == "busy") "busy" else "available",
            listenInBackground = prefs.getBoolean("listen_bg", true),
            floatingButton = prefs.getBoolean("float_button", false),
            floatingPopup = prefs.getBoolean("float_popup", true),
        ),
    )
    val state: StateFlow<UiState> = _state.asStateFlow()
    val events = MutableSharedFlow<String?>(extraBufferCapacity = 16)

    private var api: ApiClient? = null
    private var socket: SocketClient? = null
    private var foreground = false
    private var serviceRunning = false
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
        stopListenService()
        socket?.disconnect()
        audio.stopAll()
        api = ApiClient(url)
        _state.update {
            UiState(
                serverUrl = url,
                stage = Stage.AUTH,
                authMode = AuthMode.LOGIN,
                status = it.status,
                listenInBackground = it.listenInBackground,
                floatingButton = it.floatingButton,
                floatingPopup = it.floatingPopup,
                appVisible = foreground,
                resumeTick = it.resumeTick,
            )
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
        stopListenService()
        socket?.disconnect()
        audio.stopAll()
        pttPressHeld = false
        prefs.edit().remove("token").apply()
        _state.value = UiState(
            serverUrl = current.serverUrl,
            config = current.config,
            stage = Stage.AUTH,
            authMode = AuthMode.LOGIN,
            status = current.status,
            listenInBackground = current.listenInBackground,
            floatingButton = current.floatingButton,
            floatingPopup = current.floatingPopup,
            appVisible = foreground,
            resumeTick = current.resumeTick,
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
                selectedGroup = null,
                room = null,
                roomBusy = false,
                ptt = PttState.Idle,
            )
        }
        loadContacts(silent = true)
        loadBlocks(silent = true)
        loadGroups(silent = true)
        connectSocket()
        syncListenService()
    }

    // -------------------------------------------------------------------------
    // Lifecycle and WebSocket
    // -------------------------------------------------------------------------

    fun onForeground(value: Boolean) {
        foreground = value
        _state.update { it.copy(appVisible = value) }
        if (value) {
            val s = _state.value
            if (s.stage == Stage.MAIN && s.token != null) {
                if (!s.wsConnected) connectSocket()
                syncListenService()
            }
        } else {
            // Keep talking/listening alive when background listening is on.
            if (_state.value.ptt is PttState.Transmitting) stopPtt()
            if (!listenInBackground) {
                socketWanted = false
                reconnectJob?.cancel()
                socket?.disconnect()
                _state.update { it.copy(wsConnected = false) }
            }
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
        // Room membership lives on the live connection, so it ends with the socket.
        _state.update { it.copy(wsConnected = false, room = null, roomBusy = false) }
        val ptt = _state.value.ptt
        if (ptt !is PttState.Idle) {
            audio.stopAll()
            _state.update { it.copy(ptt = PttState.Idle) }
        }
        if (!socketWanted || !(foreground || listenInBackground) || _state.value.stage != Stage.MAIN || sessionRefreshInProgress) return
        reconnectJob?.cancel()
        reconnectJob = viewModelScope.launch {
            delay(1500)
            if (socketWanted && (foreground || listenInBackground) && _state.value.stage == Stage.MAIN && !sessionRefreshInProgress) {
                val token = _state.value.token ?: return@launch
                if (socket?.connect(_state.value.serverUrl, token) != true) handleSocketClosed()
            }
        }
    }

    private suspend fun handleSocketJson(json: JSONObject) {
        when (json.str("type")) {
            "auth_ok" -> {
                _state.update { it.copy(wsConnected = true) }
                socket?.sendJson(JSONObject().put("type", "status_set").put("status", _state.value.status))
                loadContacts(silent = true)
                loadGroups(silent = true)
            }
            "auth_error" -> {
                socketWanted = false
                signOutWithMessage(json.str("message").ifBlank { "Your session has ended. Sign in again." })
            }
            "presence" -> updatePeerOnline(
                json.str("userId"),
                json.optBoolean("online", false),
                if (json.str("status") == "busy") "busy" else "available",
            )
            "directory_changed" -> {
                loadContacts(silent = true)
                loadGroups(silent = true)
                if (_state.value.screen == AppScreen.BLOCKED) loadBlocks(silent = true)
                val query = _state.value.searchQuery.trim()
                if (query.length >= 2) runSearch(query, silent = true)
            }
            "groups_changed" -> loadGroups(silent = true)
            "room_joined" -> handleRoomJoined(json)
            "room_members" -> handleRoomMembers(json)
            "room_left" -> {
                val key = json.str("key")
                _state.update { s -> if (s.room?.key == key) s.copy(room = null) else s }
            }
            "room_error" -> {
                _state.update { it.copy(roomBusy = false) }
                events.tryEmit(json.str("message").ifBlank { "Cannot join that room." })
            }
            "ptt_started" -> handlePttStarted(json)
            "incoming_ptt" -> handleIncomingPtt(json)
            "ptt_denied" -> handlePttDenied(json)
            "ptt_ended" -> handlePttEnded(json)
            else -> Unit
        }
    }

    private fun handleRoomJoined(json: JSONObject) {
        val payload = json.optJSONObject("room") ?: return
        val room = payload.parseRoom()
        _state.update {
            it.copy(
                room = room,
                roomBusy = false,
                selected = null,
                selectedGroup = null,
                screen = AppScreen.MAIN,
                profileError = null,
                profileMessage = null,
            )
        }
        events.tryEmit("You are in room ${room.name}")
    }

    private fun handleRoomMembers(json: JSONObject) {
        val payload = json.optJSONObject("room") ?: return
        val room = payload.parseRoom()
        _state.update { s -> if (s.room?.key == room.key) s.copy(room = room) else s }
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
        val groupId = json.str("groupId")
        val peerId = json.str("to")
        if (!pttPressHeld) {
            // The finger lifted before the server confirmed the call. Release at once.
            socket?.sendJson(JSONObject().put("type", "ptt_stop").put("callId", callId))
            return
        }
        val roomKey = json.str("roomKey")
        if (roomKey.isNotBlank()) {
            val roomName = json.optJSONObject("room")?.str("name").orEmpty()
            _state.update {
                it.copy(ptt = PttState.Transmitting(callId, "", roomKey = roomKey, roomName = roomName))
            }
        } else if (groupId.isNotBlank()) {
            _state.update { it.copy(ptt = PttState.Transmitting(callId, "", groupId)) }
        } else {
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
        val roomPayload = json.optJSONObject("room")
        val roomKey = roomPayload?.str("key").orEmpty()
        if (roomKey.isNotBlank()) {
            val roomName = roomPayload?.str("name").orEmpty().ifBlank { "room" }
            val existingRoom = _state.value.room?.takeIf { it.key == roomKey }
            val room = existingRoom ?: Room(key = roomKey, name = roomName, members = listOf(caller))
            _state.update {
                it.copy(
                    room = room,
                    selected = null,
                    selectedGroup = null,
                    ptt = PttState.Listening(callId, peerId, callerName = caller.username, roomKey = roomKey, roomName = room.name),
                )
            }
            if (_state.value.screen != AppScreen.MAIN) {
                events.tryEmit("@${caller.username} is talking in ${room.name}.")
            }
        } else if (json.optJSONObject("group") != null) {
            val groupPayload = json.optJSONObject("group")
            val groupId = groupPayload?.str("id").orEmpty()
            if (groupId.isBlank()) return
            val existingGroup = _state.value.groups.firstOrNull { it.id == groupId }
            val group = existingGroup ?: Group(id = groupId, name = groupPayload?.str("name").orEmpty().ifBlank { "Group" })
            _state.update {
                it.copy(
                    selected = null,
                    selectedGroup = group,
                    ptt = PttState.Listening(callId, peerId, groupId, caller.username, group.name),
                )
            }
            if (_state.value.screen != AppScreen.MAIN) {
                events.tryEmit("@${caller.username} is talking in ${group.name}.")
            }
        } else {
            // A direct call takes the user out of a room.
            if (_state.value.room != null) socket?.sendJson(JSONObject().put("type", "room_leave"))
            _state.update {
                it.copy(
                    selected = caller,
                    selectedGroup = null,
                    room = null,
                    ptt = PttState.Listening(callId, peerId, callerName = caller.username),
                )
            }
            if (_state.value.screen != AppScreen.MAIN) {
                events.tryEmit("@${caller.username} is talking on push-to-talk.")
            }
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
        _state.update { it.copy(searchQuery = value, searchResults = it.searchResults.filterNot { r -> r.isBlocked }) }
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
            // Keep locally blocked users in the current result list so the row shows Unblock.
            val keptBlocked = _state.value.searchResults.filter { it.isBlocked }
            _state.update {
                it.copy(
                    searchResults = results + keptBlocked.filter { blocked -> results.none { r -> r.id == blocked.id } },
                    searching = false,
                )
            }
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
        if (peer.isBlocked) {
            events.tryEmit("Unblock @${peer.username} before talking.")
            return
        }
        searchJob?.cancel()
        leaveRoomBeforeSwitch()
        _state.update {
            it.copy(
                selected = peer,
                selectedGroup = null,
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
        if (peer.isBlocked) {
            events.tryEmit("Unblock @${peer.username} before talking.")
            return
        }
        leaveRoomBeforeSwitch()
        _state.update { it.copy(selected = peer, selectedGroup = null) }
    }

    fun selectGroup(group: Group) {
        if (_state.value.ptt !is PttState.Idle) {
            events.tryEmit("Finish the current call first.")
            return
        }
        leaveRoomBeforeSwitch()
        _state.update {
            it.copy(
                selectedGroup = group,
                selected = null,
                screen = AppScreen.MAIN,
                profileError = null,
                profileMessage = null,
            )
        }
    }

    // -------------------------------------------------------------------------
    // Open rooms
    // -------------------------------------------------------------------------

    fun joinRoom(rawName: String) {
        if (_state.value.roomBusy) return
        if (_state.value.ptt !is PttState.Idle) {
            events.tryEmit("Finish the current call first.")
            return
        }
        val name = rawName.trim().replace(Regex("\\s+"), " ")
        if (name.length < 2 || name.length > 40) {
            events.tryEmit("Room name must be 2 to 40 characters.")
            return
        }
        if (!_state.value.wsConnected) {
            events.tryEmit("Still connecting. Try again in a moment.")
            return
        }
        _state.update { it.copy(roomBusy = true) }
        val sent = socket?.sendJson(JSONObject().put("type", "room_join").put("name", name)) ?: false
        if (!sent) {
            _state.update { it.copy(roomBusy = false) }
            events.tryEmit("Still connecting. Try again in a moment.")
        }
    }

    fun leaveRoom() {
        if (_state.value.ptt !is PttState.Idle) {
            events.tryEmit("Finish the current call first.")
            return
        }
        if (_state.value.room == null) return
        socket?.sendJson(JSONObject().put("type", "room_leave"))
        _state.update { it.copy(room = null) }
    }

    fun openCurrentRoom() {
        if (_state.value.room == null) return
        _state.update {
            it.copy(
                screen = AppScreen.MAIN,
                selected = null,
                selectedGroup = null,
                profileError = null,
                profileMessage = null,
            )
        }
    }

    private fun leaveRoomBeforeSwitch() {
        if (_state.value.room == null) return
        socket?.sendJson(JSONObject().put("type", "room_leave"))
        _state.update { it.copy(room = null) }
    }

    fun endChat() {
        if (_state.value.ptt !is PttState.Idle) {
            events.tryEmit("Finish the current call first.")
            return
        }
        if (_state.value.room != null) {
            socket?.sendJson(JSONObject().put("type", "room_leave"))
            _state.update { it.copy(room = null, selected = null, selectedGroup = null) }
            return
        }
        _state.update { it.copy(selected = null, selectedGroup = null) }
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
                        recent = s.recent.map { if (it.id == peer.id) it.copy(isFriend = false, isBlocked = true) else it },
                        searchResults = s.searchResults.map { if (it.id == peer.id) it.copy(isFriend = false, isBlocked = true) else it },
                        blocks = (s.blocks.filterNot { it.id == peer.id } + peer.copy(isFriend = false, isBlocked = true)),
                        selected = if (s.selected?.id == peer.id) null else s.selected,
                        groups = s.groups.map { g -> g.copy(members = g.members.filterNot { it.id == peer.id }) },
                        selectedGroup = s.selectedGroup?.let { g ->
                            if (g.members.any { it.id == peer.id }) g.copy(members = g.members.filterNot { it.id == peer.id }) else g
                        },
                    )
                }
                events.tryEmit("User blocked")
                loadContacts(silent = true)
                loadBlocks(silent = true)
                loadGroups(silent = true)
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
                _state.update { s ->
                    s.copy(
                        blocks = s.blocks.filterNot { it.id == peer.id },
                        recent = s.recent.map { if (it.id == peer.id) it.copy(isBlocked = false) else it },
                        searchResults = s.searchResults.map { if (it.id == peer.id) it.copy(isBlocked = false) else it },
                    )
                }
                events.tryEmit("User unblocked")
                loadBlocks(silent = true)
                loadGroups(silent = true)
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
                    val blockedIds = s.blocks.map { it.id }.toSet()
                    val selected = s.selected?.let { sel ->
                        val fresh = sortedFriends.firstOrNull { it.id == sel.id } ?: contacts.recent.firstOrNull { it.id == sel.id }
                        if (fresh != null) sel.copy(online = fresh.online, isFriend = fresh.isFriend, isBlocked = fresh.id in blockedIds) else sel
                    }
                    // Keep locally shown blocked rows in Recent so they still show Unblock.
                    val keptBlocked = s.recent.filter { it.isBlocked && contacts.recent.none { r -> r.id == it.id } }
                    val recent = (contacts.recent + keptBlocked).map { it.copy(isBlocked = it.id in blockedIds) }
                    val searchResults = s.searchResults.map { it.copy(isBlocked = it.id in blockedIds) }
                    s.copy(friends = sortedFriends, recent = recent, searchResults = searchResults, selected = selected)
                }
            } catch (error: ApiException) {
                if (error.status == 401) signOutWithMessage(error.message) else if (!silent) events.tryEmit(error.message)
            }
        }
    }

    private fun loadGroups(silent: Boolean = false) {
        val token = _state.value.token ?: return
        if (_state.value.stage != Stage.MAIN) return
        viewModelScope.launch {
            try {
                val groups = api!!.groups(token)
                if (_state.value.token != token || _state.value.stage != Stage.MAIN) return@launch
                _state.update { s ->
                    val selectedGroup = s.selectedGroup?.let { sel -> groups.firstOrNull { it.id == sel.id } }
                    s.copy(groups = groups, selectedGroup = selectedGroup)
                }
            } catch (error: ApiException) {
                if (error.status == 401) signOutWithMessage(error.message) else if (!silent) events.tryEmit(error.message)
            }
        }
    }

    fun createGroup(name: String, memberIds: List<String>) {
        if (_state.value.groupBusy) return
        val token = _state.value.token ?: return
        _state.update { it.copy(groupBusy = true) }
        viewModelScope.launch {
            try {
                val group = api!!.createGroup(token, name, memberIds)
                _state.update { s ->
                    s.copy(
                        groups = s.groups.filterNot { it.id == group.id } + group,
                        groupBusy = false,
                    )
                }
                events.tryEmit("Group created")
                loadGroups(silent = true)
            } catch (error: ApiException) {
                _state.update { it.copy(groupBusy = false) }
                if (error.status == 401) signOutWithMessage(error.message) else events.tryEmit(error.message)
            }
        }
    }

    fun updateGroup(group: Group, name: String, memberIds: List<String>) {
        if (_state.value.groupBusy) return
        val token = _state.value.token ?: return
        _state.update { it.copy(groupBusy = true) }
        viewModelScope.launch {
            try {
                val updated = api!!.updateGroup(token, group.id, name, memberIds)
                _state.update { s ->
                    s.copy(
                        groups = s.groups.map { if (it.id == updated.id) updated else it },
                        selectedGroup = if (s.selectedGroup?.id == updated.id) updated else s.selectedGroup,
                        groupBusy = false,
                    )
                }
                events.tryEmit("Group updated")
                loadGroups(silent = true)
            } catch (error: ApiException) {
                _state.update { it.copy(groupBusy = false) }
                if (error.status == 401) signOutWithMessage(error.message) else events.tryEmit(error.message)
            }
        }
    }

    fun deleteGroup(group: Group) {
        if (_state.value.groupBusy) return
        val token = _state.value.token ?: return
        _state.update { it.copy(groupBusy = true) }
        viewModelScope.launch {
            try {
                api!!.deleteGroup(token, group.id)
                _state.update { s ->
                    s.copy(
                        groups = s.groups.filterNot { it.id == group.id },
                        selectedGroup = if (s.selectedGroup?.id == group.id) null else s.selectedGroup,
                        groupBusy = false,
                    )
                }
                events.tryEmit("Group deleted")
                loadGroups(silent = true)
            } catch (error: ApiException) {
                _state.update { it.copy(groupBusy = false) }
                if (error.status == 401) signOutWithMessage(error.message) else events.tryEmit(error.message)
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
                _state.update { s ->
                    val blockedIds = blocks.map { it.id }.toSet()
                    s.copy(
                        blocks = blocks,
                        recent = s.recent.map { it.copy(isBlocked = it.id in blockedIds) },
                        searchResults = s.searchResults.map { it.copy(isBlocked = it.id in blockedIds) },
                    )
                }
            } catch (error: ApiException) {
                if (error.status == 401) signOutWithMessage(error.message) else if (!silent) events.tryEmit(error.message)
            }
        }
    }

    private fun updatePeerOnline(id: String, online: Boolean, status: String = "available") {
        if (id.isBlank()) return
        _state.update { s ->
            val friends = s.friends.map { if (it.id == id) it.copy(online = online, status = status) else it }
                .sortedWith(compareByDescending<Peer> { it.online }.thenBy { it.username.lowercase() })
            val recent = s.recent.map { if (it.id == id) it.copy(online = online, status = status) else it }
            val results = s.searchResults.map { if (it.id == id) it.copy(online = online, status = status) else it }
            val selected = s.selected?.let { if (it.id == id) it.copy(online = online, status = status) else it }
            val groups = s.groups.map { g ->
                g.copy(members = g.members.map { if (it.id == id) it.copy(online = online, status = status) else it })
            }
            val selectedGroup = s.selectedGroup?.let { g ->
                g.copy(members = g.members.map { if (it.id == id) it.copy(online = online, status = status) else it })
            }
            s.copy(friends = friends, recent = recent, searchResults = results, selected = selected, groups = groups, selectedGroup = selectedGroup)
        }
    }

    fun refreshLists() {
        loadContacts(silent = false)
        loadBlocks(silent = false)
        loadGroups(silent = false)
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
            AppScreen.GROUPS -> loadGroups(silent = true)
            AppScreen.ROOMS -> Unit
            AppScreen.BLOCKED -> loadBlocks(silent = true)
            AppScreen.SETTINGS -> Unit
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
        val activePtt = current.ptt
        when (activePtt) {
            is PttState.Transmitting -> return
            is PttState.Listening -> {
                val caller = activePtt.callerName.ifBlank { current.selected?.username.orEmpty() }.let { if (it.isBlank()) "the other person" else "@$it" }
                events.tryEmit("Wait for $caller to finish talking.")
                return
            }
            PttState.Idle -> Unit
        }
        if (!current.wsConnected) {
            events.tryEmit("Still connecting. Try again in a moment.")
            return
        }
        val room = current.room
        val group = current.selectedGroup
        val peer = current.selected
        if (room == null && group == null && peer == null) {
            events.tryEmit("Pick a friend, a group, or join a room first.")
            return
        }
        if (room != null) {
            if (room.others(current.user?.id).isEmpty()) {
                events.tryEmit("Share the room name so others can join.")
                return
            }
        } else if (group != null) {
            if (!group.anyoneOnline) {
                events.tryEmit(if (group.members.isEmpty()) "Add friends to the group first." else "No one in the group is online.")
                return
            }
        } else if (peer != null && !peer.online) {
            events.tryEmit("User is offline")
            return
        }
        if (ContextCompat.checkSelfPermission(appContext, android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            events.tryEmit("Allow microphone access to talk.")
            return
        }
        when {
            room != null -> socket?.sendJson(JSONObject().put("type", "room_ptt_start").put("key", room.key))
            group != null -> socket?.sendJson(JSONObject().put("type", "group_ptt_start").put("groupId", group.id))
            peer != null -> socket?.sendJson(JSONObject().put("type", "ptt_start").put("to", peer.id))
        }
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

    // -------------------------------------------------------------------------
    // Status, background listening, floating button, phone
    // -------------------------------------------------------------------------

    fun bumpResume() {
        _state.update { it.copy(resumeTick = it.resumeTick + 1) }
        if (_state.value.stage == Stage.MAIN && listenInBackground && foreground) syncListenService()
    }

    fun setStatus(status: String) {
        val value = if (status == "busy") "busy" else "available"
        prefs.edit().putString("my_status", value).apply()
        _state.update { it.copy(status = value) }
        if (_state.value.wsConnected) {
            socket?.sendJson(JSONObject().put("type", "status_set").put("status", value))
        }
    }

    fun setListenInBackground(on: Boolean) {
        listenInBackground = on
        prefs.edit().putBoolean("listen_bg", on).apply()
        _state.update { it.copy(listenInBackground = on) }
        if (on) {
            if (!micGranted()) events.tryEmit("Allow microphone access to listen while the phone is locked.")
            syncListenService()
        } else {
            syncListenService()
            if (!foreground) {
                socketWanted = false
                reconnectJob?.cancel()
                socket?.disconnect()
                _state.update { it.copy(wsConnected = false) }
            }
        }
    }

    fun setFloatingButton(on: Boolean) {
        prefs.edit().putBoolean("float_button", on).apply()
        _state.update { it.copy(floatingButton = on) }
        if (on && !Settings.canDrawOverlays(appContext)) {
            events.tryEmit("Allow Display over other apps to show the floating button.")
        }
    }

    fun setFloatingPopup(on: Boolean) {
        prefs.edit().putBoolean("float_popup", on).apply()
        _state.update { it.copy(floatingPopup = on) }
    }

    fun notifyServiceRunning(running: Boolean) {
        serviceRunning = running
    }

    private fun micGranted(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun syncListenService() {
        val current = _state.value
        val desired = current.stage == Stage.MAIN && current.token != null && listenInBackground && foreground && micGranted()
        if (desired && !serviceRunning) {
            val intent = Intent(appContext, ListenService::class.java).setAction(ListenService.ACTION_START)
            runCatching { ContextCompat.startForegroundService(appContext, intent) }
        } else if (!desired && serviceRunning) {
            appContext.stopService(Intent(appContext, ListenService::class.java))
        }
    }

    private fun stopListenService() {
        serviceRunning = false
        appContext.stopService(Intent(appContext, ListenService::class.java))
    }

    fun startFloatingPtt(peer: Peer) {
        val current = _state.value
        if (current.stage != Stage.MAIN) return
        if (current.ptt is PttState.Transmitting) return
        if (current.room != null) leaveRoomBeforeSwitch()
        _state.update { it.copy(selected = peer, selectedGroup = null) }
        startPtt()
    }

    fun updatePhone(raw: String) {
        if (_state.value.profileBusy) return
        val token = _state.value.token ?: return
        _state.update { it.copy(profileBusy = true, profileError = null, profileMessage = null) }
        viewModelScope.launch {
            try {
                val fresh = api!!.updatePhone(token, raw.trim())
                if (_state.value.token != token) return@launch
                _state.update {
                    it.copy(user = fresh, profileBusy = false, profileMessage = "Phone number saved.")
                }
            } catch (error: ApiException) {
                if (error.status == 401) signOutWithMessage(error.message)
                else _state.update { it.copy(profileBusy = false, profileError = error.message) }
            }
        }
    }
}
