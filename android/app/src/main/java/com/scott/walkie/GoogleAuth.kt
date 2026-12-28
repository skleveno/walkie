package com.scott.walkie

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CredentialOption
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential

data class GoogleCredentialData(val idToken: String, val phoneNumber: String?)

/**
 * Opens the Android Google account picker and returns a Google ID token plus
 * the phone number from the Google credential, when Google provides one.
 * The server client ID comes from the backend config, so Google sign-in can be
 * enabled without rebuilding the APK.
 */
suspend fun requestGoogleIdToken(context: Context, serverClientId: String): GoogleCredentialData? {
    val credentialManager = CredentialManager.create(context)

    val idOption = GetGoogleIdOption.Builder()
        .setFilterByAuthorizedAccounts(false)
        .setServerClientId(serverClientId)
        .setAutoSelectEnabled(false)
        .build()

    return try {
        requestToken(credentialManager, context, idOption)
    } catch (_: NoCredentialException) {
        val signInOption = GetSignInWithGoogleOption.Builder(serverClientId).build()
        try {
            requestToken(credentialManager, context, signInOption)
        } catch (_: GetCredentialCancellationException) {
            null
        }
    } catch (_: GetCredentialCancellationException) {
        null
    }
}

private suspend fun requestToken(
    credentialManager: CredentialManager,
    context: Context,
    option: CredentialOption,
): GoogleCredentialData {
    val request = GetCredentialRequest.Builder()
        .addCredentialOption(option)
        .build()
    val result = credentialManager.getCredential(context, request)
    val credential = result.credential
    if (credential is CustomCredential && credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
        val googleCredential = GoogleIdTokenCredential.createFrom(credential.data)
        @Suppress("DEPRECATION")
        val phone = googleCredential.phoneNumber?.takeIf { it.isNotBlank() }
        return GoogleCredentialData(googleCredential.idToken, phone)
    }
    throw IllegalStateException("Google did not return an ID token.")
}
