package io.github.unlastingr.yanledger

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

private const val SYNC_HTTP_TIMEOUT = 12_000L
private const val MAX_SYNC_RESPONSE = 512 * 1024
private val tokenPattern = Regex("[0-9a-f]{64}")

internal class SyncConnection private constructor(val url: HttpUrl, val token: String) {
    override fun toString() = "SyncConnection(${url.host})"

    companion object {
        fun parse(address: String, secret: String): SyncConnection {
            val clean = address.trim()
            val url = clean.toHttpUrlOrNull()
            require(clean.length <= 2048 && clean.none { it.isWhitespace() || it.isISOControl() } &&
                url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                url.query == null && url.fragment == null && url.encodedPath == "/") {
                "请输入 HTTPS 服务根地址，地址不能带路径、账号、查询参数或片段"
            }
            val token = secret.trim()
            require(tokenPattern.matches(token)) { "令牌应为 64 个小写十六进制字符" }
            return SyncConnection(url, token)
        }
    }
}

internal class HttpLedgerRemote(
    private val connection: SyncConnection,
    client: OkHttpClient = OkHttpClient(),
) : LedgerRemote {
    private val http = client.newBuilder()
        .callTimeout(SYNC_HTTP_TIMEOUT, TimeUnit.MILLISECONDS)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    override suspend fun pull(ledgerId: String?, after: Long, limit: Int): SyncPage {
        val url = connection.url.newBuilder().addPathSegments("v1/changes")
            .addQueryParameter("after", after.toString()).addQueryParameter("limit", limit.toString()).build()
        return decode(request(url, ledgerId).get().build())
    }

    override suspend fun push(ledgerId: String, operations: List<SyncOperation>): List<SyncReply> {
        val url = connection.url.newBuilder().addPathSegments("v1/operations").build()
        val body = ledgerJson.encodeToString(PushRequest(operations)).toRequestBody("application/json".toMediaType())
        return decode<PushResponse>(request(url, ledgerId).post(body).build()).results
    }

    private fun request(url: HttpUrl, ledgerId: String?) = Request.Builder().url(url)
        .header("Authorization", "Bearer ${connection.token}")
        .header("Accept", "application/json")
        .header("Accept-Encoding", "identity")
        .header("Cache-Control", "no-store")
        .apply { if (ledgerId != null) header("X-Ledger-Id", ledgerId) }

    private suspend inline fun <reified T> decode(request: Request): T {
        val response = try {
            withTimeout(SYNC_HTTP_TIMEOUT) { fetch(request) }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw SyncFailure("network")
        } catch (_: IOException) {
            throw SyncFailure("network")
        }
        if (response.first != 200) {
            if (response.first == 401) throw SyncFailure("unauthorized")
            val code = runCatching { ledgerJson.decodeFromString<SyncProblem>(response.second).code }.getOrNull()
            throw SyncFailure(code.takeIf { it in setOf("ledger_mismatch", "cursor_ahead") } ?: "server")
        }
        return try {
            ledgerJson.decodeFromString<T>(response.second)
        } catch (_: SerializationException) {
            throw SyncFailure("invalid_response")
        }
    }

    private suspend fun fetch(request: Request): Pair<Int, String> = suspendCancellableCoroutine { result ->
        val call = http.newCall(request)
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = result.resumeWith(Result.failure(e))

            override fun onResponse(call: Call, response: Response) {
                result.resumeWith(runCatching {
                    response.use {
                        val body = it.body ?: throw SyncFailure("invalid_response")
                        val encoding = it.header("Content-Encoding")
                        requireSync(encoding == null || encoding.equals("identity", ignoreCase = true))
                        requireSync(body.contentLength() <= MAX_SYNC_RESPONSE)
                        val text = try {
                            strictUtf8(readBounded(body.byteStream(), MAX_SYNC_RESPONSE, "同步响应过大"))
                        } catch (_: IllegalArgumentException) {
                            throw SyncFailure("invalid_response")
                        }
                        it.code to text
                    }
                })
            }
        })
    }
}
