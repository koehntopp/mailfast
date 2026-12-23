package app.mailfast.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit

/** What a signed-in phone holds. The refresh token is replaced every time it is used. */
data class Credentials(val server: String, val clientId: String, val refresh: String, val access: String,
                       /** False for sign-ins from before version 1.6, which cover mail alone. */
                       val contacts: Boolean = false) {
    fun json(): JSONObject = JSONObject().put("server", server).put("clientId", clientId).put("refresh", refresh).put("access", access)
        .put("contacts", contacts)

    companion object {
        fun of(o: JSONObject) = Credentials(o.getString("server"), o.getString("clientId"), o.getString("refresh"), o.getString("access"),
            o.optBoolean("contacts"))
    }
}

/** A sign-in that is waiting for the browser to come back. */
data class PendingSignIn(val server: String, val clientId: String, val state: String, val verifier: String) {
    fun json(): JSONObject = JSONObject().put("server", server).put("clientId", clientId).put("state", state).put("verifier", verifier)

    companion object {
        fun of(o: JSONObject) = PendingSignIn(o.getString("server"), o.getString("clientId"), o.getString("state"), o.getString("verifier"))
    }
}

class SignInError(message: String) : IOException(message)

/**
 * Fastmail's OAuth for native apps: the app registers itself, the user signs in in the browser, and PKCE makes sure
 * that only this app can use the result. See https://www.fastmail.com/dev/ and draft-ietf-mailmaint-oauth-public.
 */
class OAuth(private val server: String = FASTMAIL) {
    // A refresh token works once, so a request with one must never be repeated behind our back.
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).build()

    private suspend fun post(path: String, body: RequestBody): Pair<Int, JSONObject> = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(server + path).header("Accept", "application/json").post(body).build()).execute().use { r ->
            r.code to try { JSONObject(r.body.string()) } catch (_: JSONException) { JSONObject() }
        }
    }

    private fun describe(code: Int, o: JSONObject) = o.str("error_description") ?: o.str("error") ?: "error $code"

    /** Registers this installation and prepares a sign-in. */
    suspend fun begin(version: String): PendingSignIn {
        val (code, o) = post("/oauth/register", JSONObject()
            .put("client_name", "MailFast").put("software_id", "app.mailfast").put("software_version", version)
            .put("redirect_uris", JSONArray(listOf(REDIRECT))).put("token_endpoint_auth_method", "none")
            .put("grant_types", JSONArray(listOf("authorization_code", "refresh_token"))).put("response_types", JSONArray(listOf("code")))
            .put("scope", SCOPE).toString().toRequestBody("application/json".toMediaTypeOrNull()))
        val id = o.str("client_id")
        if (code !in 200..201 || id == null) throw SignInError("Fastmail did not accept the app (${describe(code, o)}).")
        return PendingSignIn(server, id, random(), random())
    }

    fun authorizeUrl(p: PendingSignIn): String {
        val challenge = encode(MessageDigest.getInstance("SHA-256").digest(p.verifier.toByteArray(Charsets.US_ASCII)))
        return "$server/oauth/authorize".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", p.clientId).addQueryParameter("redirect_uri", REDIRECT)
            .addQueryParameter("response_type", "code").addQueryParameter("scope", SCOPE)
            .addQueryParameter("code_challenge", challenge).addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("resource", "$server/jmap/session").addQueryParameter("state", p.state).build().toString()
    }

    /** Checks the browser's answer and trades its code for tokens. */
    suspend fun finish(p: PendingSignIn, answer: Map<String, String?>): Credentials {
        // Both must match, or the answer belongs to another sign-in or another server.
        if (answer["state"] != p.state || answer["iss"] != server) throw SignInError("The sign-in could not be verified. Please try again.")
        answer["error"]?.let { throw SignInError(if (it == "access_denied") "Sign-in was cancelled." else "Fastmail refused the sign-in (${answer["error_description"] ?: it}).") }
        val authCode = answer["code"] ?: throw SignInError("The sign-in could not be completed. Please try again.")
        val (code, o) = post("/oauth/refresh", FormBody.Builder().add("client_id", p.clientId).add("redirect_uri", REDIRECT)
            .add("grant_type", "authorization_code").add("code", authCode).add("code_verifier", p.verifier).build())
        if (code != 200) throw SignInError("Fastmail refused the sign-in (${describe(code, o)}).")
        val credentials = Credentials(server, p.clientId, o.str("refresh_token") ?: throw SignInError("Fastmail did not allow lasting access."),
            o.str("access_token") ?: throw SignInError("The sign-in could not be completed. Please try again."))
        val granted = o.str("scope")
        if (granted != null && MAIL !in granted.split(" ")) {
            revoke(credentials)
            throw SignInError("MailFast needs access to your mail to work.")
        }
        // Without a list, the server granted all that was asked for. Without contacts, mail still works.
        return credentials.copy(contacts = granted == null || CONTACTS in granted.split(" "))
    }

    suspend fun refresh(c: Credentials): Credentials {
        val (code, o) = post("/oauth/refresh", FormBody.Builder().add("client_id", c.clientId)
            .add("grant_type", "refresh_token").add("refresh_token", c.refresh).build())
        if (code == 200) return c.copy(refresh = o.str("refresh_token") ?: c.refresh, access = o.str("access_token") ?: throw IOException("The mail server sent an unexpected answer."))
        if (o.str("error") in setOf("invalid_grant", "invalid_client", "unauthorized_client") && !o.optBoolean("temporary")) throw Unauthorized()
        throw HttpError(code)
    }

    suspend fun revoke(c: Credentials) {
        runCatching { post("/oauth/revoke", FormBody.Builder().add("client_id", c.clientId).add("token", c.refresh).add("token_type_hint", "refresh_token").build()) }
    }

    companion object {
        const val FASTMAIL = "https://api.fastmail.com"
        const val REDIRECT = "app.mailfast:/oauth"
        private const val MAIL = "urn:ietf:params:oauth:scope:mail" // reading, changing and sending mail
        private const val CONTACTS = "urn:ietf:params:oauth:scope:contacts" // there is no read-only version; this app only reads
        private const val SCOPE = "$MAIL $CONTACTS offline_access"

        private fun encode(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        private fun random() = encode(ByteArray(32).also { SecureRandom().nextBytes(it) })
    }
}

/** Hands out the access token and renews it when the server says it has expired. */
class Auth(credentials: Credentials, private val save: (Credentials) -> Unit) {
    @Volatile var credentials = credentials
        private set
    private val oauth = OAuth(credentials.server)
    private val lock = Mutex()
    @Volatile private var closed = false
    val sessionUrl get() = credentials.server + "/jmap/session"
    val token get() = credentials.access

    /** Many requests can fail at once, but only the first one renews. */
    suspend fun renew(expired: String) {
        // Not cancellable: once the server has replaced the refresh token, losing its answer would sign the user out.
        withContext(NonCancellable) {
            lock.withLock {
                if (credentials.access != expired) return@withLock
                val fresh = oauth.refresh(credentials)
                credentials = fresh
                if (!closed) save(fresh)
            }
        }
    }

    /** After signing out, a renewal that is still running must not bring the sign-in back. */
    fun close() { closed = true }

    suspend fun revoke() = lock.withLock { oauth.revoke(credentials) }
}
