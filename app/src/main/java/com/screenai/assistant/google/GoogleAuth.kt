package com.screenai.assistant.google

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.content.pm.PackageManager
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.common.api.ApiException
import com.screenai.assistant.Prefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.coroutines.resume

/**
 * Optional Google sign-in (Gmail send). Uses Google's Authorization API: Google identifies this app by its package name and
 * signing key (SHA-1), so you create an "Android" OAuth client once in Google Cloud Console. See README.
 */
object GoogleAuth {
    const val GMAIL_SEND = "https://www.googleapis.com/auth/gmail.send"
    const val EMAIL = "https://www.googleapis.com/auth/userinfo.email"

    /** Bumped whenever the connection state changes, so screens can refresh. */
    val changed = MutableStateFlow(0)
    internal val results = MutableSharedFlow<Boolean>(extraBufferCapacity = 4)

    fun email(context: Context): String = Prefs.getText(context, "g_email", "")
    fun connected(context: Context): Boolean = email(context).isNotEmpty() || Prefs.getText(context, "g_token", "").isNotEmpty()

    internal fun request(context: Context): AuthorizationRequest {
        val builder = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(GMAIL_SEND), Scope(EMAIL)))
        // Optional Web OAuth client ID requests a server authorization code. Direct Gmail access
        // still uses the Android package + signing-certificate registration in Google Cloud.
        val webClientId = Prefs.googleWebClientId(context)
        if (webClientId.isNotBlank()) builder.requestOfflineAccess(webClientId)
        return builder.build()
    }

    fun signingSha1(context: Context): String {
        return try {
            val signatures = if (Build.VERSION.SDK_INT >= 28) {
                context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                    .signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
            } else {
                @Suppress("DEPRECATION") context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
                    .signatures?.map { it.toByteArray() }.orEmpty()
            }
            val cert = signatures.firstOrNull() ?: return "Unavailable"
            MessageDigest.getInstance("SHA-1").digest(cert).joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
        } catch (_: Exception) { "Unavailable" }
    }

    fun setupGuidance(context: Context): String =
        "Google has not registered this Android build. In Google Cloud Console, enable the Gmail API, configure the OAuth consent screen and add your Google account as a test user. Create an OAuth client of type Android using this exact package and signing SHA-1.\n\nPackage: ${context.packageName}\nSHA-1: ${signingSha1(context)}\n\nThe optional Web Client ID below is only for requesting a server authorization code; it does not replace the Android OAuth client registration."

    fun friendlyError(context: Context, error: Throwable): String {
        val detail = error.message.orEmpty()
        val code = (error as? ApiException)?.statusCode
        return if (code == 8 || code == 10 || detail.contains("UNREGISTERED_ON_API_CONSOLE", true) || detail.contains("DEVELOPER_ERROR", true)) {
            setupGuidance(context)
        } else if (detail.contains("cancel", true)) {
            "Google connection was cancelled. You can try again from Settings."
        } else {
            "Google authorization failed: ${detail.ifBlank { error.javaClass.simpleName }}\n\n${setupGuidance(context)}"
        }
    }

    internal fun store(context: Context, r: AuthorizationResult) {
        val t = r.accessToken ?: return
        Prefs.putText(context, "g_token", t)
        Prefs.putText(context, "g_exp", (System.currentTimeMillis() + 50 * 60_000L).toString())
    }

    fun disconnect(context: Context) {
        Prefs.putText(context, "g_token", "")
        Prefs.putText(context, "g_exp", "0")
        Prefs.putText(context, "g_email", "")
        changed.value++
    }

    /** Opens the Google consent screen. */
    fun connect(context: Context) {
        context.startActivity(Intent(context, GoogleAuthActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** A valid access token, refreshing silently when Google already trusts this app; opens the consent screen otherwise. */
    suspend fun token(context: Context): String? {
        val exp = Prefs.getText(context, "g_exp", "0").toLongOrNull() ?: 0L
        val cached = Prefs.getText(context, "g_token", "")
        if (cached.isNotEmpty() && System.currentTimeMillis() < exp) return cached
        val silent = suspendCancellableCoroutine<AuthorizationResult?> { cont ->
            Identity.getAuthorizationClient(context.applicationContext).authorize(request(context))
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }
        if (silent != null && !silent.hasResolution() && silent.accessToken != null) {
            store(context, silent)
            return silent.accessToken
        }
        connect(context)
        val ok = withTimeoutOrNull(120_000) { results.first() } ?: false
        return if (ok) Prefs.getText(context, "g_token", "").ifEmpty { null } else null
    }

    internal suspend fun loadEmail(context: Context, token: String) = withContext(Dispatchers.IO) {
        try {
            val c = URL("https://www.googleapis.com/oauth2/v2/userinfo").openConnection() as HttpURLConnection
            c.setRequestProperty("Authorization", "Bearer $token")
            c.connectTimeout = 15_000; c.readTimeout = 15_000
            val text = c.inputStream.bufferedReader().use { it.readText() }
            val mail = JSONObject(text).optString("email")
            if (mail.isNotEmpty()) Prefs.putText(context, "g_email", mail)
        } catch (_: Exception) {
            if (Prefs.getText(context, "g_email", "").isEmpty()) Prefs.putText(context, "g_email", "Connected")
        }
    }
}

/** Invisible hop that shows Google's consent screen. */
class GoogleAuthActivity : ComponentActivity() {
    private val consent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        try {
            val r = Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(res.data)
            finishWith(r)
        } catch (e: Exception) {
            fail(GoogleAuth.friendlyError(this, e))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            Identity.getAuthorizationClient(this).authorize(GoogleAuth.request(this))
                .addOnSuccessListener { r ->
                    val pi = r.pendingIntent
                    if (r.hasResolution() && pi != null) {
                        try {
                            consent.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                        } catch (e: Exception) {
                            fail(GoogleAuth.friendlyError(this, e))
                        }
                    } else {
                        finishWith(r)
                    }
                }
                .addOnFailureListener { fail(GoogleAuth.friendlyError(this, it)) }
        } catch (e: Exception) {
            fail(GoogleAuth.friendlyError(this, e))
        }
    }

    @OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
    private fun finishWith(r: AuthorizationResult) {
        GoogleAuth.store(this, r)
        val token = r.accessToken
        val app = applicationContext
        if (token != null) {
            kotlinx.coroutines.GlobalScope.launch(Dispatchers.IO) {
                GoogleAuth.loadEmail(app, token)
                GoogleAuth.changed.value++
            }
        }
        GoogleAuth.results.tryEmit(token != null)
        finish()
    }

    private fun fail(message: String) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
        GoogleAuth.results.tryEmit(false)
        finish()
    }
}

