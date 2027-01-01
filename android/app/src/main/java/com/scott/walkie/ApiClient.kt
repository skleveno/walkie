package com.scott.walkie

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class ApiClient(private val baseUrl: String) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    private suspend fun call(
        method: String,
        path: String,
        token: String? = null,
        body: JSONObject? = null,
    ): JSONObject = withContext(Dispatchers.IO) {
        try {
            val builder = Request.Builder().url(baseUrl + path)
            if (token != null) builder.header("Authorization", "Bearer $token")
            val requestBody = when {
                body != null -> body.toString().toRequestBody(jsonType)
                method == "POST" -> "{}".toRequestBody(jsonType)
                else -> null
            }
            builder.method(method, requestBody)
            client.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                val json = if (text.isBlank()) JSONObject() else runCatching { JSONObject(text) }.getOrNull()
                if (!response.isSuccessful) {
                    val error = json?.optJSONObject("error")
                    throw ApiException(
                        message = error?.str("message")?.takeIf { it.isNotBlank() }
                            ?: "Server error (${response.code}). Try again.",
                        code = error?.str("code").orEmpty(),
                        status = response.code,
                    )
                }
                json ?: throw ApiException("The server sent an unexpected reply.")
            }
        } catch (error: ApiException) {
            throw error
        } catch (error: Exception) {
            throw ApiException(
                "Cannot reach the server. Check the server address and your internet connection.",
                "NETWORK",
            )
        }
    }

    private fun userFrom(json: JSONObject): User =
        json.optJSONObject("user")?.parseUser()
            ?: throw ApiException("The server sent an unexpected reply.")

    suspend fun config(): ServerConfig {
        val json = call("GET", "/api/config")
        return ServerConfig(
            googleClientId = json.nullableStr("googleClientId"),
            googleSignInEnabled = json.optBoolean("googleSignInEnabled", false),
            emailConfigured = json.optBoolean("emailConfigured", false),
        )
    }

    suspend fun signUp(
        name: String,
        email: String,
        phone: String,
        username: String,
        password: String,
        confirmPassword: String,
    ): AuthResult {
        val body = JSONObject()
            .put("name", name)
            .put("email", email)
            .put("phone", phone)
            .put("username", username)
            .put("password", password)
            .put("confirmPassword", confirmPassword)
        return parseAuth(call("POST", "/api/auth/signup", body = body))
    }

    suspend fun login(email: String, password: String): AuthResult {
        val body = JSONObject().put("email", email).put("password", password)
        return parseAuth(call("POST", "/api/auth/login", body = body))
    }

    suspend fun googleAuth(idToken: String, phoneNumber: String? = null, username: String? = null): AuthResult {
        val body = JSONObject().put("idToken", idToken)
        if (!phoneNumber.isNullOrBlank()) body.put("phone", phoneNumber)
        if (username != null) body.put("username", username)
        return parseAuth(call("POST", "/api/auth/google", body = body))
    }

    suspend fun googleComplete(pendingToken: String, username: String): AuthResult {
        val body = JSONObject().put("pendingToken", pendingToken).put("username", username)
        return parseAuth(call("POST", "/api/auth/google/complete", body = body))
    }

    private fun parseAuth(json: JSONObject): AuthResult {
        val profile = json.optJSONObject("profile")
        return AuthResult(
            token = json.nullableStr("token"),
            user = json.optJSONObject("user")?.parseUser(),
            emailSent = json.optBoolean("emailSent", false),
            devVerificationToken = json.nullableStr("devVerificationToken"),
            needsUsername = json.optBoolean("needsUsername", false),
            pendingToken = json.nullableStr("pendingToken"),
            profile = profile?.let { PendingGoogleProfile(it.str("name"), it.str("email"), it.str("phone")) },
        )
    }

    suspend fun me(token: String): User = userFrom(call("GET", "/api/auth/me", token = token))

    suspend fun resendVerification(token: String): SendEmailResult {
        val json = call("POST", "/api/auth/resend-verification", token = token)
        return SendEmailResult(json.optBoolean("emailSent", false), json.nullableStr("devVerificationToken"))
    }

    suspend fun verifyEmail(token: String): AuthResult {
        val json = call("POST", "/api/auth/verify-email", body = JSONObject().put("token", token))
        return AuthResult(
            token = null,
            user = json.optJSONObject("user")?.parseUser(),
            emailSent = false,
        )
    }

    suspend fun requestEmailChange(token: String, newEmail: String, password: String): SendEmailResult {
        val body = JSONObject().put("newEmail", newEmail).put("password", password)
        val json = call("POST", "/api/profile/email", token = token, body = body)
        return SendEmailResult(
            emailSent = json.optBoolean("emailSent", false),
            devVerificationToken = json.nullableStr("devVerificationToken"),
            pendingEmail = json.nullableStr("pendingEmail"),
        )
    }

    suspend fun changePassword(
        token: String,
        currentPassword: String,
        newPassword: String,
        confirmPassword: String,
    ): PasswordChangeResult {
        val body = JSONObject()
            .put("currentPassword", currentPassword)
            .put("newPassword", newPassword)
            .put("confirmPassword", confirmPassword)
        val json = call("POST", "/api/profile/password", token = token, body = body)
        val newToken = json.str("token")
        if (newToken.isBlank()) throw ApiException("The server sent an unexpected reply.")
        return PasswordChangeResult(
            token = newToken,
            user = userFrom(json),
            noticeEmailSent = json.optBoolean("noticeEmailSent", false),
        )
    }

    suspend fun updatePhone(token: String, phone: String): User {
        val json = call("PUT", "/api/profile/phone", token = token, body = JSONObject().put("phone", phone))
        return userFrom(json)
    }

    suspend fun search(token: String, query: String): List<Peer> {
        val encoded = URLEncoder.encode(query, "UTF-8")
        val array = call("GET", "/api/users/search?q=$encoded", token = token).optJSONArray("users") ?: JSONArray()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.parsePeer() }
    }

    suspend fun contacts(token: String): Contacts {
        val json = call("GET", "/api/contacts", token = token)
        return Contacts(
            friends = parsePeers(json.optJSONArray("friends"), isFriend = true),
            recent = parsePeers(json.optJSONArray("recent"), isFriend = false),
        )
    }

    suspend fun addFriend(token: String, id: String): Peer {
        val json = call("POST", "/api/friends/$id", token = token)
        return json.optJSONObject("friend")?.parsePeer(isFriendDefault = true)
            ?: throw ApiException("The server sent an unexpected reply.")
    }

    suspend fun removeFriend(token: String, id: String) {
        call("DELETE", "/api/friends/$id", token = token)
    }

    suspend fun block(token: String, id: String) {
        call("POST", "/api/blocks/$id", token = token)
    }

    suspend fun unblock(token: String, id: String) {
        call("DELETE", "/api/blocks/$id", token = token)
    }

    suspend fun blocks(token: String): List<Peer> =
        parsePeers(call("GET", "/api/blocks", token = token).optJSONArray("users"), isFriend = false)

    private fun parsePeers(array: JSONArray?, isFriend: Boolean): List<Peer> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.parsePeer(isFriendDefault = isFriend) }
    }

    suspend fun groups(token: String): List<Group> {
        val array = call("GET", "/api/groups", token = token).optJSONArray("groups") ?: JSONArray()
        return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.parseGroup() }
    }

    suspend fun createGroup(token: String, name: String, memberIds: List<String>): Group {
        val body = JSONObject().put("name", name).put("memberIds", JSONArray(memberIds))
        val json = call("POST", "/api/groups", token = token, body = body)
        return json.optJSONObject("group")?.parseGroup()
            ?: throw ApiException("The server sent an unexpected reply.")
    }

    suspend fun updateGroup(token: String, id: String, name: String, memberIds: List<String>): Group {
        val body = JSONObject().put("name", name).put("memberIds", JSONArray(memberIds))
        val json = call("PUT", "/api/groups/$id", token = token, body = body)
        return json.optJSONObject("group")?.parseGroup()
            ?: throw ApiException("The server sent an unexpected reply.")
    }

    suspend fun deleteGroup(token: String, id: String) {
        call("DELETE", "/api/groups/$id", token = token)
    }
}
