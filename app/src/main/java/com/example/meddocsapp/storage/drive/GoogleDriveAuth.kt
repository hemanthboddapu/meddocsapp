package com.example.meddocsapp.storage.drive

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.example.meddocsapp.storage.CloudAuthException
import com.example.meddocsapp.storage.TokenProvider
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Google authorisation for the `drive.file` scope, using Google Identity Services
 * (the replacement for the deprecated GoogleSignIn API).
 *
 * Interactive consent happens in the UI via [requestAuthorization]; background sync calls
 * [token], which succeeds silently once the user has granted access.
 */
class GoogleDriveAuth(private val context: Context) : TokenProvider {

    private val request: AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(GoogleDriveProvider.SCOPE_DRIVE_FILE)))
        .build()

    /** Starts authorisation. If the result has a resolution, the caller must launch its pendingIntent. */
    suspend fun requestAuthorization(activity: Activity): AuthorizationResult =
        Identity.getAuthorizationClient(activity).authorize(request).await()

    /** Reads the result returned by the consent screen. */
    fun resultFromIntent(data: Intent?): AuthorizationResult =
        Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)

    override suspend fun token(): String {
        val result = try {
            Identity.getAuthorizationClient(context).authorize(request).await()
        } catch (e: ApiException) {
            throw CloudAuthException(describe(e), e)
        }
        if (result.hasResolution()) throw CloudAuthException("Google Drive needs you to sign in again")
        return result.accessToken ?: throw CloudAuthException("Google did not return an access token")
    }

    override suspend fun invalidate(token: String) = withContext(Dispatchers.IO) {
        try {
            GoogleAuthUtil.clearToken(context, token)
        } catch (_: Exception) {
        }
    }

    /** Best-effort: tell Google to drop MedDocs' access when the user disconnects. */
    suspend fun revoke() = withContext(Dispatchers.IO) {
        try {
            val token = token()
            OkHttpClient().newCall(
                Request.Builder()
                    .url("https://oauth2.googleapis.com/revoke")
                    .post(FormBody.Builder().add("token", token).build())
                    .build()
            ).execute().close()
            invalidate(token)
        } catch (_: Exception) {
        }
    }

    companion object {
        /** A user-facing explanation for authorisation failures. */
        fun describe(e: Throwable): String {
            val code = (e as? ApiException)?.statusCode
            return when (code) {
                CommonStatusCodes.DEVELOPER_ERROR ->
                    "Google sign-in isn't set up for this build of MedDocs (OAuth client / SHA-1 mismatch)."
                CommonStatusCodes.NETWORK_ERROR -> "No internet connection. Try again when you're online."
                CommonStatusCodes.CANCELED -> "Google Drive connection was cancelled."
                else -> e.message ?: "Couldn't connect to Google Drive."
            }
        }
    }
}