/** Sends mail through the Gmail API (with an optional attachment). */
object GmailApi {
    class Attachment(val name: String, val mime: String, val bytes: ByteArray)

    private fun wrap(b64: String) = b64.chunked(76).joinToString("\r\n")

    suspend fun send(token: String, to: String, subject: String, body: String, attachment: Attachment?): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                if (attachment != null && attachment.bytes.size > 18_000_000) throw IOException("That file is too big to email (limit about 18 MB).")
                val boundary = "protoai_" + System.currentTimeMillis()
                fun b64(s: String) = Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                val sb = StringBuilder()
                sb.append("To: ").append(to).append("\r\n")
                sb.append("Subject: =?UTF-8?B?").append(b64(subject)).append("?=\r\n")
                sb.append("MIME-Version: 1.0\r\n")
                sb.append("Content-Type: multipart/mixed; boundary=\"").append(boundary).append("\"\r\n\r\n")
                sb.append("--").append(boundary).append("\r\n")
                sb.append("Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n")
                sb.append(wrap(b64(body))).append("\r\n")
                if (attachment != null) {
                    val safe = attachment.name.replace("\"", "").replace("\r", "").replace("\n", "")
                    sb.append("--").append(boundary).append("\r\n")
                    sb.append("Content-Type: ").append(attachment.mime).append("; name=\"").append(safe).append("\"\r\n")
                    sb.append("Content-Disposition: attachment; filename=\"").append(safe).append("\"\r\n")
                    sb.append("Content-Transfer-Encoding: base64\r\n\r\n")
                    sb.append(wrap(Base64.encodeToString(attachment.bytes, Base64.NO_WRAP))).append("\r\n")
                }
                sb.append("--").append(boundary).append("--\r\n")
                val raw = Base64.encodeToString(sb.toString().toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
                val c = URL("https://gmail.googleapis.com/gmail/v1/users/me/messages/send").openConnection() as HttpURLConnection
                c.requestMethod = "POST"
                c.doOutput = true
                c.connectTimeout = 20_000
                c.readTimeout = 60_000
                c.setRequestProperty("Authorization", "Bearer $token")
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(JSONObject().put("raw", raw).toString().toByteArray()) }
                val code = c.responseCode
                if (code !in 200..299) {
                    val err = c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    val hint = when (code) {
                        401 -> "Google sign-in expired. Tap Connect in Settings again."
                        403 -> "Gmail refused. Enable the Gmail API in your Google Cloud project and add yourself as a test user."
                        else -> "Gmail error $code ${err.take(120)}"
                    }
                    throw IOException(hint)
                }
                Result.success(Unit)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
}
