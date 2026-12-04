package io.github.unlastingr.yanledger

import android.app.Notification
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RuleAndArchiveTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.inkApplication

    @Test fun signedHttpsRuleChangesTheRunningAndroidRecognizer() {
        val source = Source.WECHAT
        val certificate = HeldCertificate.Builder().commonName("localhost").addSubjectAlternativeName("localhost").build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val trusted = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        val client = OkHttpClient.Builder().sslSocketFactory(trusted.sslSocketFactory(), trusted.trustManager).build()
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val base64 = Base64.getEncoder()
        val current = app.rules.active(source)
        val pack = current.copy(version = current.version + 20, layouts = current.layouts.map {
            if (it.id == "payment") it.copy(titles = listOf("安卓在线测试凭证")) else it
        })
        val text = """
            微信支付
            安卓在线测试凭证
            状态：支付成功
            支付金额：￥17.50
            交易方向：支出
            交易时间：2026-12-04 09:30:12
        """.trimIndent()
        val payload = ledgerJson.encodeToString(pack).toByteArray()
        val signed = Signature.getInstance("SHA256withRSA").run {
            initSign(keys.private)
            update("YanLedger rules v1\n".toByteArray())
            update(payload)
            sign()
        }
        val envelope = SignedRuleEnvelope(1, base64.encodeToString(payload), base64.encodeToString(signed))
        val origins = object : RuleOriginStorage {
            override fun read(source: Source): String? = null
            override fun write(source: Source, value: String?) = true
        }
        MockWebServer().use { server ->
            server.useHttps(serverCertificates.sslSocketFactory(), false)
            server.start()
            val updates = RuleUpdates(app.rules, origins, client)
            updates.configure(source, server.url("/android-test.json").toString(), base64.encodeToString(keys.public.encoded))
            assertNull(app.recognition.sharedText(text))
            server.enqueue(MockResponse().setBody(ledgerJson.encodeToString(envelope)))
            assertEquals(RuleUpdateResult(pack.version, true), runBlocking { updates.refresh(source) })
            assertEquals(pack.version, app.recognition.sharedText(text)?.ruleVersion)
            assertEquals(1750L, app.recognition.sharedText(text)?.amountMinor)
            val invalid = envelope.copy(rules = base64.encodeToString("{}".toByteArray()))
            server.enqueue(MockResponse().setBody(ledgerJson.encodeToString(invalid)))
            assertThrows(IllegalArgumentException::class.java) { runBlocking { updates.refresh(source) } }
            assertEquals(pack.version, app.recognition.sharedText(text)?.ruleVersion)
            app.rules.rollback(source)
            assertNull(app.recognition.sharedText(text))
        }
    }

    @Test fun archivePreservesAccountAndTransferAndRejectsCollisionsAtomically() {
        val original = Room.inMemoryDatabaseBuilder(app, LedgerDatabase::class.java).build()
        val restored = Room.inMemoryDatabaseBuilder(app, LedgerDatabase::class.java).build()
        try {
            val source = LedgerRepository(original)
            val target = LedgerRepository(restored)
            runBlocking {
                source.createAccount("模拟账户", Currency.CNY)
                val account = source.snapshots.first().accounts.entries.single { it.value.name == "模拟账户" }
                source.saveEntry(null, Entry("transfer", 1550, "CNY", CASH_ID, account.key,
                    date = "2026-12-04", note = "模拟转账"))
                val archive = readArchive(ByteArrayInputStream(source.exportLedger()))
                assertEquals(ArchiveImportResult(2, 0), target.importLedger(archive))
                val entries = target.snapshots.first().entries
                assertEquals("模拟转账", entries.single().second.note)
                assertEquals(1550L, entries.single().second.accountImpact(account.key))
                assertEquals(ArchiveImportResult(0, 2), target.importLedger(archive))
                val row = archive.records.single { it.entry != null }
                val conflicting = archive.copy(records = archive.records.map {
                    if (it.id == row.id) row.copy(entry = row.entry!!.copy(note = "不同备注")) else it
                } + Record(newId(), "account", account = Account("模拟额外账户", "CNY")))
                assertThrows(IllegalArgumentException::class.java) { runBlocking { target.importLedger(conflicting) } }
                assertEquals(2, target.snapshots.first().rows.size)
            }
        } finally {
            restored.close()
            original.close()
        }
    }

    @Suppress("DEPRECATION")
    @Test fun messagingAndGroupedNotificationsCannotBecomeTransactions() {
        val ordinary = Notification.Builder(app, "test").setContentTitle("支付成功")
            .setContentText("金额：￥15.00").build()
        assertEquals("支付成功\n金额：￥15.00", transactionNotificationText(ordinary))
        val categoryMessage = Notification.Builder(app, "test").setCategory(Notification.CATEGORY_MESSAGE)
            .setContentTitle("支付成功").setContentText("金额：￥15.00").build()
        assertNull(transactionNotificationText(categoryMessage))
        val styledChat = Notification.Builder(app, "test").setContentText("金额：￥15.00")
            .setStyle(Notification.MessagingStyle("虚构用户").addMessage("支付成功", 1L, "虚构对方"))
            .build()
        assertNull(transactionNotificationText(styledChat))
        assertNull(transactionNotificationText(Notification.Builder(app, "test")
            .setContentText("金额：￥15.00").setGroup("test").setGroupSummary(true).build()))
    }
}
