package io.github.unlastingr.yanledger

import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

private const val MAX_ENVELOPE_BYTES = 36 * 1024
internal const val MAX_RULE_URL_LENGTH = 2048
internal const val MAX_RULE_KEY_LENGTH = 2048
private val signingContext = "YanLedger rules v1\n".toByteArray(Charsets.UTF_8)
private val publicKeyHeader = "-----BEGIN PUBLIC KEY-----"
private val publicKeyFooter = "-----END PUBLIC KEY-----"

@Serializable
internal data class RuleOrigin(val url: String, val publicKey: String) {
    val fingerprint: String
        get() = MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(publicKey))
            .joinToString(":") { "%02X".format(it) }
}

@Serializable
internal data class SignedRuleEnvelope(val envelopeVersion: Int, val rules: String, val signature: String)
internal data class RuleUpdateResult(val version: Int, val changed: Boolean)

internal fun ruleOrigin(urlText: String, keyText: String): RuleOrigin {
    val url = ruleUrl(urlText)
    require(keyText.length <= MAX_RULE_KEY_LENGTH) { "公钥文件过大" }
    val key = keyText.trim().let {
        if (it.startsWith(publicKeyHeader)) {
            require(it.endsWith(publicKeyFooter)) { "公钥 PEM 格式无效" }
            it.removePrefix(publicKeyHeader).removeSuffix(publicKeyFooter)
        } else it
    }.filterNot(Char::isWhitespace)
    val publicKey = decodePublicKey(key)
    return RuleOrigin(url.toString(), Base64.getEncoder().encodeToString(publicKey.encoded))
}

private fun ruleUrl(raw: String): HttpUrl {
    val input = raw.trim()
    require(input.length in 1..MAX_RULE_URL_LENGTH && input.none(Char::isWhitespace)) { "请输入有效的 HTTPS URL" }
    val url = input.toHttpUrlOrNull()
    require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
        url.fragment == null && url.query == null) { "规则地址须为 HTTPS，且不能带账号、查询参数或片段" }
    return url
}

private fun decodePublicKey(key: String): RSAPublicKey {
    val bytes = decodeBase64(key, "公钥 Base64 格式无效")
    val publicKey = try {
        KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(bytes)) as? RSAPublicKey
    } catch (_: GeneralSecurityException) {
        null
    }
    require(publicKey != null && publicKey.modulus.bitLength() in 2048..4096 &&
        publicKey.publicExponent == java.math.BigInteger.valueOf(65537)) {
        "请使用 2048 至 4096 位、指数为 65537 的 RSA 公钥"
    }
    return publicKey
}

private fun decodeBase64(encoded: String, error: String): ByteArray = try {
    Base64.getDecoder().decode(encoded)
} catch (_: IllegalArgumentException) {
    throw IllegalArgumentException(error)
}

private fun verifiedRules(envelope: ByteArray, origin: RuleOrigin): String {
    val signed = try {
        ledgerJson.decodeFromString<SignedRuleEnvelope>(strictUtf8(envelope))
    } catch (_: SerializationException) {
        throw IllegalArgumentException("签名规则包格式无效")
    }
    require(signed.envelopeVersion == 1) { "此 APK 不支持该签名包格式" }
    val rules = decodeBase64(signed.rules, "规则内容 Base64 格式无效")
    require(rules.size in 1..MAX_RULE_BYTES) { "规则内容须为 1 至 24 KiB" }
    val signature = decodeBase64(signed.signature, "签名 Base64 格式无效")
    val key = decodePublicKey(origin.publicKey)
    require(signature.size == (key.modulus.bitLength() + 7) / 8) { "规则签名长度无效" }
    val valid = try {
        Signature.getInstance("SHA256withRSA").run {
            initVerify(key)
            update(signingContext)
            update(rules)
            verify(signature)
        }
    } catch (_: GeneralSecurityException) {
        false
    }
    require(valid) { "规则签名校验失败，仍使用原版本" }
    return strictUtf8(rules)
}

internal class RuleUpdates(
    private val rules: Rules,
    private val storage: RuleOriginStorage,
    client: OkHttpClient = OkHttpClient(),
    private val timeoutMillis: Long = 12_000,
) {
    private val http = client.newBuilder()
        .callTimeout(timeoutMillis, TimeUnit.MILLISECONDS)
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
    private val configured = MutableStateFlow(Source.entries.mapNotNull { source ->
        storage.read(source)?.let { saved ->
            runCatching {
                val origin = ledgerJson.decodeFromString<RuleOrigin>(saved)
                source to ruleOrigin(origin.url, origin.publicKey)
            }.getOrNull()
        }
    }.toMap())
    val origins: StateFlow<Map<Source, RuleOrigin>> = configured

    @Synchronized
    fun configure(source: Source, url: String, key: String) {
        val origin = ruleOrigin(url, key)
        require(storage.write(source, ledgerJson.encodeToString(origin))) { "保存规则源失败" }
        configured.value = configured.value + (source to origin)
    }

    @Synchronized
    fun disconnect(source: Source) {
        require(storage.write(source, null)) { "保存规则源失败" }
        configured.value = configured.value - source
    }

    suspend fun refresh(source: Source): RuleUpdateResult = withContext(Dispatchers.IO) {
        val origin = requireNotNull(configured.value[source]) { "请先配置 HTTPS 地址与可信公钥" }
        val request = Request.Builder().url(ruleUrl(origin.url))
            .header("Accept", "application/json")
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-cache")
            .build()
        val envelope = try {
            withTimeout(timeoutMillis) { fetch(request) }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            throw IllegalArgumentException("下载规则超时，仍使用原版本")
        } catch (_: IOException) {
            throw IllegalArgumentException("无法通过 HTTPS 获取规则，请检查网络、证书或超时")
        }
        val text = verifiedRules(envelope, origin)
        currentCoroutineContext().ensureActive()
        synchronized(this@RuleUpdates) {
            require(configured.value[source] == origin) { "规则源配置已变动，请重新检查" }
            rules.installRemote(source, text)
        }
    }

    private suspend fun fetch(request: Request): ByteArray = suspendCancellableCoroutine { result ->
        val call = http.newCall(request)
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = result.resumeWith(Result.failure(e))

            override fun onResponse(call: Call, response: Response) {
                result.resumeWith(runCatching {
                    response.use {
                        require(it.code == 200) { "规则源未返回可用文件（HTTP ${it.code}）" }
                        val encoding = it.header("Content-Encoding")
                        require(encoding == null || encoding.equals("identity", ignoreCase = true)) {
                            "规则源须返回未压缩的 JSON"
                        }
                        val body = requireNotNull(it.body) { "规则源返回空响应" }
                        require(body.contentLength() <= MAX_ENVELOPE_BYTES) { "下载的签名包超过 36 KiB" }
                        readBounded(body.byteStream(), MAX_ENVELOPE_BYTES, "下载的签名包超过 36 KiB")
                    }
                })
            }
        })
    }
}

internal interface RuleOriginStorage {
    fun read(source: Source): String?
    fun write(source: Source, value: String?): Boolean
}
