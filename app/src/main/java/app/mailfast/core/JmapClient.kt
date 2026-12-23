package app.mailfast.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class Unauthorized : IOException("Fastmail no longer accepts this sign-in.")
class HttpError(val code: Int) : IOException("The mail server answered with an error ($code).")
class MethodError(val type: String, detail: String? = null) : IOException(detail ?: "The mail server refused the request ($type).")

class MethodCall(val name: String, val args: JSONObject, val id: String)

fun ref(id: String, name: String, path: String): JSONObject =
    JSONObject().put("resultOf", id).put("name", name).put("path", path)

class Results(private val list: List<JSONArray>) {
    /** The answer to one call, throwing if that call failed. */
    operator fun get(id: String): JSONObject {
        val hit = list.firstOrNull { it.getString(2) == id } ?: throw MethodError("missingResult")
        val args = hit.getJSONObject(1)
        if (hit.getString(0) == "error") throw MethodError(args.optString("type"), args.str("description"))
        return args
    }
}

class JmapClient(val auth: Auth, @Volatile var session: JSONObject? = null) {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    // Sending must never be repeated behind our back, or people would get the same mail twice.
    private val sendOnce = http.newBuilder().retryOnConnectionFailure(false).connectionPool(ConnectionPool()).build()
    private val streaming = http.newBuilder().readTimeout(PING_SECONDS * 2 + 30L, TimeUnit.SECONDS).build()

    private fun request(url: String) = Request.Builder().url(url)

    private fun Request.signed(token: String) = newBuilder().header("Authorization", "Bearer $token").build()

    /** Access tokens last about an hour. When one runs out, the server refuses the request untouched, so repeating it is safe. */
    private suspend fun <T> renewing(work: suspend (token: String) -> T): T {
        val token = auth.token
        return try { work(token) } catch (_: Unauthorized) { auth.renew(token); work(auth.token) }
    }

    private suspend fun <T> fetch(client: OkHttpClient, request: Request, read: (Response) -> T): T = renewing { send(client, request.signed(it), read) }

    private suspend fun <T> send(client: OkHttpClient, request: Request, read: (Response) -> T): T {
        val call = client.newCall(request)
        val response = suspendCancellableCoroutine { c ->
            c.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = c.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) = c.resume(response) { _, r, _ -> r.close() }
            })
        }
        return withContext(Dispatchers.IO) { response.use { check(it); read(it) } }
    }

    private fun check(r: Response) {
        if (r.code == 401) throw Unauthorized()
        if (!r.isSuccessful) {
            if (r.code == 404) session = null // the endpoint may have moved
            throw HttpError(r.code)
        }
    }

    private fun json(r: Response) = try { JSONObject(r.body.string()) } catch (e: JSONException) { throw IOException("The mail server sent an unexpected answer.", e) }

    suspend fun session(): JSONObject = session ?: fetch(http, request(auth.sessionUrl).build(), ::json).let { s ->
        val account = s.optJSONObject("primaryAccounts")?.str("urn:ietf:params:jmap:mail")
            ?: throw IOException("This account has no access to mail.")
        JSONObject().put("accountId", account).put("username", s.optString("username")).also { small ->
            small.putOpt("contactsId", s.optJSONObject("primaryAccounts")?.str(CONTACTS))
            for (k in listOf("apiUrl", "downloadUrl", "uploadUrl", "eventSourceUrl")) small.put(k, s.getString(k))
            session = small
        }
    }

    suspend fun call(vararg calls: MethodCall, submission: Boolean = false, contacts: Boolean = false): Results {
        val s = session()
        val using = mutableListOf("urn:ietf:params:jmap:core", if (contacts) CONTACTS else "urn:ietf:params:jmap:mail")
        val account = if (contacts) s.str("contactsId") ?: throw MethodError("noContacts", "This sign-in has no access to contacts.") else s.getString("accountId")
        if (submission) using += "urn:ietf:params:jmap:submission"
        val body = JSONObject().put("using", JSONArray(using)).put("methodCalls", JSONArray(calls.map {
            JSONArray().put(it.name).put(it.args.put("accountId", account)).put(it.id)
        }))
        val request = request(s.getString("apiUrl")).post(body.toString().toRequestBody("application/json".toMediaTypeOrNull())).build()
        val answer = fetch(if (submission) sendOnce else http, request, ::json)
        val list = answer.optJSONArray("methodResponses") ?: throw IOException("The mail server sent an unexpected answer.")
        return Results((0 until list.length()).map(list::getJSONArray))
    }

    private fun fill(template: String, vararg values: Pair<String, String>) =
        values.fold(template) { t, (k, v) -> t.replace("{$k}", URLEncoder.encode(v, "UTF-8").replace("+", "%20")) }

    suspend fun download(a: Attachment): ByteArray {
        val s = session()
        val url = fill(s.getString("downloadUrl"), "accountId" to s.getString("accountId"), "blobId" to a.blobId, "name" to a.name, "type" to a.type)
        return fetch(http, request(url).build()) { it.body.bytes() }
    }

    suspend fun upload(name: String, body: RequestBody): Attachment {
        val s = session()
        val r = fetch(http, request(fill(s.getString("uploadUrl"), "accountId" to s.getString("accountId"))).post(body).build(), ::json)
        return Attachment(r.getString("blobId"), name, r.str("type") ?: "application/octet-stream", r.optLong("size"), null)
    }

    /** Holds the push connection open and reports each change on the server. Returns when the connection ends. */
    suspend fun listen(onConnected: () -> Unit, onChange: () -> Unit) = renewing { token ->
        val url = fill(session().getString("eventSourceUrl"), "types" to "Email,Mailbox", "closeafter" to "no", "ping" to "$PING_SECONDS")
        val call = streaming.newCall(request(url).header("Accept", "text/event-stream").build().signed(token))
        coroutineScope {
            val closer = launch { try { awaitCancellation() } finally { call.cancel() } }
            try {
                withContext(Dispatchers.IO) {
                    call.execute().use { r ->
                        check(r)
                        onConnected()
                        while (true) {
                            val line = r.body.source().readUtf8Line() ?: break
                            if (line.startsWith("event:") && line.substringAfter(':').trim() == "state") onChange()
                        }
                    }
                }
            } catch (e: IOException) {
                ensureActive() // closed by us, not by the network
                throw e
            }
            closer.cancel()
        }
    }

    companion object {
        private const val CONTACTS = "urn:ietf:params:jmap:contacts"
        private const val PING_SECONDS = 240L
    }
}
