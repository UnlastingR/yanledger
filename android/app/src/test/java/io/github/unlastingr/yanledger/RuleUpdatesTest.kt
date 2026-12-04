package io.github.unlastingr.yanledger

import java.io.File
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleUpdatesTest {
    private val bundled = Source.entries.associateWith { source ->
        parseRule(File("src/main/assets/recognition/${source.key}.json").readText())
    }
    private val signer by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }
    private val source = Source.WECHAT
    private val storage = TestRuleStorage()
    private val origins = TestOriginStorage()
    private val rules = Rules(bundled, storage)
    private val originalInput = """
        微信支付
        支付成功
        交易状态：支付成功
        支付金额：￥18.20
        交易方向：支出
        交易时间：2026-12-04 09:30:12
        交易单号：RULE-HTTPS-001
    """.trimIndent()

    @Test fun verifiesHttpsAndKeepsHighestVersionAcrossRollbackAndRestart() = withServer { server, client ->
        val updates = RuleUpdates(rules, origins, client)
        val url = server.url("/wechat.json").toString()
        val key = Base64.getEncoder().encodeToString(signer.public.encoded)
        assertThrows(IllegalArgumentException::class.java) { updates.configure(source, "http://localhost", key) }
        assertThrows(IllegalArgumentException::class.java) { updates.configure(source, url + "?token=a", key) }
        assertThrows(IllegalArgumentException::class.java) { updates.configure(source, url, "invalid key") }
        updates.configure(source, url, "-----BEGIN PUBLIC KEY-----\n$key\n-----END PUBLIC KEY-----")
        assertEquals(0, server.requestCount)

        val engine = Recognition(rules::active)
        val updated = originalInput.replaceFirst("支付成功\n", "远端测试凭证\n")
        val newer = rules.active(source).copy(version = 7, layouts = rules.active(source).layouts.map {
            if (it.id == "payment") it.copy(titles = listOf("远端测试凭证")) else it
        })
        val signed = sign(newer)
        assertNull(engine.sharedText(updated))
        server.enqueue(response(signed))
        assertEquals(RuleUpdateResult(7, true), runBlocking { updates.refresh(source) })
        assertEquals(7, engine.sharedText(updated)?.ruleVersion)
        assertNull(engine.sharedText(originalInput))
        val request = server.takeRequest(3, TimeUnit.SECONDS)!!
        assertEquals("GET", request.method)
        assertEquals("/wechat.json", request.path)
        assertEquals(0L, request.bodySize)
        assertNull(request.getHeader("Authorization"))

        server.enqueue(response(signed))
        assertFalse(runBlocking { updates.refresh(source) }.changed)
        rules.rollback(source)
        assertEquals(1, engine.sharedText(originalInput)?.ruleVersion)
        assertNull(engine.sharedText(updated))
        rules.install(ledgerJson.encodeToString(newer.copy(version = 2)))
        rules.reset(source)
        val restored = Rules(bundled, storage)
        val restoredUpdates = RuleUpdates(restored, origins, client)
        assertEquals(7, restored.versions.value.getValue(source).highestVersion)
        server.enqueue(response(signed))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { restoredUpdates.refresh(source) } }
        assertEquals(1, restored.active(source).version)
        server.enqueue(response(sign(newer.copy(version = 8))))
        assertEquals(RuleUpdateResult(8, true), runBlocking { restoredUpdates.refresh(source) })
    }

    @Test fun rejectsTamperingWrongSourceSchemaAndFailedStorage() = withServer { server, client ->
        val updates = RuleUpdates(rules, origins, client)
        updates.configure(source, server.url("/rules.json").toString(), Base64.getEncoder().encodeToString(signer.public.encoded))
        val next = rules.active(source).copy(version = 2)
        val valid = sign(next)
        val tampered = valid.copy(rules = sign(next.copy(version = 3)).rules)
        for (invalid in listOf(
            tampered, valid.copy(envelopeVersion = 2), sign(next.copy(schemaVersion = 2)),
            sign(bundled.getValue(Source.ALIPAY).copy(version = 3)),
        )) {
            server.enqueue(response(invalid))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { updates.refresh(source) } }
            assertEquals(1, rules.active(source).version)
        }
        storage.canWrite = false
        server.enqueue(response(valid))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { updates.refresh(source) } }
        assertEquals(1, rules.active(source).version)
        assertEquals(1, rules.versions.value.getValue(source).highestVersion)
    }

    @Test fun enforcesCertificateSizeRedirectAndTimeLimits() = withServer { server, client ->
        val url = server.url("/rules.json").toString()
        val key = Base64.getEncoder().encodeToString(signer.public.encoded)
        val platform = RuleUpdates(rules, origins)
        platform.configure(source, url, key)
        assertThrows(IllegalArgumentException::class.java) { runBlocking { platform.refresh(source) } }
        val updates = RuleUpdates(rules, origins, client)
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/other")))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { updates.refresh(source) } }
        assertEquals(1, server.requestCount)
        server.enqueue(MockResponse().setBody("a".repeat(37 * 1024)))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { updates.refresh(source) } }
        server.enqueue(MockResponse().setChunkedBody("a".repeat(37 * 1024), 1000))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { updates.refresh(source) } }
        server.enqueue(MockResponse().setBody("a".repeat(200)).throttleBody(1, 50, TimeUnit.MILLISECONDS))
        val limited = RuleUpdates(rules, origins, client, timeoutMillis = 800)
        val start = System.nanoTime()
        assertThrows(IllegalArgumentException::class.java) { runBlocking { limited.refresh(source) } }
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 4_000)
        assertEquals(1, rules.active(source).version)
    }

    private fun sign(pack: RulePack): SignedRuleEnvelope {
        val bytes = ledgerJson.encodeToString(pack).toByteArray()
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(signer.private)
            update("YanLedger rules v1\n".toByteArray())
            update(bytes)
            sign()
        }
        val base64 = Base64.getEncoder()
        return SignedRuleEnvelope(1, base64.encodeToString(bytes), base64.encodeToString(signature))
    }

    private fun response(envelope: SignedRuleEnvelope) =
        MockResponse().setBody(ledgerJson.encodeToString(envelope))

    private fun withServer(test: (MockWebServer, OkHttpClient) -> Unit) {
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val certificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val trusted = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(trusted.sslSocketFactory(), trusted.trustManager).build()
        MockWebServer().use { server ->
            server.useHttps(certificates.sslSocketFactory(), false)
            server.start()
            test(server, client)
        }
    }
}

private class TestRuleStorage : RuleStorage {
    private val values = mutableMapOf<Source, String>()
    var canWrite = true
    override fun read(source: Source): String? = values[source]
    override fun write(source: Source, value: String): Boolean {
        if (!canWrite) return false
        values[source] = value
        return true
    }
}

private class TestOriginStorage : RuleOriginStorage {
    private val values = mutableMapOf<Source, String>()
    override fun read(source: Source): String? = values[source]
    override fun write(source: Source, value: String?): Boolean {
        if (value == null) values.remove(source) else values[source] = value
        return true
    }
}
