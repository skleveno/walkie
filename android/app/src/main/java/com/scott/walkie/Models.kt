package com.scott.walkie

import org.json.JSONObject

class ApiException(message: String, val code: String = "", val status: Int = 0) : Exception(message)

data class User(
    val id: String,
    val name: String,
    val email: String,
    val phone: String,
    val username: String,
    val emailVerified: Boolean,
    val hasPassword: Boolean,
    val provider: String,
)

data class Peer(
    val id: String,
    val username: String,
    val name: String,
    val online: Boolean,
    val isFriend: Boolean = false,
    val isBlocked: Boolean = false,
    val lastAt: Long = 0L,
    val status: String = "available",
) {
    val busy: Boolean get() = online && status == "busy"
}

data class ServerConfig(
    val googleClientId: String?,
    val googleSignInEnabled: Boolean,
    val emailConfigured: Boolean,
)

data class PendingGoogleProfile(val name: String, val email: String, val phone: String)

data class AuthResult(
    val token: String?,
    val user: User?,
    val emailSent: Boolean = false,
    val devVerificationToken: String? = null,
    val needsUsername: Boolean = false,
    val pendingToken: String? = null,
    val profile: PendingGoogleProfile? = null,
)

data class SendEmailResult(
    val emailSent: Boolean,
    val devVerificationToken: String?,
    val pendingEmail: String? = null,
)

data class PasswordChangeResult(
    val token: String,
    val user: User,
    val noticeEmailSent: Boolean,
)

data class Contacts(val friends: List<Peer>, val recent: List<Peer>)

data class Group(
    val id: String,
    val name: String,
    val isOwner: Boolean = false,
    val members: List<Peer> = emptyList(),
) {
    val anyoneOnline: Boolean get() = members.any { it.online }
}

data class Room(
    val key: String,
    val name: String,
    val members: List<Peer> = emptyList(),
) {
    fun others(myId: String?): List<Peer> = members.filter { it.id != myId }
}

sealed interface PttState {
    data object Idle : PttState
    data class Transmitting(
        val callId: String,
        val peerId: String,
        val groupId: String? = null,
        val roomKey: String? = null,
        val roomName: String = "",
    ) : PttState
    data class Listening(
        val callId: String,
        val peerId: String,
        val groupId: String? = null,
        val callerName: String = "",
        val groupName: String = "",
        val roomKey: String? = null,
        val roomName: String = "",
    ) : PttState
}

enum class Stage { BOOTING, AUTH, VERIFY, MAIN }
enum class AuthMode { LOGIN, SIGNUP, GOOGLE_USERNAME }
enum class AppScreen { MAIN, PROFILE, FRIENDS, GROUPS, ROOMS, BLOCKED, SETTINGS }

fun JSONObject.str(key: String): String {
    val value = opt(key)
    return if (value == null || value == JSONObject.NULL) "" else value.toString()
}

fun JSONObject.nullableStr(key: String): String? {
    val value = opt(key)
    return if (value == null || value == JSONObject.NULL) null else value.toString()
}

fun JSONObject.parseUser(): User = User(
    id = str("id"),
    name = str("name"),
    email = str("email"),
    phone = str("phone"),
    username = str("username"),
    emailVerified = optBoolean("emailVerified", false),
    hasPassword = optBoolean("hasPassword", false),
    provider = str("provider"),
)

fun JSONObject.parsePeer(isFriendDefault: Boolean? = null): Peer = Peer(
    id = str("id"),
    username = str("username"),
    name = str("name"),
    online = optBoolean("online", false),
    isFriend = isFriendDefault ?: optBoolean("isFriend", false),
    lastAt = optLong("lastAt", 0L),
    status = if (str("status") == "busy") "busy" else "available",
)

fun JSONObject.parseRoom(): Room {
    val array = optJSONArray("members")
    val members = if (array == null) {
        emptyList()
    } else {
        (0 until array.length()).mapNotNull { array.optJSONObject(it)?.parsePeer(isFriendDefault = false)?.copy(online = true) }
    }
    return Room(
        key = str("key"),
        name = str("name"),
        members = members,
    )
}

fun JSONObject.parseGroup(): Group {
    val array = optJSONArray("members")
    val members = if (array == null) {
        emptyList()
    } else {
        (0 until array.length()).mapNotNull { array.optJSONObject(it)?.parsePeer(isFriendDefault = false) }
    }
    return Group(
        id = str("id"),
        name = str("name"),
        isOwner = optBoolean("isOwner", false),
        members = members,
    )
}
